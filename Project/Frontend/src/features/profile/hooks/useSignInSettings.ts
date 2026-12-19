// Headless: data and actions for "Password and sign-in" (SRS 2.3). The page renders what this returns;
// all backend calls go through ProfileApi (FE-L02).

import { useCallback, useEffect, useRef, useState } from 'react';
import { useProfileApi } from '../services/ProfileApiContext';
import { toProfileApiError } from '../services/profileApi';
import type { SignInSession, SignInSettings } from '../types';

export type SignInLoadState = 'loading' | 'ready' | 'error';

export type SignOutResult = { ok: true; message: string } | { ok: false; message: string };

export interface SignInSettingsController {
  state: SignInLoadState;
  data: SignInSettings | null;
  reload: () => void;
  /** Session ids whose sign-out is in flight. */
  pendingIds: ReadonlySet<string>;
  signingOutAll: boolean;
  /** True when some other device is signed in, so "Sign out everywhere" has something to do. */
  hasOtherSessions: boolean;
  signOut: (session: SignInSession) => Promise<SignOutResult>;
  signOutEverywhere: () => Promise<SignOutResult>;
}

export function useSignInSettings(): SignInSettingsController {
  const api = useProfileApi();
  const [data, setData] = useState<SignInSettings | null>(null);
  const [state, setState] = useState<SignInLoadState>('loading');
  const [attempt, setAttempt] = useState(0);
  const [pendingIds, setPendingIds] = useState<ReadonlySet<string>>(new Set());
  const [signingOutAll, setSigningOutAll] = useState(false);
  const mounted = useRef(true);

  useEffect(() => {
    mounted.current = true;
    return () => {
      mounted.current = false;
    };
  }, []);

  useEffect(() => {
    const ctrl = new AbortController();
    api
      .getSignInSettings(ctrl.signal)
      .then((d) => {
        if (ctrl.signal.aborted) return;
        setData(d);
        setState('ready');
      })
      .catch(() => !ctrl.signal.aborted && setState('error'));
    return () => ctrl.abort();
  }, [api, attempt]);

  const reload = useCallback(() => {
    setState('loading');
    setAttempt((n) => n + 1);
  }, []);

  const signOut = useCallback(
    async (session: SignInSession): Promise<SignOutResult> => {
      setPendingIds((ids) => new Set(ids).add(session.id));
      try {
        await api.signOutSession(session.id);
        if (mounted.current) {
          setData((d) => d && { ...d, sessions: d.sessions.filter((s) => s.id !== session.id) });
        }
        return { ok: true, message: `${session.device} · ${session.browser} is signed out.` };
      } catch (err) {
        const e = toProfileApiError(err);
        if (e.code === 'SESSION_NOT_FOUND' && mounted.current) {
          // Already gone on the server: drop it here too.
          setData((d) => d && { ...d, sessions: d.sessions.filter((s) => s.id !== session.id) });
        }
        return { ok: false, message: e.status === 0 ? 'Could not reach the server. Try again.' : e.message };
      } finally {
        if (mounted.current) {
          setPendingIds((ids) => {
            const next = new Set(ids);
            next.delete(session.id);
            return next;
          });
        }
      }
    },
    [api],
  );

  const signOutEverywhere = useCallback(async (): Promise<SignOutResult> => {
    setSigningOutAll(true);
    try {
      await api.signOutOtherSessions();
      if (mounted.current) setData((d) => d && { ...d, sessions: d.sessions.filter((s) => s.current) });
      return { ok: true, message: 'Every other device is signed out.' };
    } catch (err) {
      const e = toProfileApiError(err);
      return { ok: false, message: e.status === 0 ? 'Could not reach the server. Try again.' : e.message };
    } finally {
      if (mounted.current) setSigningOutAll(false);
    }
  }, [api]);

  return {
    state,
    data,
    reload,
    pendingIds,
    signingOutAll,
    hasOtherSessions: !!data?.sessions.some((s) => !s.current),
    signOut,
    signOutEverywhere,
  };
}

/** "3 Oct 2026" from "2026-10-03". */
export function formatChangedOn(isoDate: string): string {
  return new Date(`${isoDate}T00:00:00Z`).toLocaleDateString('en-GB', {
    day: 'numeric',
    month: 'short',
    year: 'numeric',
    timeZone: 'UTC',
  });
}

/** "2 hours ago", "yesterday", "3 days ago"; "now" under a minute. */
export function formatLastActive(iso: string, now: number = Date.now()): string {
  const minutes = Math.max(0, Math.round((now - new Date(iso).getTime()) / 60_000));
  if (minutes < 1) return 'now';
  const rtf = new Intl.RelativeTimeFormat('en-GB', { numeric: 'auto' });
  if (minutes < 60) return rtf.format(-minutes, 'minute');
  const hours = Math.round(minutes / 60);
  if (hours < 24) return rtf.format(-hours, 'hour');
  return rtf.format(-Math.round(hours / 24), 'day');
}
