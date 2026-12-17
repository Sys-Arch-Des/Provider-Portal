// Service layer (FE-L04): all backend communication for bookings. Hooks depend on the BookingService interface only,
// so the mock and the HTTP version are interchangeable.
import type { HttpClient } from '../../../services/http/httpClient';
import type { BookingListItem } from '../types';

export interface BookingService {
  /** Every booking of the provider, all properties and statuses. The hook filters and counts. */
  listBookings(signal?: AbortSignal): Promise<BookingListItem[]>;
}

// The client is accepted so the wiring stays the same when the endpoint exists; nothing uses it yet.
export function createHttpBookingService(http: HttpClient): BookingService {
  void http;
  return {
    // Booking Service has no list endpoint yet (Sprint 2). Failing here shows the page's error state instead of an
    // empty list that would look like "no bookings".
    listBookings: () => Promise.reject(new Error('The bookings API does not exist yet')),
  };
}
