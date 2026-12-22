import { useRef, useState } from 'react';
import { useAccountService } from '../services/AccountServiceContext';
import { AccountError, type ResendRequest } from '../services/accountService';

export function useResendActivation() {
  const service = useAccountService();
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const key = useRef<string | null>(null);
  const inFlight = useRef(false);

  async function send(request: ResendRequest) {
    if (inFlight.current) return;
    const idempotencyKey = key.current ??= crypto.randomUUID();
    inFlight.current = true;
    setBusy(true);
    setError('');
    try {
      const result = await service.resend(request, idempotencyKey);
      key.current = null;
      return result;
    } catch (failure) {
      setError(failure instanceof AccountError ? failure.message : 'The email could not be sent. Try again.');
    } finally {
      inFlight.current = false;
      setBusy(false);
    }
  }

  return { busy, error, send };
}
