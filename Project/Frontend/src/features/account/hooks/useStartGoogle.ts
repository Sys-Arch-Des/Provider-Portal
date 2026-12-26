import { useRef, useState } from 'react';
import { useToast } from '../../../components/common/Toast';
import { openAddress } from '../../../services/http/openAddress';
import { useAccountService } from '../services/AccountServiceContext';

// Going to Google unloads the app, so the page to come back to waits in this tab's storage. Tokens never go there.
const RETURN_TO = 'pp.google.returnTo';

export function readGoogleReturnTo(): string {
  return sessionStorage.getItem(RETURN_TO) ?? '/';
}

/** Once signed in. Until then a reload of the registration form still needs it. */
export function forgetGoogleReturnTo() {
  sessionStorage.removeItem(RETURN_TO);
}

export function useStartGoogle(returnTo: string) {
  const service = useAccountService();
  const toast = useToast();
  const [busy, setBusy] = useState(false);
  const inFlight = useRef(false);

  async function start() {
    if (inFlight.current) return;
    inFlight.current = true;
    setBusy(true);
    try {
      const address = await service.startGoogle();
      sessionStorage.setItem(RETURN_TO, returnTo);
      openAddress(address);
    } catch {
      toast.show({
        message: 'Google sign-in is not available right now. Use your email or phone, or try again later.',
        tone: 'danger',
      });
    } finally {
      // Also after success: the browser's Back button can bring this page back as it was.
      inFlight.current = false;
      setBusy(false);
    }
  }

  return { busy, start };
}
