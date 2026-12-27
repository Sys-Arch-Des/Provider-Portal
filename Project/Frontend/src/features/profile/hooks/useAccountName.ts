// Headless: the signed-in account's name for the portal header, read from the profile.
import { useEffect, useState } from 'react';
import { useProfileApi } from '../services/ProfileApiContext';

export interface AccountName {
  /** Null while loading, or when the profile could not be loaded. */
  name: string | null;
  /** Shows a newer name, for example after the Profile page saved it. */
  showName: (name: string) => void;
}

export function useAccountName(): AccountName {
  const api = useProfileApi();
  const [name, showName] = useState<string | null>(null);

  useEffect(() => {
    const ctrl = new AbortController();
    api.getProfile(ctrl.signal).then(
      (profile) => {
        // Keep a name the Profile page has already shown: it can be newer than this answer.
        if (!ctrl.signal.aborted) showName((current) => current ?? profile.displayName);
      },
      () => {
        // The header works without a name, and the page reports its own errors.
      },
    );
    return () => ctrl.abort();
  }, [api]);

  return { name, showName };
}
