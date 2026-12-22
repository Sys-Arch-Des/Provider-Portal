import type { ReactNode } from 'react';
import { act, renderHook, waitFor } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import { ProfileApiProvider } from '../services/ProfileApiContext';
import { createMockProfileApi } from '../services/profileApi.mock';
import type { ProfileApi } from '../services/profileApi';
import { useGuestPreview, type GuestPreviewInput } from './useGuestPreview';

const INPUT: GuestPreviewInput = {
  displayName: 'Lotus Riverside Hotel',
  category: 'HOTEL',
  addressLine: 'Bach Dang Street, Hai Chau',
  city: 'Da Nang',
  logoUrl: null,
};

function renderPreview(overrides: Partial<ProfileApi> = {}, input: GuestPreviewInput | null = INPUT) {
  const api: ProfileApi = { ...createMockProfileApi(0), ...overrides };
  const wrapper = ({ children }: { children: ReactNode }) => <ProfileApiProvider api={api}>{children}</ProfileApiProvider>;
  return renderHook(() => useGuestPreview(input), { wrapper }).result;
}

describe('useGuestPreview', () => {
  it('shows the profile values at once and adds the stats when they load', async () => {
    const result = renderPreview();
    expect(result.current?.statsState).toBe('loading');
    expect(result.current?.meta).toEqual(['Hotel', 'Hai Chau, Da Nang']);

    await waitFor(() => expect(result.current?.statsState).toBe('ready'));
    expect(result.current?.meta).toEqual(['Hotel', 'Hai Chau, Da Nang', '212 reviews']);
    expect(result.current?.rating).toBe(4.6);
    expect(result.current?.priceText).toBeTruthy();
  });

  it('returns null until the profile has loaded', () => {
    expect(renderPreview({}, null).current).toBeNull();
  });

  it('reports the stats as unavailable on error, and loads them again on reloadStats', async () => {
    const base = createMockProfileApi(0);
    let fail = true;
    const result = renderPreview({
      getGuestPreview: (signal) => (fail ? Promise.reject(new TypeError('Failed to fetch')) : base.getGuestPreview(signal)),
    });
    await waitFor(() => expect(result.current?.statsState).toBe('error'));
    expect(result.current?.statsUnavailable).toBe(true);
    expect(result.current?.rating).toBeNull();

    fail = false;
    act(() => result.current?.reloadStats());
    expect(result.current?.statsState).toBe('loading');
    await waitFor(() => expect(result.current?.statsState).toBe('ready'));
    expect(result.current?.statsUnavailable).toBe(false);
  });
});
