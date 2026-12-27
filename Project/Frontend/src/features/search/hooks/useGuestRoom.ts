// One room as guests see it, for the dates of the search (SEARCH-S02, S03). Without a stay nothing is asked.
import { useCallback, useEffect, useState } from 'react';
import { HttpError } from '../../../services/http/httpClient';
import { useSearchService } from '../services/SearchServiceContext';
import type { GuestRoom, Stay } from '../types';

export type GuestRoomState = { status: 'loading' } | { status: 'not-found' } | { status: 'error' } | { status: 'ready'; room: GuestRoom };

export function useGuestRoom(roomId: string, stay: Pick<Stay, 'checkIn' | 'checkOut'> | null): GuestRoomState & { retry: () => void } {
  const service = useSearchService();
  const [attempt, setAttempt] = useState(0);
  const key = stay && JSON.stringify([attempt, roomId, stay.checkIn, stay.checkOut]);
  const [answer, setAnswer] = useState<{ key: string; state: GuestRoomState } | null>(null);

  useEffect(() => {
    if (!stay || !key) return;
    const ctrl = new AbortController();
    const show = (state: GuestRoomState) => {
      if (!ctrl.signal.aborted) setAnswer({ key, state });
    };
    service.getRoom(roomId, stay, ctrl.signal).then(
      (room) => show({ status: 'ready', room }),
      (e: unknown) => show({ status: e instanceof HttpError && e.code === 'ROOM_NOT_FOUND' ? 'not-found' : 'error' }),
    );
    return () => ctrl.abort();
    // The key holds the room, the dates and the attempt.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [service, key]);

  const retry = useCallback(() => setAttempt((n) => n + 1), []);
  return { ...(answer?.key === key ? answer.state : { status: 'loading' as const }), retry };
}
