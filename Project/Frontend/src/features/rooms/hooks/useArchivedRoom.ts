// Loads one archived room for its read-only details page (GET /api/v1/rooms/archived/{roomId}).
// Like useRoom, the answer records which room and attempt it belongs to, so a new room or a retry reads as "loading".
import { useCallback, useEffect, useState } from 'react';
import { useRoomService } from '../services/RoomServiceContext';
import type { ArchivedRoomDetail } from '../types';

export type ArchivedRoomState =
  | { status: 'loading' }
  | { status: 'error' }
  | { status: 'ready'; detail: ArchivedRoomDetail };

interface Answer {
  key: string;
  result: { status: 'error' } | { status: 'ready'; detail: ArchivedRoomDetail };
}

export function useArchivedRoom(roomId: string): ArchivedRoomState & { retry: () => void } {
  const service = useRoomService();
  const [attempt, setAttempt] = useState(0);
  const [answer, setAnswer] = useState<Answer | null>(null);
  const key = `${roomId}#${attempt}`;

  useEffect(() => {
    const ctrl = new AbortController();
    service
      .getArchivedRoom(roomId, ctrl.signal)
      .then((detail) => !ctrl.signal.aborted && setAnswer({ key, result: { status: 'ready', detail } }))
      .catch(() => !ctrl.signal.aborted && setAnswer({ key, result: { status: 'error' } }));
    return () => ctrl.abort();
    // key already changes with roomId and attempt
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [service, key]);

  const retry = useCallback(() => setAttempt((n) => n + 1), []);
  const state: ArchivedRoomState = answer?.key === key ? answer.result : { status: 'loading' };
  return { ...state, retry };
}
