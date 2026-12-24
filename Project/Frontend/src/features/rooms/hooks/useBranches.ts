// Loads the provider's properties (GET /api/v1/branches), without their rooms, for the property choice of
// "Add a room". useRooms loads every property's rooms as well, which this page does not need.
import { useCallback, useEffect, useState } from 'react';
import { useRoomService } from '../services/RoomServiceContext';
import type { BranchView } from '../types';

export type BranchesState = { status: 'loading' } | { status: 'error' } | { status: 'ready'; branches: BranchView[] };

interface Answer {
  attempt: number;
  result: { status: 'error' } | { status: 'ready'; branches: BranchView[] };
}

export function useBranches(): BranchesState & { retry: () => void } {
  const service = useRoomService();
  const [attempt, setAttempt] = useState(0);
  const [answer, setAnswer] = useState<Answer | null>(null);

  useEffect(() => {
    const ctrl = new AbortController();
    service
      .listBranches(ctrl.signal)
      .then((branches) => !ctrl.signal.aborted && setAnswer({ attempt, result: { status: 'ready', branches } }))
      .catch(() => !ctrl.signal.aborted && setAnswer({ attempt, result: { status: 'error' } }));
    return () => ctrl.abort();
  }, [service, attempt]);

  const retry = useCallback(() => setAttempt((n) => n + 1), []);
  const state: BranchesState = answer?.attempt === attempt ? answer.result : { status: 'loading' };
  return { ...state, retry };
}
