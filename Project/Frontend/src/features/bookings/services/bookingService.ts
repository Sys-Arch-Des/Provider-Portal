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
  /** Cancels a booking for the provider; on a new request this is "Decline". The guest reads the message. */
  cancel(bookingId: string, message: string): Promise<BookingChange>;
  /** Moves a booking to the Archived tab, or back. Nothing changes for the guest or the money. */
  archive(bookingId: string): Promise<BookingChange>;
  unarchive(bookingId: string): Promise<BookingChange>;
}

/** The part of GET /api/v1/branches (room-service) that names a property. */
interface BranchName {
  branchId: string;
  name: string;
  cityName: string;
}

export function createHttpBookingService(http: HttpClient): BookingService {
  const path = (bookingId: string, action = '') => `/api/v1/bookings/${encodeURIComponent(bookingId)}${action}`;

  // The Booking Service does not store the property's name yet (#284), so it sends `branchAddress: null`. The room service
  // knows it. When that call fails, the bookings still show, with "Your property" (bookingText.propertyName).
  const propertyNames = (signal?: AbortSignal) =>
    http
      .get<BranchName[]>('/api/v1/branches', { signal })
      .then((branches) => new Map(branches.map((b) => [b.branchId, `${b.name}, ${b.cityName}`])))
      .catch(() => new Map<string, string>());
  const named = <B extends BookingListItem>(booking: B, names: Map<string, string>): B =>
    booking.branchAddress ? booking : { ...booking, branchAddress: names.get(booking.branchId) ?? null };

  return {
    listBookings: async (signal) => {
      const [bookings, names] = await Promise.all([http.get<BookingListItem[]>('/api/v1/bookings', { signal }), propertyNames(signal)]);
      return bookings.map((b) => named(b, names));
    },
    getBooking: async (bookingId, signal) => {
      const [booking, names] = await Promise.all([http.get<BookingDetail>(path(bookingId), { signal }), propertyNames(signal)]);
      return named(booking, names);
    },
    approve: (bookingId) => http.post<BookingChange>(path(bookingId, '/approve')),
    cancel: (bookingId, message) => http.post<BookingChange>(path(bookingId, '/cancel'), { body: { reason: message } }),
    archive: (bookingId) => http.post<BookingChange>(path(bookingId, '/archive')),
    unarchive: (bookingId) => http.post<BookingChange>(path(bookingId, '/unarchive')),
  };
}
