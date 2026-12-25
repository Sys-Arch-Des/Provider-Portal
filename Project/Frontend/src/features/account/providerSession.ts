// Sign-in session (SRS 2.2, M2-34). Both tokens stay in memory, so a page reload asks for sign-in again.
import type { SessionStatus, SessionStore } from '../../services/http/sessionStore';
import type { AccountService, Credentials, SessionTokens } from './services/accountService';

export interface ProviderSession {
  getStatus(): SessionStatus;
  subscribe(listener: () => void): () => void;
  signIn(credentials: Credentials): Promise<void>;
  /** Starts a session with tokens that the server already issued, as after Google sign-in. */
  start(tokens: SessionTokens): void;
  /** For HttpClient, which shares one call between requests that got a 401 together. */
  refreshAccessToken(): Promise<string | null>;
}

export function createProviderSession(
  store: SessionStore,
  service: Pick<AccountService, 'signIn' | 'refreshSession'>,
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

    async refreshAccessToken() {
      const session = current;
      if (!session) return null;
      const { accessToken, refreshToken } = await service.refreshSession(session.refreshToken);
      session.refreshToken = refreshToken;
      return accessToken;
    },
  };
}
