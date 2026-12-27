// Dependency injection for the service layer: decides which RoomService (mock or HTTP) the hooks use.
import { createContext, useContext, type ReactNode } from 'react';
import type { RoomService } from './roomService';

const RoomServiceContext = createContext<RoomService | null>(null);

export function RoomServiceProvider({ service, children }: { service: RoomService; children?: ReactNode }) {
  return <RoomServiceContext.Provider value={service}>{children}</RoomServiceContext.Provider>;
}

// eslint-disable-next-line react-refresh/only-export-components -- hook belongs with its provider
export function useRoomService(): RoomService {
  const service = useContext(RoomServiceContext);
  if (!service) throw new Error('useRoomService must be used inside <RoomServiceProvider>');
  return service;
}
