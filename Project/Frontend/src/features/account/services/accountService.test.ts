import { afterEach, describe, expect, it, vi } from 'vitest';
import { ApiError, HttpClient } from '../../../services/http/httpClient';
import { SessionStore } from '../../../services/http/sessionStore';
import { validDetails, validForm } from '../testing';
import { AccountError, createHttpAccountService, readActivationLink } from './accountService';
import { createMockAccountService } from './accountService.mock';

const link = { accountId: '9d6f5c0e-6f0a-4c39-9d8c-0a3a5a1f7f10', version: 1, token: 'secret' };
const credentials = { identifier: 'frontdesk@example.com', password: 'Room2026!' };

function reply(status: number, body: unknown) {
  const fetch = vi.fn<typeof globalThis.fetch>(async () => new Response(JSON.stringify(body), { status }));
  vi.stubGlobal('fetch', fetch);
  return fetch;
}

function httpService() {
  const sessionStore = new SessionStore();
  sessionStore.start('someone-signed-in');
  return createHttpAccountService(new HttpClient({ baseUrl: '', sessionStore }));
}

afterEach(() => vi.unstubAllGlobals());

describe('http account service', () => {
  it.each([
    ['register', '/api/account/register', () => httpService().register(validForm, 'key-1'), validForm, 'key-1'],
    ['activate', '/api/account/activate', () => httpService().activate(link), link, null],
    ['resend', '/api/account/resend-activation', () => httpService().resend(link, 'key-2'), link, 'key-2'],
    ['signIn', '/api/v1/auth/login', () => httpService().signIn(credentials), credentials, null],
    ['exchangeGoogleCode', '/api/v1/auth/google/session', () => httpService().exchangeGoogleCode('c-1'), { code: 'c-1' }, null],
    ['registerWithGoogle', '/api/v1/auth/google/registration', () => httpService().registerWithGoogle('t-1', validDetails),
      { registrationToken: 't-1', ...validDetails }, null],
    ['refreshSession', '/api/v1/auth/refresh', () => httpService().refreshSession('r-1'), { refreshToken: 'r-1' }, null],
    ['signOut', '/api/v1/auth/logout', () => httpService().signOut('r-1'), { refreshToken: 'r-1' }, null],
  ])('%s posts JSON without a session', async (_name, path, send, body, key) => {
    const fetch = reply(202, { status: 'ACTIVE' });

    await expect(send()).resolves.toEqual({ status: 'ACTIVE' });

    const [url, init] = fetch.mock.calls[0];
    const headers = new Headers(init?.headers);
    expect(url).toBe(path);
    expect(init?.method).toBe('POST');
    expect(JSON.parse(String(init?.body))).toEqual(body);
    expect(headers.get('Idempotency-Key')).toBe(key);
    expect(headers.get('Authorization')).toBeNull();
  });

  it('asks the server where to send the browser for Google', async () => {
    const fetch = reply(200, { authorizationUrl: 'https://accounts.example/sign-in' });

    await expect(httpService().startGoogle()).resolves.toBe('https://accounts.example/sign-in');
    expect(fetch.mock.calls[0][0]).toBe('/api/v1/auth/google/start');
    expect(fetch.mock.calls[0][1]?.method).toBe('POST');
  });

  it('turns an error reply into an AccountError with its code and fields', async () => {
    const fieldErrors = [{ field: 'email', message: 'This email is already registered.' }];
    reply(409, { error: { code: 'IDENTIFIER_IN_USE', message: 'In use.', retryable: false, fieldErrors } });

    const failure = await httpService().register(validForm, 'key').catch((error: unknown) => error);

    expect(failure).toBeInstanceOf(AccountError);
    expect(failure).toMatchObject({ status: 409, code: 'IDENTIFIER_IN_USE', message: 'In use.', fieldErrors });
  });

  it('reports a failed refresh as the ApiError that portal pages already handle', async () => {
    reply(503, { error: { code: 'TEMPORARILY_UNAVAILABLE', message: 'Try again shortly.', retryable: true } });

    const failure = await httpService().refreshSession('r-1').catch((error: unknown) => error);

    expect(failure).toBeInstanceOf(ApiError);
    expect(failure).toMatchObject({ status: 503, code: 'TEMPORARILY_UNAVAILABLE', retryable: true });
  });

  it('leaves a reply without an error body to the caller', async () => {
    vi.stubGlobal('fetch', async () => new Response('<h1>Bad gateway</h1>', { status: 502 }));

    await expect(httpService().activate(link)).rejects.not.toBeInstanceOf(AccountError);
  });
});

