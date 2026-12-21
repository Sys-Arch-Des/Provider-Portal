import type { ReactNode } from 'react';
import { act, renderHook, waitFor } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import { ProfileApiProvider } from '../services/ProfileApiContext';
import { createMockProfileApi } from '../services/profileApi.mock';
import type { ProfileApi } from '../services/profileApi';
import { usePartnerSharing } from './usePartnerSharing';

function renderSharing(overrides: Partial<ProfileApi> = {}) {
  const api: ProfileApi = { ...createMockProfileApi(0), ...overrides };
  const wrapper = ({ children }: { children: ReactNode }) => <ProfileApiProvider api={api}>{children}</ProfileApiProvider>;
  return renderHook(() => usePartnerSharing(), { wrapper }).result;
}

describe('usePartnerSharing', () => {
  it('summarises an active subscription', async () => {
    const result = renderSharing();
    expect(result.current.state).toBe('loading');
    await waitFor(() => expect(result.current.state).toBe('ready'));
    expect(result.current.isActive).toBe(true);
    expect(result.current.headline).toBe('Active · 1 Dec 2026 – 30 Nov 2027');
    expect(result.current.feeText).toBe('200 USD a year');
  });

  it('says "Not active" when there is no subscription', async () => {
    const result = renderSharing({ getPartnerSharing: async () => null });
    await waitFor(() => expect(result.current.state).toBe('ready'));
    expect(result.current.isActive).toBe(false);
    expect(result.current.headline).toBe('Not active');
    expect(result.current.feeText).toBeNull();
  });

  it('shows the error state, and loads again on reload', async () => {
    const base = createMockProfileApi(0);
    let fail = true;
    const result = renderSharing({
      getPartnerSharing: (signal) => (fail ? Promise.reject(new TypeError('Failed to fetch')) : base.getPartnerSharing(signal)),
    });
    await waitFor(() => expect(result.current.state).toBe('error'));

    fail = false;
    act(() => result.current.reload());
    expect(result.current.state).toBe('loading');
    await waitFor(() => expect(result.current.state).toBe('ready'));
    expect(result.current.isActive).toBe(true);
  });
});
