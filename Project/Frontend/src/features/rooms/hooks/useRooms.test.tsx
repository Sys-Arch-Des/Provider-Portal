import type { ReactNode } from 'react';
import { act, renderHook, waitFor } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { RoomServiceProvider } from '../services/RoomServiceContext';
import type { RoomService } from '../services/roomService';
import { createMockRoomService } from '../services/roomService.mock';
import { useRooms } from './useRooms';

function renderRooms(overrides: Partial<RoomService> = {}) {
  const service: RoomService = { ...createMockRoomService(0), ...overrides };
  const wrapper = ({ children }: { children: ReactNode }) => (
    <RoomServiceProvider service={service}>{children}</RoomServiceProvider>
  );
  return renderHook(() => useRooms(), { wrapper }).result;
}

async function ready(result: ReturnType<typeof renderRooms>) {
  await waitFor(() => expect(result.current.status).toBe('ready'));
  if (result.current.status !== 'ready') throw new Error('not ready');
  return result.current;
}

describe('useRooms', () => {
  it('loads every property with its rooms and counts units, not listings', async () => {
    const result = renderRooms();
    expect(result.current.status).toBe('loading');

    const { properties, totalRooms } = await ready(result);
    expect(properties.map((p) => [p.branch.name, p.roomCount])).toEqual([
      ['Riverside', 24],
      ['Old Town', 12],
      ['District 1', 18],
    ]);
    expect(totalRooms).toBe(54);
    expect(properties[0].rooms?.map((r) => r.name)).toEqual(['Deluxe Double', 'River View Double', 'Garden Twin']);
  });

  it('keeps the other properties when one fails, and gives no total', async () => {
    const mock = createMockRoomService(0);
    const result = renderRooms({
      listRooms: (id) => (id === 'old-town' ? Promise.reject(new Error('503')) : mock.listRooms(id)),
    });

    const { properties, totalRooms } = await ready(result);
    expect(properties.map((p) => p.roomCount)).toEqual([24, null, 18]);
    expect(properties[1].rooms).toBeNull();
    expect(totalRooms).toBeNull();
  });

  it('still lists rooms when booked nights are unavailable', async () => {
    const result = renderRooms({ getOccupancy: () => Promise.reject(new Error('down')) });

    const { properties } = await ready(result);
    expect(properties[0].occupancy).toBeNull();
    expect(properties[0].rooms).toHaveLength(3);
  });

  it('reports an error when properties cannot be loaded, and recovers on reload', async () => {
    const mock = createMockRoomService(0);
    let down = true;
    const result = renderRooms({
      listBranches: () => (down ? Promise.reject(new Error('503')) : mock.listBranches()),
    });
    await waitFor(() => expect(result.current.status).toBe('error'));

    down = false;
    act(() => result.current.reload());
    expect(result.current.status).toBe('loading');
    await ready(result);
  });

  it('shows the rooms without the nights when Booking Service never answers', async () => {
    const timeout = vi.spyOn(AbortSignal, 'timeout').mockImplementation(() => {
      const ctrl = new AbortController();
      setTimeout(() => ctrl.abort(), 20);
      return ctrl.signal;
    });
    // Like fetch: no answer, until the signal ends the call.
    const getOccupancy: RoomService['getOccupancy'] = (_, signal) =>
      new Promise((_resolve, reject) => signal?.addEventListener('abort', () => reject(new Error('aborted'))));
    const result = renderRooms({ getOccupancy });

    await waitFor(() => expect(result.current.status).toBe('ready'));
    if (result.current.status !== 'ready') throw new Error('not ready');
    expect(timeout).toHaveBeenCalledWith(5000);
    expect(result.current.properties[0].rooms).toHaveLength(3);
    expect(result.current.properties[0].occupancy).toBeNull();
    timeout.mockRestore();
  });
});
