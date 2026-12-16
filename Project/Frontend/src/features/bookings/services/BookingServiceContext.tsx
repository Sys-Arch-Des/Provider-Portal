// Dependency injection for the service layer: decides which BookingService (mock or HTTP) the hooks use.
import { createContext, useContext, type ReactNode } from 'react';
import type { BookingService } from './bookingService';

const BookingServiceContext = createContext<BookingService | null>(null);

export function BookingServiceProvider({ service, children }: { service: BookingService; children?: ReactNode }) {
  return <BookingServiceContext.Provider value={service}>{children}</BookingServiceContext.Provider>;
}

// eslint-disable-next-line react-refresh/only-export-components -- hook belongs with its provider
export function useBookingService(): BookingService {
  const service = useContext(BookingServiceContext);
  if (!service) throw new Error('useBookingService must be used inside <BookingServiceProvider>');
  return service;
}
