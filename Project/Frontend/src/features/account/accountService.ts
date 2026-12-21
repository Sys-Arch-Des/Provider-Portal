import type { RegistrationForm } from './registration';

export interface ActivationLink {
  accountId: string;
  version: number;
  token: string;
}

export interface RegistrationResult {
  accountId: string;
  status: 'PENDING_ACTIVATION' | 'ACTIVE';
}

export interface ResendResult {
  status: 'SENT' | 'ACTIVE';
  sendId: string | null;
}

export type ResendRequest = ActivationLink | { accountId: string; registrationKey: string };

export interface AccountService {
  register(form: RegistrationForm, idempotencyKey: string): Promise<RegistrationResult>;
  activate(link: ActivationLink): Promise<{ status: 'ACTIVE' | 'ALREADY_ACTIVE' }>;
  resend(request: ResendRequest, idempotencyKey: string): Promise<ResendResult>;
  /** Optional inbox preview provided by the in-browser mock. */
  previewActivation?(accountId: string): string | undefined;
}

export class AccountError extends Error {
  constructor(
    readonly status: number,
    message: string,
    readonly fieldErrors: { field: string; message: string }[] = [],
  ) {
    super(message);
    this.name = 'AccountError';
  }
}

export function readActivationLink(params: URLSearchParams): ActivationLink | null {
  const accountId = params.get('accountId');
  const version = params.get('version');
  const token = params.get('token');
  if (!accountId || !version || !/^[1-9]\d*$/.test(version) || !token) return null;
  const versionNumber = Number(version);
  return Number.isSafeInteger(versionNumber) ? { accountId, version: versionNumber, token } : null;
}
