import type { ReactNode } from 'react';
import { act, renderHook, waitFor } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { RoomServiceProvider } from '../services/RoomServiceContext';
import type { RoomService } from '../services/roomService';
import { createMockRoomService } from '../services/roomService.mock';
import { useArchivedRoom } from './useArchivedRoom';
import { useRoom } from './useRoom';

function wrapperFor(overrides: Partial<RoomService> = {}) {
  const service: RoomService = { ...createMockRoomService(0), ...overrides };
  return ({ children }: { children: ReactNode }) => <RoomServiceProvider service={service}>{children}</RoomServiceProvider>;
}

describe('useArchivedRoom', () => {
  it('loads an archived room', async () => {
    const { result } = renderHook(() => useArchivedRoom('attic-twin'), { wrapper: wrapperFor() });
    expect(result.current.status).toBe('loading');
    await waitFor(() => expect(result.current.status).toBe('ready'));
    if (result.current.status !== 'ready') throw new Error('not ready');
    expect(result.current.detail.room.name).toBe('Attic Twin');
  });

  it('reports a failure and loads again on retry', async () => {
    const mock = createMockRoomService(0);
    const getArchivedRoom = vi.fn().mockRejectedValueOnce(new Error('503'))
      .mockImplementation((id: string) => mock.getArchivedRoom(id));
    const { result } = renderHook(() => useArchivedRoom('attic-twin'), { wrapper: wrapperFor({ getArchivedRoom }) });

    await waitFor(() => expect(result.current.status).toBe('error'));
    act(() => result.current.retry());
    expect(result.current.status).toBe('loading');
    await waitFor(() => expect(result.current.status).toBe('ready'));
  });
});

describe('useRoom', () => {
  it('loads a room, and reports a failure', async () => {
    const ok = renderHook(() => useRoom('deluxe-double'), { wrapper: wrapperFor() }).result;
    await waitFor(() => expect(ok.current.status).toBe('ready'));

    const failing = renderHook(() => useRoom('deluxe-double'), {
      wrapper: wrapperFor({ getRoom: () => Promise.reject(new Error('503')) }),
    }).result;
    await waitFor(() => expect(failing.current.status).toBe('error'));
  });
});
