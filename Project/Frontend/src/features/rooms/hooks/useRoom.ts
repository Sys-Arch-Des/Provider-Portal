// Loads one room for the edit page. The state records which room and attempt it answers, so a new room or a
// retry reads as "loading" without a synchronous setState in the effect.
import { useCallback, useEffect, useState } from 'react';
import { useRoomService } from '../services/RoomServiceContext';
import { isRoomNotFound } from '../services/isRoomNotFound';
import type { RoomView } from '../types';

type RoomResult = { status: 'not-found' } | { status: 'error' } | { status: 'ready'; room: RoomView };

/** 'not-found' when there is no such room, also for an archived one or another provider's: trying again would not help. */
export type RoomState = { status: 'loading' } | RoomResult;

interface Answer {
  key: string;
  result: RoomResult;
}

export function useRoom(roomId: string): RoomState & { retry: () => void } {
  const service = useRoomService();
  const [attempt, setAttempt] = useState(0);
  const [answer, setAnswer] = useState<Answer | null>(null);
  const key = `${roomId}#${attempt}`;

  useEffect(() => {
    const ctrl = new AbortController();
    service
      .getRoom(roomId, ctrl.signal)
      .then((room) => !ctrl.signal.aborted && setAnswer({ key, result: { status: 'ready', room } }))
      .catch((e: unknown) =>
        !ctrl.signal.aborted && setAnswer({ key, result: { status: isRoomNotFound(e) ? 'not-found' : 'error' } }));
    return () => ctrl.abort();
    // key already changes with roomId and attempt
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [service, key]);

  const retry = useCallback(() => setAttempt((n) => n + 1), []);
  const state: RoomState = answer?.key === key ? answer.result : { status: 'loading' };
  return { ...state, retry };
}
