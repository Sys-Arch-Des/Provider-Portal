import { describe, expect, it, vi } from 'vitest';
import { ApiError } from '../../services/http/httpClient';
import { SessionStore } from '../../services/http/sessionStore';
import { createProviderSession } from './providerSession';
import type { AccountService, SessionTokens } from './services/accountService';

const tokens = (name: string): SessionTokens => ({ accessToken: `access-${name}`, refreshToken: `refresh-${name}` });

function setup() {
  const store = new SessionStore();
  const service = {
    signIn: vi.fn<AccountService['signIn']>().mockResolvedValue(tokens('1')),
    refreshSession: vi.fn<AccountService['refreshSession']>(),
  };
  return { store, service, session: createProviderSession(store, service) };
}

const credentials = { identifier: 'frontdesk@example.com', password: 'Room2026!' };

describe('provider session', () => {
  it('sends each refresh token once and continues with its replacement', async () => {
    const { store, service, session } = setup();
    service.refreshSession.mockResolvedValueOnce(tokens('2')).mockResolvedValueOnce(tokens('3'));

    await session.signIn(credentials);
    expect(store.getSession()?.accessToken).toBe('access-1');
    await expect(session.refreshAccessToken()).resolves.toBe('access-2');
    await expect(session.refreshAccessToken()).resolves.toBe('access-3');

    expect(service.refreshSession.mock.calls).toEqual([['refresh-1'], ['refresh-2']]);
  });

  it.each([
    ['a 503', new ApiError(503, { code: 'TEMPORARILY_UNAVAILABLE', message: 'Try again shortly.', retryable: true })],
    ['a proxy error page', new ApiError(502, null)],
    ['no response', new TypeError('Failed to fetch')],
  ])('keeps the refresh token after %s, so the next refresh can use it', async (_name, failure) => {
    const { service, session } = setup();
    service.refreshSession.mockRejectedValueOnce(failure).mockResolvedValueOnce(tokens('2'));
    await session.signIn(credentials);

    await expect(session.refreshAccessToken()).rejects.toBe(failure);
    await expect(session.refreshAccessToken()).resolves.toBe('access-2');

    expect(service.refreshSession.mock.calls).toEqual([['refresh-1'], ['refresh-1']]);
  });

  it.each([400, 401])('reports no token when the server refuses the refresh with %i', async (status) => {
    const { service, session } = setup();
    service.refreshSession.mockRejectedValue(
      new ApiError(status, { code: 'INVALID_SESSION', message: 'Sign in again.', retryable: false }),
    );
    await session.signIn(credentials);

    await expect(session.refreshAccessToken()).resolves.toBeNull();
  });

  it('forgets the refresh token when the session ends', async () => {
    const { store, service, session } = setup();
    await session.signIn(credentials);

    store.expire(store.getSession()!, 'access-1');

    await expect(session.refreshAccessToken()).resolves.toBeNull();
    expect(service.refreshSession).not.toHaveBeenCalled();
  });

  it('keeps the new session when a refresh of the previous one finishes late', async () => {
    const { store, service, session } = setup();
    let finishLate!: (value: SessionTokens) => void;
    service.refreshSession.mockReturnValueOnce(new Promise((resolve) => { finishLate = resolve; }));
    await session.signIn(credentials);
    const late = session.refreshAccessToken();
    store.clear();
    service.signIn.mockResolvedValue(tokens('new'));
    await session.signIn(credentials);
    finishLate(tokens('late'));
    await late;

    service.refreshSession.mockResolvedValueOnce(tokens('new-2'));
    await session.refreshAccessToken();

    expect(service.refreshSession).toHaveBeenLastCalledWith('refresh-new');
  });
});
