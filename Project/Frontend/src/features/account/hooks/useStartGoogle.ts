import { useEffect, useRef, useState } from 'react';
import { useToast } from '../../../components/common/Toast';
import { openAddress } from '../../../services/http/openAddress';
import { useAccountService } from '../services/AccountServiceContext';

// Going to Google unloads the app, so the page to come back to waits in this tab's storage. Tokens never go there.
const RETURN_TO = 'pp.google.returnTo';

/** How long the button waits for the browser to leave. The Back button can bring this page back as it was. */
const LEAVING_MS = 5000;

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
  const onPage = useRef(false);

  useEffect(() => {
    onPage.current = true;
    return () => { onPage.current = false; };
  }, []);

  function release() {
    inFlight.current = false;
    setBusy(false);
  }

  async function start() {
    if (inFlight.current) return;
    inFlight.current = true;
    setBusy(true);
    try {
      const address = await service.startGoogle();
      // Someone who has moved on, or signed in with a password meanwhile, must not be taken to Google.
      if (!onPage.current) return;
      sessionStorage.setItem(RETURN_TO, returnTo);
      openAddress(address);
      // Another start meanwhile would replace the cookie that Google's answer is checked against.
      setTimeout(release, LEAVING_MS);
    } catch {
      if (!onPage.current) return;
      release();
      toast.show({
        message: 'Google sign-in is not available right now. Use your email or phone, or try again later.',
        tone: 'danger',
      });
    }
  }

  return { busy, start };
}
