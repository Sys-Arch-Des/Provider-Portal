interface Session {
  readonly accessToken: string;
}

interface ActiveSession extends Session {
  accessToken: string;
  pendingRefresh?: Promise<string | null>;
}

/** Browser memory only. Each sign-in gets a new identity for in-flight requests. */
export class SessionStore {
  private active: ActiveSession | null = null;

  getSession(): Session | null {
    return this.active;
  }

  start(accessToken: string): void {
    this.active = { accessToken };
  }

  clear(): void {
    this.active = null;
  }

  expire(session: Session, accessToken: string, onExpired?: () => void): void {
    if (this.active !== session || session.accessToken !== accessToken) return;
    this.clear();
    onExpired?.();
  }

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
      .catch(() => null)
      .then((token) => {
        if (this.active !== active) return null;
        if (!token) {
          this.expire(active, rejectedToken, onExpired);
          return null;
        }
        active.accessToken = token;
        return token;
      })
      .finally(() => {
        active.pendingRefresh = undefined;
      });

    return active.pendingRefresh;
  }
}

export const sessionStore = new SessionStore();
