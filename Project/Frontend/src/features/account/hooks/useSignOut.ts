import { useRef, useState } from 'react';
import { useProviderSession } from '../services/ProviderSessionContext';

export function useSignOut() {
  const session = useProviderSession();
  const [busy, setBusy] = useState(false);
  const [failed, setFailed] = useState(false);
  const inFlight = useRef(false);

  async function signOut() {
    if (inFlight.current) return;
    inFlight.current = true;
    setBusy(true);
    setFailed(false);
    try {
      // RequireSession opens the sign-in page once the session is over.
      await session.signOut();
    } catch {
      setFailed(true);
    } finally {
      inFlight.current = false;
      setBusy(false);
    }
  }

  return { signOut, busy, failed };
}
