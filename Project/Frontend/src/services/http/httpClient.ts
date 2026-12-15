// Shared REST helper (FE-S03). Every feature service uses this class for
// GET / POST / PUT / PATCH / DELETE. UI and hooks never call fetch directly.

export interface HttpErrorBody {
  code: string;
  message: string;
  retryable: boolean;
  fieldErrors?: { field: string; message: string }[];
}

export class HttpError extends Error {
  readonly status: number;
  readonly body: HttpErrorBody | null;

  constructor(status: number, body: HttpErrorBody | null) {
    super(body?.message ?? `HTTP ${status}`);
    this.name = 'HttpError';
    this.status = status;
    this.body = body;
  }
}

export interface HttpClientConfig {
  baseUrl: string;
  /** Returns the current access token (JWE). The gateway decrypts it. */
  getAccessToken?: () => string | null | Promise<string | null>;
}

export interface RequestOptions {
  headers?: Record<string, string>;
  /** FormData is sent as multipart; anything else is sent as JSON. */
  body?: unknown;
  signal?: AbortSignal;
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
    const token = await this.config.getAccessToken?.();
    if (token) headers.Authorization = `Bearer ${token}`;

    let body: BodyInit | undefined;
    if (opts.body instanceof FormData) {
      body = opts.body; // browser sets the multipart boundary
    } else if (opts.body !== undefined) {
      headers['Content-Type'] = 'application/json';
      body = JSON.stringify(opts.body);
    }

    const res = await fetch(this.config.baseUrl + path, {
      method,
      headers,
      body,
      signal: opts.signal,
    });

    if (!res.ok) {
      let errBody: HttpErrorBody | null = null;
      try {
        errBody = (await res.json()) as HttpErrorBody;
      } catch {
        /* non-JSON error */
      }
      throw new HttpError(res.status, errBody);
    }
    if (res.status === 204) return undefined as T;
    return (await res.json()) as T;
  }
}
