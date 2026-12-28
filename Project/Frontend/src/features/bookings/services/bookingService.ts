// Service layer (FE-L04): all backend communication for bookings. Hooks depend on the BookingService interface only,
// so the mock and the HTTP version are interchangeable.
import type { HttpClient } from '../../../services/http/httpClient';
import type { BookingDetail, BookingListItem, BookingStatus } from '../types';

/** What the Booking Service answers after an action. */
export interface BookingChange {
  bookingId: string;
  bookingStatus: BookingStatus;
  /** Goes up with every change, so the newer of two answers is known. */
  reservationVersion: number;
  /** Only after Archive and Unarchive, which change neither the status nor the version. */
  archivedAt?: string | null;
}

export interface BookingService {
  /** Every booking of the provider, all properties and statuses. The hook filters and counts. */
  listBookings(signal?: AbortSignal): Promise<BookingListItem[]>;
  /** One booking (404 BOOKING_NOT_FOUND when the provider has no booking with this id). */
  getBooking(bookingId: string, signal?: AbortSignal): Promise<BookingDetail>;
  /** Confirms a new request (409 BOOKING_NOT_PENDING when it is not new any more). */
  approve(bookingId: string): Promise<BookingChange>;
  /** Cancels a booking for the provider; on a new request this is "Decline". Booking saves the reason; the guest does not see it. */
  cancel(bookingId: string, reason: string): Promise<BookingChange>;
  /** Moves a booking to the Archived tab, or back. Nothing changes for the guest or the money. */
  archive(bookingId: string): Promise<BookingChange>;
  unarchive(bookingId: string): Promise<BookingChange>;
}

export function createHttpBookingService(http: HttpClient): BookingService {
  // The Booking Service has no list, no detail, no provider cancel and no archive yet (Sprint 3). Failing here shows the page's error
  // state instead of an empty list that would look like "no bookings".
  const missing = (what: string) => () => Promise.reject(new Error(`The bookings API has no ${what} yet`));
  return {
    listBookings: missing('list'),
    getBooking: missing('detail'),
    approve: (bookingId) => http.post<BookingChange>(`/api/v1/bookings/${encodeURIComponent(bookingId)}/approve`),
    cancel: missing('cancel'),
    archive: missing('archive'),
    unarchive: missing('unarchive'),
  };
}
