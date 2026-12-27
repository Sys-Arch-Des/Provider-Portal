import { useAccountService } from '../services/AccountServiceContext';

/** Path of the activation link the mock "sent", or undefined with the real service. Not kept: a resend changes it. */
export function useMockActivationLink(accountId: string | undefined): string | undefined {
  const service = useAccountService();
  return accountId === undefined ? undefined : service.previewActivation?.(accountId);
}
