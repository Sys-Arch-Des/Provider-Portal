// Shared REST helper (FE-S03). Every feature service uses this class for
// GET / POST / PUT / PATCH / DELETE. UI and hooks never call fetch directly.

export class HttpError extends Error {
  /**
   * @param {number} status
   * @param {{ code: string, message: string, retryable: boolean, fieldErrors?: { field: string, message: string }[] } | null} body
   */
  constructor(status, body) {
    super(body?.message ?? `HTTP ${status}`);
    this.name = 'HttpError';
    this.status = status;
    this.body = body;
  }
}

export class HttpClient {
  /**
   * @param {{ baseUrl: string, getAccessToken?: () => string | null | Promise<string | null> }} config
   *   getAccessToken returns the current access token (JWE). The gateway decrypts it.
   */
  constructor(config) {
    this.config = config;
  }

  get(path, opts) {
    return this.request('GET', path, opts);
  }
  post(path, opts) {
    return this.request('POST', path, opts);
  }
  put(path, opts) {
    return this.request('PUT', path, opts);
  }
  patch(path, opts) {
    return this.request('PATCH', path, opts);
  }
  delete(path, opts) {
    return this.request('DELETE', path, opts);
  }

  async request(method, path, opts = {}) {
    const headers = { Accept: 'application/json', ...opts.headers };
    const token = await this.config.getAccessToken?.();
    if (token) headers.Authorization = `Bearer ${token}`;

    let body;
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
      let errBody = null;
      try {
        errBody = await res.json();
      } catch {
        /* non-JSON error */
      }
      throw new HttpError(res.status, errBody);
    }
    if (res.status === 204) return undefined;
    return await res.json();
  }
}
