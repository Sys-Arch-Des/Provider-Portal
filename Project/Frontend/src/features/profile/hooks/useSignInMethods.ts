// Headless: what "Password and sign-in" (SRS 2.3) shows, read from the profile (GET /providers/me/profile).
// No sign-in or session endpoints are used: they are not in the SRS or the Account Service tasks (review of
// M2-29, option A), so the page shows only the Password and Google rows. All calls go through ProfileApi (FE-L02).

import { useCallback, useEffect, useState } from 'react';
import { formatPhone } from '../headless/useProfileEditor';
import { useProfileApi } from '../services/ProfileApiContext';
import type { ProfileView } from '../types';

export type SignInLoadState = 'loading' | 'ready' | 'error';

export interface SignInMethods {
  authType: ProfileView['authType'];
  ssoProvider: ProfileView['ssoProvider'];
  email: string;
  /** "+84 905 123 456", or null when no phone is saved. */
  phone: string | null;
  /**
   * The profile only says how the account signs in, so Google counts as connected for Google SSO accounts.
   * Whether a password account has also linked Google is not in the profile data.
   */
  googleConnected: boolean;
}

export interface SignInMethodsController {
  state: SignInLoadState;
  data: SignInMethods | null;
  reload: () => void;
}

export function toSignInMethods(p: ProfileView): SignInMethods {
  return {
    authType: p.authType,
    ssoProvider: p.ssoProvider,
    email: p.email,
    phone: p.phoneNumber ? formatPhone(p.phoneCountryCode, p.phoneNumber) : null,
    googleConnected: p.authType === 'SSO' && p.ssoProvider === 'GOOGLE',
  };
}

export function useSignInMethods(): SignInMethodsController {
  const api = useProfileApi();
  const [data, setData] = useState<SignInMethods | null>(null);
  const [state, setState] = useState<SignInLoadState>('loading');
  const [attempt, setAttempt] = useState(0);

  useEffect(() => {
    const ctrl = new AbortController();
    api
      .getProfile(ctrl.signal)
      .then((p) => {
        if (ctrl.signal.aborted) return;
        setData(toSignInMethods(p));
        setState('ready');
      })
      .catch(() => !ctrl.signal.aborted && setState('error'));
    return () => ctrl.abort();
  }, [api, attempt]);

  const reload = useCallback(() => {
    setState('loading');
    setAttempt((n) => n + 1);
  }, []);

  return { state, data, reload };
}
