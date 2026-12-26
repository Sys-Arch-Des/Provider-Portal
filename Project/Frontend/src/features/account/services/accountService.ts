// Service layer (FE-L04): registration, activation and sign-in calls to account-service. Hooks depend on the AccountService
// interface only, so the mock and the HTTP version are interchangeable.
import { ApiError, type HttpClient } from '../../../services/http/httpClient';
import type { RegistrationForm } from '../registration';

export interface ActivationLink {
  accountId: string;
  version: number;
  token: string;
}

export type AccountStatus = 'PENDING_ACTIVATION' | 'ACTIVE';

export interface RegistrationResult {
  accountId: string;
  status: AccountStatus;
}

export interface ResendResult {
  /** PENDING_ACTIVATION: an email was sent. ACTIVE: the account is already on, so nothing was sent. */
  status: AccountStatus;
  sendId: string | null;
}

export type ResendRequest = ActivationLink | { accountId: string; registrationKey: string };

export interface Credentials {
  /** Email address or international phone number. */
  identifier: string;
  password: string;
}

export interface SessionTokens {
  accessToken: string;
  /** Works once: each refresh returns its replacement. */
  refreshToken: string;
}

export interface AccountService {
  register(form: RegistrationForm, idempotencyKey: string): Promise<RegistrationResult>;
  activate(link: ActivationLink): Promise<{ status: 'ACTIVE' | 'ALREADY_ACTIVE' }>;
  resend(request: ResendRequest, idempotencyKey: string): Promise<ResendResult>;
  /** Ends the session that the refresh token belongs to, with its access token. Safe to repeat. Fails with ApiError. */
  signOut(refreshToken: string): Promise<void>;
  signIn(credentials: Credentials): Promise<SessionTokens>;
  /** Fails with ApiError, not AccountError: the portal request that needed the new token reports it. */
  refreshSession(refreshToken: string): Promise<SessionTokens>;
  /** Ready-to-use account, provided only by the in-browser mock. */
  demoAccount?: Credentials;
  /** Inbox preview, provided only by the in-browser mock. */
  previewActivation?(accountId: string): string | undefined;
}

export class AccountError extends Error {
  constructor(
    readonly status: number,
    message: string,
    readonly fieldErrors: { field: string; message: string }[] = [],
    readonly code = `HTTP_${status}`,
  ) {
    super(message);
    this.name = 'AccountError';
  }
}

async function call<T>(request: Promise<T>): Promise<T> {
  try {
    return await request;
  } catch (error) {
    // Without an error body (for example a proxy page) there is no message for the provider: let the hooks word it.
    if (!(error instanceof ApiError) || !error.body) throw error;
    throw new AccountError(error.status, error.message, error.fieldErrors ?? [], error.code);
  }
}

const ACCOUNT = '/api/account';
const AUTH = '/api/v1/auth';

export function createHttpAccountService(http: HttpClient): AccountService {
  // Visitors are signed out here (or renewing), so these calls never carry or refresh a session.
  const post = <T>(path: string, body: unknown, idempotencyKey?: string) => call(http.post<T>(path, {
    body,
    skipAuth: true,
    headers: idempotencyKey ? { 'Idempotency-Key': idempotencyKey } : undefined,
  }));

  return {
    register: (form, idempotencyKey) => post(`${ACCOUNT}/register`, form, idempotencyKey),
    activate: (link) => post(`${ACCOUNT}/activate`, link),
    resend: (request, idempotencyKey) => post(`${ACCOUNT}/resend-activation`, request, idempotencyKey),
    signOut: (refreshToken) => http.post(`${AUTH}/logout`, { body: { refreshToken }, skipAuth: true }),
    signIn: (credentials) => post(`${AUTH}/login`, credentials),
    refreshSession: (refreshToken) => http.post(`${AUTH}/refresh`, { body: { refreshToken }, skipAuth: true }),
  };
}

export function readActivationLink(params: URLSearchParams): ActivationLink | null {
  const accountId = params.get('accountId');
  const version = params.get('version');
  const token = params.get('token');
  if (!accountId || !version || !/^[1-9]\d*$/.test(version) || !token) return null;
  const versionNumber = Number(version);
  return Number.isSafeInteger(versionNumber) ? { accountId, version: versionNumber, token } : null;
}
