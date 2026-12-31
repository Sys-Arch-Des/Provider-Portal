import { useSyncExternalStore } from 'react';
import type { SessionStatus } from '../../../services/http/sessionStore';
import { useProviderSession } from '../services/ProviderSessionContext';

export function useSessionStatus(): SessionStatus {
  const { subscribe, getStatus } = useProviderSession();
  return useSyncExternalStore(subscribe, getStatus);
}
