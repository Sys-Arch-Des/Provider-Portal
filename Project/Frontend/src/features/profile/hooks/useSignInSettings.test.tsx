import type { ReactNode } from 'react';
import { act, renderHook, waitFor } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import { ProfileApiProvider } from '../services/ProfileApiContext';
import { createMockProfileApi } from '../services/profileApi.mock';
import type { ProfileApi } from '../services/profileApi';
import { formatChangedOn, formatLastActive, useSignInSettings } from './useSignInSettings';

function renderSignIn(overrides: Partial<ProfileApi> = {}) {
  const api: ProfileApi = { ...createMockProfileApi(0), ...overrides };
  const wrapper = ({ children }: { children: ReactNode }) => <ProfileApiProvider api={api}>{children}</ProfileApiProvider>;
  return renderHook(() => useSignInSettings(), { wrapper }).result;
}

const ready = async (result: ReturnType<typeof renderSignIn>) =>
  waitFor(() => expect(result.current.state).toBe('ready'));

describe('useSignInSettings', () => {
  it('loads the password date, Google state and the three devices from the mock', async () => {
    const result = renderSignIn();
    expect(result.current.state).toBe('loading');
    await ready(result);
    const data = result.current.data!;
    expect(data.passwordChangedAt).toBe('2026-10-03');
    expect(data.googleConnected).toBe(false);
    expect(data.sessions.map((s) => s.device)).toEqual(['MacBook', 'Front desk PC', 'iPhone']);
    expect(result.current.hasOtherSessions).toBe(true);
  });

  it('shows the error state on a network error and recovers on reload', async () => {
    let fail = true;
    const base = createMockProfileApi(0);
    const result = renderSignIn({
      getSignInSettings: (signal) => (fail ? Promise.reject(new TypeError('Failed to fetch')) : base.getSignInSettings(signal)),
    });
    await waitFor(() => expect(result.current.state).toBe('error'));
    fail = false;
    act(() => result.current.reload());
    await ready(result);
  });

  it('removes a device after signing it out', async () => {
    const result = renderSignIn();
    await ready(result);
    const desk = result.current.data!.sessions[1];
    let outcome;
    await act(async () => {
      outcome = await result.current.signOut(desk);
    });
    expect(outcome).toEqual({ ok: true, message: 'Front desk PC · Edge is signed out.' });
    expect(result.current.data!.sessions.map((s) => s.id)).toEqual(['ses_mac', 'ses_phone']);
    expect(result.current.pendingIds.size).toBe(0);
  });

  it('keeps the device and reports the failure when the server cannot be reached', async () => {
    const result = renderSignIn({ signOutSession: () => Promise.reject(new TypeError('Failed to fetch')) });
    await ready(result);
    let outcome;
    await act(async () => {
      outcome = await result.current.signOut(result.current.data!.sessions[2]);
    });
    expect(outcome).toEqual({ ok: false, message: 'Could not reach the server. Try again.' });
    expect(result.current.data!.sessions).toHaveLength(3);
  });

  it('signs out every device except this one', async () => {
    const result = renderSignIn();
    await ready(result);
    await act(async () => {
      await result.current.signOutEverywhere();
    });
    expect(result.current.data!.sessions.map((s) => s.current)).toEqual([true]);
    expect(result.current.hasOtherSessions).toBe(false);
  });
});

describe('sign-in text helpers', () => {
  it('formats the change date as in Figma', () => {
    expect(formatChangedOn('2026-10-03')).toBe('3 Oct 2026');
  });

  it.each([
    [0, 'now'],
    [5 * 60_000, '5 minutes ago'],
    [2 * 3600_000, '2 hours ago'],
    [26 * 3600_000, 'yesterday'],
    [3 * 86_400_000, '3 days ago'],
  ])('describes %i ms ago as "%s"', (ms, text) => {
    const now = Date.parse('2026-12-19T10:00:00Z');
    expect(formatLastActive(new Date(now - ms).toISOString(), now)).toBe(text);
  });
});
