// Loads the cities a property can be in (GET /api/v1/cities), for the city choice of "2.4 Add a property".
// Like useRoom, the answer records which attempt it belongs to, so a retry reads as "loading" again.
import { useCallback, useEffect, useState } from 'react';
import { useRoomService } from '../services/RoomServiceContext';
import type { CityView } from '../types';

export type CitiesState = { status: 'loading' } | { status: 'error' } | { status: 'ready'; cities: CityView[] };

interface Answer {
  attempt: number;
  result: { status: 'error' } | { status: 'ready'; cities: CityView[] };
}

export function useCities(): CitiesState & { retry: () => void } {
  const service = useRoomService();
  const [attempt, setAttempt] = useState(0);
  const [answer, setAnswer] = useState<Answer | null>(null);

  useEffect(() => {
    const ctrl = new AbortController();
    service
      .listCities(ctrl.signal)
      .then((cities) => !ctrl.signal.aborted && setAnswer({ attempt, result: { status: 'ready', cities } }))
      .catch(() => !ctrl.signal.aborted && setAnswer({ attempt, result: { status: 'error' } }));
    return () => ctrl.abort();
  }, [service, attempt]);

  const retry = useCallback(() => setAttempt((n) => n + 1), []);
  const state: CitiesState = answer?.attempt === attempt ? answer.result : { status: 'loading' };
  return { ...state, retry };
}
