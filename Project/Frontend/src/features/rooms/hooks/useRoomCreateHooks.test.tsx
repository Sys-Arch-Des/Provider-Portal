import type { ReactNode } from 'react';
import { act, renderHook, waitFor } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { HttpError } from '../../../services/http/httpClient';
import { RoomServiceProvider } from '../services/RoomServiceContext';
import type { RoomService } from '../services/roomService';
import { createMockRoomService } from '../services/roomService.mock';
import type { RoomRequest } from '../types';
import { useBranches } from './useBranches';
import { useCreateRoom } from './useCreateRoom';

function wrapperFor(overrides: Partial<RoomService> = {}) {
  const service: RoomService = { ...createMockRoomService(0), ...overrides };
  return ({ children }: { children: ReactNode }) => <RoomServiceProvider service={service}>{children}</RoomServiceProvider>;
}

describe('useBranches', () => {
  it('loads the properties', async () => {
    const { result } = renderHook(() => useBranches(), { wrapper: wrapperFor() });
    expect(result.current.status).toBe('loading');
    await waitFor(() => expect(result.current.status).toBe('ready'));
    if (result.current.status !== 'ready') throw new Error('not ready');
    expect(result.current.branches.map((b) => b.name)).toEqual(['Riverside', 'Old Town', 'District 1']);
  });

  it('reports a failure and loads again on retry', async () => {
    const mock = createMockRoomService(0);
    const listBranches = vi.fn().mockRejectedValueOnce(new Error('503')).mockImplementation(() => mock.listBranches());
    const { result } = renderHook(() => useBranches(), { wrapper: wrapperFor({ listBranches }) });

    await waitFor(() => expect(result.current.status).toBe('error'));
    act(() => result.current.retry());
    await waitFor(() => expect(result.current.status).toBe('ready'));
    expect(listBranches).toHaveBeenCalledTimes(2);
  });
});

describe('useCreateRoom', () => {
  const request: RoomRequest = {
    name: 'Garden Double', roomType: 'DOUBLE_BED', maxGuests: 2, quantity: 4, pricePerNightMinor: 900_000,
    bookable: true, amenities: ['FREE_WIFI'],
  };

  it('returns the created room, priced in the currency of its property', async () => {
    const { result } = renderHook(() => useCreateRoom(), { wrapper: wrapperFor() });
    let created: Awaited<ReturnType<typeof result.current.save>> = null;
    await act(async () => {
      created = await result.current.save('riverside', request);
    });
    expect(created).toMatchObject({ branchId: 'riverside', name: 'Garden Double', pricePerNight: { amount: 900_000, currency: 'VND' } });
    expect(result.current.status).toBe('idle');
  });

  it.each([
    [new HttpError(404, null), 'This property is no longer yours or no longer exists.'],
    [new HttpError(403, null), 'This property is no longer yours or no longer exists.'],
    [new HttpError(400, null), 'Some details are not valid. Check the fields and try again.'],
    [new HttpError(503, null), 'The room may have been saved. Check the rooms of this property before you try again.'],
    [new HttpError(504, null), 'The room may have been saved. Check the rooms of this property before you try again.'],
    // The session could not be renewed, so the room was never sent.
    [new HttpError(401, { code: 'SESSION_NOT_RENEWED', message: 'Nothing was sent.', retryable: true }), 'The room could not be saved. Try again.'],
    [new Error('network'), 'The room could not be saved. Try again.'],
  ])('turns %s into a message and returns null', async (error, message) => {
    const { result } = renderHook(() => useCreateRoom(), {
      wrapper: wrapperFor({ createRoom: () => Promise.reject(error) }),
    });
    let created: unknown = 'not called';
    await act(async () => {
      created = await result.current.save('riverside', request);
    });
    expect(created).toBeNull();
    expect(result.current).toMatchObject({ status: 'error', message });
  });
});
