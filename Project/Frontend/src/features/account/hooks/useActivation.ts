import { useRef, useState } from 'react';
import { useAccountService } from '../services/AccountServiceContext';
import { AccountError, type ActivationLink } from '../services/accountService';
import { useResendActivation } from './useResendActivation';

export type ActivationStep = 'confirm' | 'active' | 'expired' | 'resent' | 'invalid';

export function useActivation(link: ActivationLink) {
  const service = useAccountService();
  const resend = useResendActivation();
  const [step, setStep] = useState<ActivationStep>('confirm');
  const [activating, setActivating] = useState(false);
  const [activationError, setActivationError] = useState('');
  const inFlight = useRef(false);

  async function activate() {
    if (inFlight.current) return;
    inFlight.current = true;
    setActivating(true);
    setActivationError('');
    try {
      await service.activate(link);
      setStep('active');
    } catch (failure) {
      if (failure instanceof AccountError && failure.status === 410) setStep('expired');
      else if (failure instanceof AccountError && failure.status === 404) setStep('invalid');
      else setActivationError('Activation could not be completed. Try again.');
    } finally {
      inFlight.current = false;
      setActivating(false);
    }
  }

  async function sendNewLink() {
    const result = await resend.send(link);
    if (result) setStep(result.status === 'ACTIVE' ? 'active' : 'resent');
  }

  return { step, busy: activating || resend.busy, error: activationError || resend.error, activate, sendNewLink };
}
