import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiError, HttpClient, HttpError } from './httpClient';
import { SessionStore } from './sessionStore';

const baseUrl = 'https://portal.example';
const unauthorized = () => new Response(null, { status: 401 });
const success = () => Response.json({ ok: true });
const fetchMock = vi.fn<typeof fetch>();

function setupSession() {
  const sessionStore = new SessionStore();
  sessionStore.start('old-token');
  const refreshAccessToken = vi.fn<() => Promise<string | null>>().mockResolvedValue('new-token');
  const onSessionExpired = vi.fn();
  const client = new HttpClient({ baseUrl, sessionStore, refreshAccessToken, onSessionExpired });

  return { client, sessionStore, refreshAccessToken, onSessionExpired };
}

beforeEach(() => {
  fetchMock.mockReset();
  vi.stubGlobal('fetch', fetchMock);
});

afterEach(() => vi.unstubAllGlobals());

describe('HttpClient session refresh', () => {
  it('retries once with the new token and preserves the request options', async () => {
    const { client, refreshAccessToken } = setupSession();
    fetchMock.mockResolvedValueOnce(unauthorized()).mockImplementation(async () => success());
    const { signal } = new AbortController();

    await expect(client.patch('/profile', {
      body: { city: 'Hanoi' },
      headers: { 'Idempotency-Key': 'same-attempt' },
      signal,
    })).resolves.toEqual({ ok: true });
    await client.get('/profile');

    expect(refreshAccessToken).toHaveBeenCalledOnce();
    const [first, retry, next] = fetchMock.mock.calls;
    expect(first).toEqual([baseUrl + '/profile', {
      method: 'PATCH',
      headers: {
        Accept: 'application/json',
        'Idempotency-Key': 'same-attempt',
        Authorization: 'Bearer old-token',
        'Content-Type': 'application/json',
      },
      body: '{"city":"Hanoi"}',
      signal,
    }]);
    expect(retry).toEqual([first[0], {
      ...first[1],
      headers: { ...first[1]?.headers, Authorization: 'Bearer new-token' },
    }]);
    expect(next[1]?.headers).toMatchObject({ Authorization: 'Bearer new-token' });
  });

  it('clears the session and asks for sign-in if the retry returns 401', async () => {
    const { client, sessionStore, refreshAccessToken, onSessionExpired } = setupSession();
    fetchMock.mockImplementation(async () => unauthorized());

    await expect(client.get('/profile')).rejects.toMatchObject({ httpStatus: 401 });

    expect(fetchMock).toHaveBeenCalledTimes(2);
    expect(refreshAccessToken).toHaveBeenCalledOnce();
    expect(sessionStore.getSession()).toBeNull();
    expect(onSessionExpired).toHaveBeenCalledOnce();
  });

  it('asks for sign-in when refresh is refused', async () => {
    const { client, sessionStore, refreshAccessToken, onSessionExpired } = setupSession();
    fetchMock.mockResolvedValue(unauthorized());
    refreshAccessToken.mockResolvedValue(null);

    await expect(client.get('/profile')).rejects.toMatchObject({ httpStatus: 401 });

    expect(fetchMock).toHaveBeenCalledOnce();
    expect(refreshAccessToken).toHaveBeenCalledOnce();
    expect(sessionStore.getSession()).toBeNull();
    expect(onSessionExpired).toHaveBeenCalledOnce();
  });

  it.each([
    ['answers 503', new ApiError(503, { code: 'TEMPORARILY_UNAVAILABLE', message: 'Try again shortly.', retryable: true })],
    ['gets no response', new TypeError('Failed to fetch')],
  ])('keeps the session and says that nothing was sent when refresh %s', async (_name, failure) => {
    const { client, sessionStore, refreshAccessToken, onSessionExpired } = setupSession();
    fetchMock.mockResolvedValue(unauthorized());
    refreshAccessToken.mockRejectedValue(failure);

    // Not the status of the refresh: pages read a 503 or 504 as "the change may have been saved".
    const error: unknown = await client.patch('/profile', { body: {} }).catch((e: unknown) => e);
    expect(error).toBeInstanceOf(ApiError);
    expect(error).toMatchObject({
      status: 401,
      code: 'SESSION_NOT_RENEWED',
      message: 'Your session could not be renewed, so nothing was sent. Try again in a moment.',
      retryable: true,
      cause: failure,
    });

    // One attempt: neither the request nor the refresh is repeated by itself.
    expect(fetchMock).toHaveBeenCalledOnce();
    expect(refreshAccessToken).toHaveBeenCalledOnce();
    expect(sessionStore.getSession()?.accessToken).toBe('old-token');
    expect(sessionStore.getStatus()).toBe('active');
    expect(onSessionExpired).not.toHaveBeenCalled();
  });

  it('shares one failed refresh across concurrent requests, then tries again on the next request', async () => {
    const { client, refreshAccessToken } = setupSession();
    const unavailable = new ApiError(503, null);
    let failRefresh!: (error: Error) => void;
    refreshAccessToken.mockReturnValueOnce(new Promise((_resolve, reject) => { failRefresh = reject; }));
    fetchMock.mockImplementation(async (_url, init) => (
      new Headers(init?.headers).get('Authorization') === 'Bearer new-token' ? success() : unauthorized()
    ));

    const concurrent = Promise.allSettled([client.get('/profile'), client.get('/promotions')]);
    await vi.waitFor(() => expect(refreshAccessToken).toHaveBeenCalledOnce());
    failRefresh(unavailable);
    expect(await concurrent).toMatchObject(Array(2).fill({ status: 'rejected', reason: { code: 'SESSION_NOT_RENEWED', cause: unavailable } }));
    expect(refreshAccessToken).toHaveBeenCalledOnce();

    await expect(client.get('/profile')).resolves.toEqual({ ok: true });
    expect(refreshAccessToken).toHaveBeenCalledTimes(2);
  });

  it('reports an aborted request as aborted when the refresh fails', async () => {
    const { client, refreshAccessToken } = setupSession();
    const controller = new AbortController();
    let failRefresh!: (error: Error) => void;
    refreshAccessToken.mockReturnValue(new Promise((_resolve, reject) => { failRefresh = reject; }));
    fetchMock.mockResolvedValue(unauthorized());

    const request = client.get('/profile', { signal: controller.signal }).catch((error: unknown) => error);
    await vi.waitFor(() => expect(refreshAccessToken).toHaveBeenCalledOnce());
    controller.abort();
    failRefresh(new ApiError(503, null));

    expect(await request).toMatchObject({ name: 'AbortError' });
  });

  it('shares one refresh across concurrent requests and reuses the token for a late 401', async () => {
    const { client, refreshAccessToken, onSessionExpired } = setupSession();
    let finishRefresh!: (token: string) => void;
    let finishLateRequest!: (response: Response) => void;
    refreshAccessToken.mockReturnValue(new Promise((resolve) => { finishRefresh = resolve; }));
    const lateResponse = new Promise<Response>((resolve) => { finishLateRequest = resolve; });
    fetchMock.mockResolvedValueOnce(unauthorized())
      .mockResolvedValueOnce(unauthorized())
      .mockReturnValueOnce(lateResponse)
      .mockImplementation(async () => success());

    const concurrent = Promise.allSettled([client.get('/profile'), client.get('/promotions')]);
    const late = client.get('/bookings');
    await vi.waitFor(() => expect(refreshAccessToken).toHaveBeenCalledOnce());

    finishRefresh('new-token');
    expect(await concurrent).toEqual(Array(2).fill({ status: 'fulfilled', value: { ok: true } }));
    finishLateRequest(unauthorized());
    await expect(late).resolves.toEqual({ ok: true });

    expect(refreshAccessToken).toHaveBeenCalledOnce();
    expect(fetchMock).toHaveBeenCalledTimes(6);
    expect(fetchMock.mock.calls.slice(3).map(([, request]) => request?.headers)).toEqual(
      Array(3).fill({ Accept: 'application/json', Authorization: 'Bearer new-token' }),
    );
    expect(onSessionExpired).not.toHaveBeenCalled();
  });

  it('does not replay a request under a different session after account switch', async () => {
    const { client, sessionStore, refreshAccessToken, onSessionExpired } = setupSession();
    let finishRefresh!: (token: string) => void;
    refreshAccessToken.mockReturnValue(new Promise((resolve) => { finishRefresh = resolve; }));
    fetchMock.mockResolvedValue(unauthorized());

    const request = client.post('/promotions', { body: { enabled: true } }).catch((error: unknown) => error);
    await vi.waitFor(() => expect(refreshAccessToken).toHaveBeenCalledOnce());
    sessionStore.start('other-account-token');
    finishRefresh('stale-token');
    expect(await request).toMatchObject({ httpStatus: 401 });

    expect(fetchMock).toHaveBeenCalledOnce();
    expect(sessionStore.getSession()?.accessToken).toBe('other-account-token');
    expect(onSessionExpired).not.toHaveBeenCalled();
  });

  it('leaves a new session alone when the refresh of the previous one fails late', async () => {
    const { client, sessionStore, refreshAccessToken, onSessionExpired } = setupSession();
    let failRefresh!: (error: Error) => void;
    refreshAccessToken.mockReturnValue(new Promise((_resolve, reject) => { failRefresh = reject; }));
    fetchMock.mockResolvedValue(unauthorized());

    const request = client.get('/promotions').catch((error: unknown) => error);
    await vi.waitFor(() => expect(refreshAccessToken).toHaveBeenCalledOnce());
    sessionStore.start('other-account-token');
    failRefresh(new ApiError(503, null));

    expect(await request).toMatchObject({ httpStatus: 401 });
    expect(sessionStore.getSession()?.accessToken).toBe('other-account-token');
    expect(onSessionExpired).not.toHaveBeenCalled();
  });

  it('does not retry an aborted request after a shared refresh', async () => {
    const { client, sessionStore, refreshAccessToken } = setupSession();
    const controller = new AbortController();
    let finishRefresh!: (token: string) => void;
    refreshAccessToken.mockReturnValue(new Promise((resolve) => { finishRefresh = resolve; }));
    fetchMock.mockResolvedValue(unauthorized());

    const request = client.get('/profile', { signal: controller.signal }).catch((error: unknown) => error);
    await vi.waitFor(() => expect(refreshAccessToken).toHaveBeenCalledOnce());
    controller.abort();
    finishRefresh('new-token');

    expect(await request).toMatchObject({ name: 'AbortError' });
    expect(fetchMock).toHaveBeenCalledOnce();
    expect(sessionStore.getSession()?.accessToken).toBe('new-token');
  });

  it('keeps public and anonymous 401s out of the refresh flow', async () => {
    const { client, sessionStore, refreshAccessToken, onSessionExpired } = setupSession();
    fetchMock.mockResolvedValue(unauthorized());

    await expect(client.post('/login', { skipAuth: true })).rejects.toBeInstanceOf(ApiError);
    sessionStore.clear();
    await expect(client.get('/profile')).rejects.toBeInstanceOf(ApiError);

    expect(fetchMock.mock.calls.map(([, request]) => request?.headers)).toEqual(
      Array(2).fill({ Accept: 'application/json' }),
    );
    expect(refreshAccessToken).not.toHaveBeenCalled();
    expect(onSessionExpired).not.toHaveBeenCalled();
  });
});

describe('HttpClient errors', () => {
  const error = {
    code: 'INVALID_FIELD',
    message: 'Check the city',
    retryable: false,
    fieldErrors: [{ field: 'city', message: 'City is required' }],
  };

  it.each([['wrapped', { error }], ['flat', error]])(
    'maps a %s validation error and preserves the Profile error interface',
    async (_, body) => {
      fetchMock.mockResolvedValue(Response.json(body, { status: 400 }));
      const { client, refreshAccessToken } = setupSession();
      const request = client.post('/register', { body: {} });

      await expect(request).rejects.toBeInstanceOf(HttpError);
      await expect(request).rejects.toBeInstanceOf(ApiError);
      await expect(request).rejects.toMatchObject({ ...error, httpStatus: 400, status: 400, body: error });
      expect(refreshAccessToken).not.toHaveBeenCalled();
    },
  );
});
