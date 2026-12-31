// Loads one archived room for its read-only details page (GET /api/v1/rooms/archived/{roomId}).
// Like useRoom, the answer records which room and attempt it belongs to, so a new room or a retry reads as "loading".
import { useCallback, useEffect, useState } from 'react';
import { useRoomService } from '../services/RoomServiceContext';
import { isRoomNotFound } from '../services/isRoomNotFound';
import type { ArchivedRoomDetail } from '../types';

type ArchivedRoomResult =
  | { status: 'not-found' }
  | { status: 'error' }
  | { status: 'ready'; detail: ArchivedRoomDetail };

/** 'not-found' when there is no such archived room, or it is another provider's: trying again would not help. */
export type ArchivedRoomState = { status: 'loading' } | ArchivedRoomResult;

interface Answer {
  key: string;
  result: ArchivedRoomResult;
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
      .catch((e: unknown) =>
        !ctrl.signal.aborted && setAnswer({ key, result: { status: isRoomNotFound(e) ? 'not-found' : 'error' } }));
    return () => ctrl.abort();
    // key already changes with roomId and attempt
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [service, key]);

  const retry = useCallback(() => setAttempt((n) => n + 1), []);
  const state: ArchivedRoomState = answer?.key === key ? answer.result : { status: 'loading' };
  return { ...state, retry };
}
