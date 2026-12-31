// Shared REST helper (FE-S03). Every feature service uses this class for
// GET / POST / PUT / PATCH / DELETE. UI and hooks never call fetch directly.
import type { SessionStore } from './sessionStore';

export interface HttpErrorBody {
  code: string;
  message: string;
  retryable: boolean;
  fieldErrors?: { field: string; message: string }[];
}

export class ApiError extends Error {
  readonly status: number;
  readonly body: HttpErrorBody | null;
  readonly code: string;
  readonly retryable: boolean;
  readonly httpStatus: number;
  readonly fieldErrors?: HttpErrorBody['fieldErrors'];

  constructor(status: number, body: HttpErrorBody | null, options?: ErrorOptions) {
    super(body?.message ?? `HTTP ${status}`, options);
    this.name = 'ApiError';
    this.status = status;
    this.body = body;
    this.code = body?.code ?? 'HTTP_ERROR';
    this.retryable = body?.retryable ?? status >= 500;
    this.httpStatus = status;
    this.fieldErrors = body?.fieldErrors;
  }
}

// Existing feature adapters use the same error class via this name.
export { ApiError as HttpError };

/** 404, or 400 for an address whose id is not an id (for example /bookings/foo): trying again can't find it either. */
export const isNotFound = (e: unknown) =>
  e instanceof ApiError && (e.status === 404 || (e.status === 400 && e.code === 'VALIDATION_ERROR'));

/**
 * The request itself was refused with a 401, so nothing was saved. The refresh's own 503 or 504 would tell a page that
 * its change may have been saved.
 */
const sessionNotRenewed = (cause: unknown) => new ApiError(401, {
  code: 'SESSION_NOT_RENEWED',
  message: 'Your session could not be renewed, so nothing was sent. Try again in a moment.',
  retryable: true,
}, { cause });

export interface HttpClientConfig {
  baseUrl: string;
  /** Returns the current access token (JWE). The gateway decrypts it. */
  getAccessToken?: () => string | null | Promise<string | null>;
  sessionStore?: SessionStore;
  /**
   * Renews the active session. The exchange itself must use skipAuth or a separate transport.
   * Resolve to null when renewal is refused: the session ends. Reject when it is unavailable for now: the session stays
   * and the request fails with SESSION_NOT_RENEWED.
   */
  refreshAccessToken?: () => Promise<string | null>;
  /** The app uses this callback to navigate to sign-in when the session expires. */
  onSessionExpired?: () => void;
}

export interface RequestOptions {
  headers?: Record<string, string>;
  /** FormData is sent as multipart; anything else is sent as JSON. */
  body?: unknown;
  signal?: AbortSignal;
  /** Use for public requests such as sign-in and the refresh exchange. */
  skipAuth?: boolean;
}

export type HttpMethod = 'GET' | 'POST' | 'PUT' | 'PATCH' | 'DELETE';

export class HttpClient {
  private readonly config: HttpClientConfig;

  constructor(config: HttpClientConfig) {
    this.config = config;
  }

  get<T>(path: string, opts?: RequestOptions): Promise<T> {
    return this.request<T>('GET', path, opts);
  }
  post<T>(path: string, opts?: RequestOptions): Promise<T> {
    return this.request<T>('POST', path, opts);
  }
  put<T>(path: string, opts?: RequestOptions): Promise<T> {
    return this.request<T>('PUT', path, opts);
  }
  patch<T>(path: string, opts?: RequestOptions): Promise<T> {
    return this.request<T>('PATCH', path, opts);
  }
  delete<T>(path: string, opts?: RequestOptions): Promise<T> {
    return this.request<T>('DELETE', path, opts);
  }

  async request<T>(method: HttpMethod, path: string, opts: RequestOptions = {}): Promise<T> {
    const headers: Record<string, string> = { Accept: 'application/json', ...opts.headers };
    const { sessionStore, refreshAccessToken, onSessionExpired } = this.config;
    const session = opts.skipAuth ? null : sessionStore?.getSession();
    const token = session?.accessToken ?? (opts.skipAuth ? null : await this.config.getAccessToken?.());

    let body: BodyInit | undefined;
    if (opts.body instanceof FormData) {
      body = opts.body; // browser sets the multipart boundary
    } else if (opts.body !== undefined) {
      headers['Content-Type'] = 'application/json';
      body = JSON.stringify(opts.body);
    }

    const send = (accessToken?: string | null) => fetch(this.config.baseUrl + path, {
      method,
      headers: accessToken ? { ...headers, Authorization: `Bearer ${accessToken}` } : headers,
      body,
      signal: opts.signal,
    });

    let res = await send(token);
    if (res.status === 401 && sessionStore && session && token && refreshAccessToken) {
      opts.signal?.throwIfAborted();
      const renewed = await sessionStore.refresh(session, token, refreshAccessToken, onSessionExpired)
        .catch((cause: unknown) => { throw sessionNotRenewed(cause); })
        .finally(() => opts.signal?.throwIfAborted());

      if (renewed && sessionStore.getSession() === session) {
        const retryToken = session.accessToken;
        res = await send(retryToken);
        if (res.status === 401) sessionStore.expire(session, retryToken, onSessionExpired);
      }
    }

    if (!res.ok) {
      let errBody: HttpErrorBody | null = null;
      try {
        const payload = (await res.json()) as HttpErrorBody | { error: HttpErrorBody } | null;
        if (payload && typeof payload === 'object') {
          errBody = 'error' in payload ? payload.error : payload;
        }
      } catch {
        /* non-JSON error */
      }
      throw new ApiError(res.status, errBody);
    }
    if (res.status === 204) return undefined as T;
    return (await res.json()) as T;
  }
}
