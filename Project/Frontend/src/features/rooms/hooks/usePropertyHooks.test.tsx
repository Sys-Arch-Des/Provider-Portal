import type { ReactNode } from 'react';
import { act, renderHook, waitFor } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { HttpError } from '../../../services/http/httpClient';
import { RoomServiceProvider } from '../services/RoomServiceContext';
import type { RoomService } from '../services/roomService';
import { createMockRoomService } from '../services/roomService.mock';
import { useCities } from './useCities';
import { useCreateBranch } from './useCreateBranch';

function wrapperFor(overrides: Partial<RoomService> = {}) {
  const service: RoomService = { ...createMockRoomService(0), ...overrides };
  return ({ children }: { children: ReactNode }) => <RoomServiceProvider service={service}>{children}</RoomServiceProvider>;
}

describe('useCities', () => {
  it('loads the cities', async () => {
    const { result } = renderHook(() => useCities(), { wrapper: wrapperFor() });
    expect(result.current.status).toBe('loading');
    await waitFor(() => expect(result.current.status).toBe('ready'));
    if (result.current.status !== 'ready') throw new Error('not ready');
    expect(result.current.cities.map((c) => c.cityCode)).toContain('da-nang');
  });

  it('reports a failure and loads again on retry', async () => {
    const mock = createMockRoomService(0);
    const listCities = vi.fn().mockRejectedValueOnce(new Error('503')).mockImplementation(() => mock.listCities());
    const { result } = renderHook(() => useCities(), { wrapper: wrapperFor({ listCities }) });

    await waitFor(() => expect(result.current.status).toBe('error'));
    act(() => result.current.retry());
    expect(result.current.status).toBe('loading');
    await waitFor(() => expect(result.current.status).toBe('ready'));
    expect(listCities).toHaveBeenCalledTimes(2);
  });
});

describe('useCreateBranch', () => {
  const request = { name: 'Lotus Riverside', addressLine: 'Tran Phu Street', district: 'Minh An', cityCode: 'da-nang' };

  it('returns the created property', async () => {
    const { result } = renderHook(() => useCreateBranch(), { wrapper: wrapperFor() });
    let created: Awaited<ReturnType<typeof result.current.save>> = null;
    await act(async () => {
      created = await result.current.save(request);
    });
    expect(created).toMatchObject({ name: 'Lotus Riverside', district: 'Minh An', countryCode: 'VN' });
    expect(result.current.status).toBe('idle');
  });

  it.each([
    [new HttpError(422, null), 'This city is not one RoomScanner lists. Choose another city.'],
    [new HttpError(400, null), 'Some details are not valid. Check the fields and try again.'],
    [new Error('network'), 'The property could not be saved. Try again.'],
  ])('turns %s into a message and returns null', async (error, message) => {
    const { result } = renderHook(() => useCreateBranch(), {
      wrapper: wrapperFor({ createBranch: () => Promise.reject(error) }),
    });
    let created: unknown = 'not called';
    await act(async () => {
      created = await result.current.save(request);
    });
    expect(created).toBeNull();
    expect(result.current).toMatchObject({ status: 'error', message });
  });
});
