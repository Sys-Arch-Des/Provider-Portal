// The free rooms of the selected provider, for the same criteria as the results (SEARCH-S03).
import { useCallback, useEffect, useState } from 'react';
import { useSearchService } from '../services/SearchServiceContext';
import type { RoomListing, SearchCriteria } from '../types';

export type ProviderRoomsState = { status: 'loading' } | { status: 'error' } | { status: 'ready'; rooms: RoomListing[] };

export function useProviderRooms(providerId: string, criteria: SearchCriteria): ProviderRoomsState & { retry: () => void } {
  const service = useSearchService();
  const [attempt, setAttempt] = useState(0);
  const key = `${attempt} ${providerId} ${JSON.stringify(criteria)}`;
  const [answer, setAnswer] = useState<{ key: string; result: ProviderRoomsState } | null>(null);

  useEffect(() => {
    const ctrl = new AbortController();
    service.listRooms(providerId, criteria, ctrl.signal).then(
      (rooms) => !ctrl.signal.aborted && setAnswer({ key, result: { status: 'ready', rooms } }),
      () => !ctrl.signal.aborted && setAnswer({ key, result: { status: 'error' } }),
    );
    return () => ctrl.abort();
    // The key holds the provider, the criteria and the attempt.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [service, key]);

  const retry = useCallback(() => setAttempt((n) => n + 1), []);
  const state: ProviderRoomsState = answer?.key === key ? answer.result : { status: 'loading' };
  return { ...state, retry };
}
