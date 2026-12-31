import { useCallback, useEffect, useRef, useState } from 'react';
import { stopForAnswer, stopForFailure, type GoogleStop } from '../googleStops';
import { useAccountService } from '../services/AccountServiceContext';
import { useProviderSession } from '../services/ProviderSessionContext';
import type { GoogleRegistration } from '../services/accountService';
import { useOnPage } from './useOnPage';

type Step =
  | { name: 'checking' }
  /** A temporary failure: the same code can be sent again. */
  | { name: 'interrupted' }
  | { name: 'details'; registration: GoogleRegistration }
  | { name: 'stopped'; stop: GoogleStop };

/** Signs a returning provider in, or asks a new one for the missing details. */
export function useGoogleSignIn({ code, error }: { code: string | null; error: string | null }) {
  const service = useAccountService();
  const session = useProviderSession();
  const [step, setStep] = useState<Step>(() => code ? { name: 'checking' } : { name: 'stopped', stop: stopForAnswer(error) });
  const sent = useRef(false);
  const onPage = useOnPage();

  /** The next step, or nothing when the session has started and the page opens the portal. */
  const exchange = useCallback(async (): Promise<Step | undefined> => {
    if (!code || sent.current) return;
    sent.current = true;
    try {
      const result = await service.exchangeGoogleCode(code);
      if ('registrationToken' in result) return { name: 'details', registration: result };
      // Someone who has moved on may have signed in to another account meanwhile.
      if (onPage.current) session.start(result);
    } catch (failure) {
      const stop = stopForFailure(failure);
      return stop ? { name: 'stopped', stop } : { name: 'interrupted' };
    }
  }, [code, service, session, onPage]);

  // The code works once, so it is also sent only once when React runs this effect twice in development.
  useEffect(() => {
    void exchange().then((next) => next && setStep(next));
  }, [exchange]);

  async function tryAgain() {
    sent.current = false;
    setStep({ name: 'checking' });
    const next = await exchange();
    if (next) setStep(next);
  }

  return { step, tryAgain, stop: (stop: GoogleStop) => setStep({ name: 'stopped', stop }) };
}
