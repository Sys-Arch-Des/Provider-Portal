// Sign-in session (SRS 2.2, M2-34). Both tokens stay in memory, so a page reload asks for sign-in again.
import { ApiError } from '../../services/http/httpClient';
import type { SessionStatus, SessionStore } from '../../services/http/sessionStore';
import type { AccountService, Credentials, SessionTokens } from './services/accountService';

export interface ProviderSession {
  getStatus(): SessionStatus;
  subscribe(listener: () => void): () => void;
  signIn(credentials: Credentials): Promise<void>;
  /** Starts a session with tokens that the server already issued, as after Google sign-in. */
  start(tokens: SessionTokens): void;
  /**
   * For HttpClient, which shares one call between requests that got a 401 together. Resolves to null when the server
   * refuses the refresh token (401). Rejects on any other failure and keeps the refresh token for the next call.
   */
  refreshAccessToken(): Promise<string | null>;
  /**
   * Ends the session on the server first, then here. Rejects and keeps the session when the server did not confirm it:
   * the refresh token is needed to try again.
   */
  signOut(): Promise<void>;
}

export function createProviderSession(
  store: SessionStore,
  service: Pick<AccountService, 'signIn' | 'refreshSession' | 'signOut'>,
): ProviderSession {
  // A new object per sign-in, so a late refresh of an earlier session cannot replace the current token.
  let current: { refreshToken: string } | null = null;
  store.subscribe(() => {
    if (store.getStatus() !== 'active') current = null;
  });

  function start({ accessToken, refreshToken }: SessionTokens) {
    current = { refreshToken };
    store.start(accessToken);
  }

  return {
    start,
    getStatus: () => store.getStatus(),
    subscribe: (listener) => store.subscribe(listener),

    async signIn(credentials) {
      start(await service.signIn(credentials));
    },

    async signOut() {
      const session = current;
      if (session) {
        try {
          await service.signOut(session.refreshToken);
        } catch (error) {
          // 401: the server has already ended this session. Anything else leaves it open there.
          if (!(error instanceof ApiError) || error.status !== 401) throw error;
        }
      }
      // A late answer must not end a session that started in the meantime.
      if (!current || current === session) store.clear();
    },

    async refreshAccessToken() {
      const session = current;
      if (!session) return null;
      try {
        const { accessToken, refreshToken } = await service.refreshSession(session.refreshToken);
        session.refreshToken = refreshToken;
        return accessToken;
      } catch (error) {
        // Only a 401 says that the refresh token is bad. Anything else must not cost the provider an unsaved form.
        if (error instanceof ApiError && error.status === 401) return null;
        throw error;
      }
    },
  };
}
