// Runtime settings, read once from Vite env variables (VITE_*). Set them in .env.local or as Docker build args.

export const env = {
  /** Prefix for REST calls. Empty means same origin: Nginx (or the Vite proxy) forwards /api to the gateway. */
  apiBaseUrl: import.meta.env.VITE_API_BASE_URL ?? '',
  /** Use the in-browser mock APIs instead of the backend. On by default until the services have endpoints. */
  useMockApi: (import.meta.env.VITE_USE_MOCK_API ?? 'true') !== 'false',
} as const;
