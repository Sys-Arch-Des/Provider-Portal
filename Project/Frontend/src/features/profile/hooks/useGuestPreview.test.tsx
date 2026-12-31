import type { ReactNode } from 'react';
import { act, renderHook, waitFor } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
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
  it('shows the profile values at once and adds the reviews and prices when they load', async () => {
    const result = renderPreview();
    expect(result.current?.reviewsState).toBe('loading');
    expect(result.current?.roomsState).toBe('loading');
    expect(result.current?.meta).toEqual(['Hotel', 'Hai Chau, Da Nang']);

    await waitFor(() => expect(result.current?.reviewsState).toBe('ready'));
    await waitFor(() => expect(result.current?.roomsState).toBe('ready'));
    expect(result.current?.meta).toEqual(['Hotel', 'Hai Chau, Da Nang', '212 reviews']);
    expect(result.current?.rating).toBe(4.6);
    expect(result.current?.priceText).toBeTruthy();
  });

  it('returns null until the profile has loaded', () => {
    expect(renderPreview({}, null).current).toBeNull();
  });

  it('keeps the prices when the reviews fail, and loads only the reviews again on reloadStats', async () => {
    const base = createMockProfileApi(0);
    const getGuestPreviewReviews = vi.fn(base.getGuestPreviewReviews).mockRejectedValueOnce(new TypeError('Failed to fetch'));
    const getGuestPreviewRooms = vi.fn(base.getGuestPreviewRooms);
    const result = renderPreview({ getGuestPreviewReviews, getGuestPreviewRooms });
    await waitFor(() => expect(result.current?.reviewsState).toBe('error'));
    await waitFor(() => expect(result.current?.roomsState).toBe('ready'));
    expect(result.current?.rating).toBeNull();
    expect(result.current?.priceText).toBeTruthy();

    act(() => result.current?.reloadStats());
    expect(result.current?.reviewsState).toBe('loading');
    await waitFor(() => expect(result.current?.reviewsState).toBe('ready'));
    expect(result.current?.rating).toBe(4.6);
    expect(getGuestPreviewRooms).toHaveBeenCalledOnce();
  });
});
