interface Session {
  readonly accessToken: string;
}

interface ActiveSession extends Session {
  accessToken: string;
  pendingRefresh?: Promise<string | null>;
}

/** expired: the session ended by itself, not because the provider signed out. */
export type SessionStatus = 'signed-out' | 'active' | 'expired';

/** Browser memory only. Each sign-in gets a new identity for in-flight requests. */
export class SessionStore {
  private active: ActiveSession | null = null;
  private status: SessionStatus = 'signed-out';
  private readonly listeners = new Set<() => void>();

  getStatus(): SessionStatus {
    return this.status;
  }

  /** Calls the listener when a session starts or ends, not when its token is renewed. */
  subscribe(listener: () => void): () => void {
    this.listeners.add(listener);
    return () => { this.listeners.delete(listener); };
  }

  private change(active: ActiveSession | null, status: SessionStatus): void {
    this.active = active;
    this.status = status;
    this.listeners.forEach((listener) => listener());
  }

  getSession(): Session | null {
    return this.active;
  }

  start(accessToken: string): void {
    this.change({ accessToken }, 'active');
  }

  clear(): void {
    this.change(null, 'signed-out');
  }

  expire(session: Session, accessToken: string, onExpired?: () => void): void {
    if (this.active !== session || session.accessToken !== accessToken) return;
    this.change(null, 'expired');
    onExpired?.();
  }

  /**
   * Resolves to null when the session is over. Rejects when the token could not be renewed for now: the session stays,
   * and the next call tries again.
   */
  refresh(
    session: Session,
    rejectedToken: string,
    refreshAccessToken: () => Promise<string | null>,
    onExpired?: () => void,
  ): Promise<string | null> {
    const active = this.active;
    if (active !== session) return Promise.resolve(null);
    // A slower request can get a 401 after another request already rotated the token.
    if (active.accessToken !== rejectedToken) return Promise.resolve(active.accessToken);

    active.pendingRefresh ??= Promise.resolve()
      .then(() => this.active === active ? refreshAccessToken() : null)
      .then((token) => {
        if (this.active !== active) return null;
        if (!token) {
          this.expire(active, rejectedToken, onExpired);
          return null;
        }
        active.accessToken = token;
        return token;
      }, (error: unknown) => {
        if (this.active !== active) return null;
        throw error;
      })
      .finally(() => {
        active.pendingRefresh = undefined;
      });

    return active.pendingRefresh;
  }
}

export const sessionStore = new SessionStore();
