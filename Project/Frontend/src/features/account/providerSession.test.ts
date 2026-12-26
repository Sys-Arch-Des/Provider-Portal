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
    signOut: vi.fn<AccountService['signOut']>().mockResolvedValue(undefined),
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

  it('keeps tokens from Google like those from a password', async () => {
    const { store, service, session } = setup();
    service.refreshSession.mockResolvedValue(tokens('g2'));

    session.start(tokens('g1'));

    expect(store.getSession()?.accessToken).toBe('access-g1');
    await expect(session.refreshAccessToken()).resolves.toBe('access-g2');
    expect(service.refreshSession).toHaveBeenCalledWith('refresh-g1');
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

describe('signing out', () => {
  const refusal = (status: number, retryable = false) =>
    new ApiError(status, { code: 'REFUSED', message: 'Refused.', retryable });

  it('ends the session on the server with the newest refresh token, then here', async () => {
    const { store, service, session } = setup();
    service.refreshSession.mockResolvedValueOnce(tokens('2'));
    await session.signIn(credentials);
    await session.refreshAccessToken();
    service.signOut.mockImplementation(async () => { expect(store.getStatus()).toBe('active'); });

    await session.signOut();

    expect(service.signOut.mock.calls).toEqual([['refresh-2']]);
    expect(store.getStatus()).toBe('signed-out');
    await expect(session.refreshAccessToken()).resolves.toBeNull();
  });

  it('counts a session that the server has already ended as signed out', async () => {
    const { store, service, session } = setup();
    await session.signIn(credentials);
    service.signOut.mockRejectedValue(refusal(401));

    await session.signOut();

    expect(store.getStatus()).toBe('signed-out');
  });

  it.each([
    ['the server is unavailable', refusal(503, true)],
    ['no answer arrives', new TypeError('Failed to fetch')],
    ['the address is wrong', refusal(404)],
  ])('keeps the session for another try when %s', async (_name, failure) => {
    const { store, service, session } = setup();
    await session.signIn(credentials);
    service.signOut.mockRejectedValueOnce(failure);

    await expect(session.signOut()).rejects.toBe(failure);
    expect(store.getStatus()).toBe('active');

    await session.signOut();
    expect(service.signOut.mock.calls).toEqual([['refresh-1'], ['refresh-1']]);
    expect(store.getStatus()).toBe('signed-out');
  });

  it('is a plain sign-out when a request finds the session ended first', async () => {
    const { store, service, session } = setup();
    await session.signIn(credentials);
    service.signOut.mockImplementation(async () => { store.expire(store.getSession()!, 'access-1'); });

    await session.signOut();

    expect(store.getStatus()).toBe('signed-out');
  });

  it('leaves a newer session alone when its answer comes late', async () => {
    const { store, service, session } = setup();
    let finishLate!: () => void;
    service.signOut.mockReturnValueOnce(new Promise((resolve) => { finishLate = resolve; }));
    await session.signIn(credentials);
    const late = session.signOut();
    store.expire(store.getSession()!, 'access-1');
    service.signIn.mockResolvedValue(tokens('new'));
    await session.signIn(credentials);

    finishLate();
    await late;

    expect(store.getSession()?.accessToken).toBe('access-new');
  });
});
