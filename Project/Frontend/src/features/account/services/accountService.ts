// Service layer (FE-L04): registration and activation calls to account-service. Hooks depend on the AccountService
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

export interface AccountService {
  register(form: RegistrationForm, idempotencyKey: string): Promise<RegistrationResult>;
  activate(link: ActivationLink): Promise<{ status: 'ACTIVE' | 'ALREADY_ACTIVE' }>;
  resend(request: ResendRequest, idempotencyKey: string): Promise<ResendResult>;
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

export function createHttpAccountService(http: HttpClient): AccountService {
  // Visitors are signed out here, so these calls never carry or refresh a session.
  const post = <T>(path: string, body: unknown, idempotencyKey?: string) => call(http.post<T>(`${ACCOUNT}${path}`, {
    body,
    skipAuth: true,
    headers: idempotencyKey ? { 'Idempotency-Key': idempotencyKey } : undefined,
  }));

  return {
    register: (form, idempotencyKey) => post('/register', form, idempotencyKey),
    activate: (link) => post('/activate', link),
    resend: (request, idempotencyKey) => post('/resend-activation', request, idempotencyKey),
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