describe('mock account service', () => {
  it('resends an expired link, replays the same resend, and activates once', async () => {
    let time = 0;
    const service = createMockAccountService(() => time);
    const { accountId } = await service.register(validForm, 'registration-key');
    const sentLink = () => readActivationLink(new URL(service.previewActivation!(accountId)!, 'http://localhost').searchParams)!;
    const first = sentLink();

    await expect(service.resend(first, 'early-resend')).rejects.toMatchObject({ status: 429 });
    time += 24 * 60 * 60 * 1000;
    await expect(service.activate(first)).rejects.toMatchObject({ status: 410 });
    const result = await service.resend(first, 'resend-key');
    expect(result.status).toBe('PENDING_ACTIVATION');
    await expect(service.resend(first, 'resend-key')).resolves.toEqual(result);
    const replacement = sentLink();
    expect(replacement.version).toBe(first.version + 1);
    await expect(service.activate(first)).rejects.toMatchObject({ status: 410 });
    await expect(service.activate(replacement)).resolves.toEqual({ status: 'ACTIVE' });
    await expect(service.activate(replacement)).resolves.toEqual({ status: 'ALREADY_ACTIVE' });
  });

  it('signs in an activated account by email or phone, and nobody else', async () => {
    const service = createMockAccountService();
    const { accountId } = await service.register(validForm, 'registration-key');
    const { password } = validForm;
    const rejected = { status: 401, code: 'SIGN_IN_REJECTED' };
    await expect(service.signIn({ identifier: validForm.email, password })).rejects.toMatchObject(rejected);
    await service.activate(readActivationLink(new URL(service.previewActivation!(accountId)!, 'http://localhost').searchParams)!);

    await expect(service.signIn({ identifier: validForm.email.toUpperCase(), password })).resolves.toHaveProperty('accessToken');
    await expect(service.signIn({ identifier: validForm.phone, password })).resolves.toHaveProperty('accessToken');
    await expect(service.signIn({ identifier: validForm.email, password: 'wrong' })).rejects.toMatchObject(rejected);
    await expect(service.signIn({ identifier: 'nobody@example.com', password })).rejects.toMatchObject(rejected);
  });

  it('registers a new Google provider once, then signs them in', async () => {
    const service = createMockAccountService();
    const started = await service.exchangeGoogleCode('new');
    if (!('registrationToken' in started)) throw new Error('Expected a registration');

    await expect(service.registerWithGoogle(started.registrationToken, { ...validDetails, phone: '0905' }))
      .rejects.toMatchObject({ status: 400, fieldErrors: [{ field: 'phone' }] });
    await expect(service.registerWithGoogle(started.registrationToken, validDetails)).resolves.toHaveProperty('accessToken');
    await expect(service.exchangeGoogleCode('new')).resolves.toHaveProperty('accessToken');
    // A Google account has no password, and its phone is only a contact detail.
    await expect(service.signIn({ identifier: started.email, password: '' })).rejects.toMatchObject({ status: 401 });
    await expect(service.register(validForm, 'key')).resolves.toMatchObject({ status: 'PENDING_ACTIVATION' });
  });

  it('refuses a Google registration that waited too long', async () => {
    let time = 0;
    const service = createMockAccountService(() => time);
    const started = await service.exchangeGoogleCode('new');
    if (!('registrationToken' in started)) throw new Error('Expected a registration');

    time += 30 * 60 * 1000;
    await expect(service.registerWithGoogle(started.registrationToken, validDetails))
      .rejects.toMatchObject({ status: 401, code: 'GOOGLE_SIGN_IN_EXPIRED' });
  });

  it('accepts each refresh token once', async () => {
    const service = createMockAccountService();
    const first = await service.signIn(service.demoAccount!);

    const second = await service.refreshSession(first.refreshToken);

    expect(second.refreshToken).not.toBe(first.refreshToken);
    const refused = service.refreshSession(first.refreshToken);
    await expect(refused).rejects.toBeInstanceOf(ApiError);
    await expect(refused).rejects.toMatchObject({ status: 401, retryable: false });
  });

  it('refuses the refresh token after sign-out', async () => {
    const service = createMockAccountService();
    const { refreshToken } = await service.signIn(service.demoAccount!);

    await service.signOut(refreshToken);

    await expect(service.refreshSession(refreshToken)).rejects.toMatchObject({ status: 401 });
  });
});
