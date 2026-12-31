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
  /**
   * Cancels a booking for the provider; on a new request this is "Decline". Booking saves the reason; the guest does not
   * see it. `expectedStatus` is the status on the screen: 409 BOOKING_CHANGED when the booking has another one by now.
   */
  cancel(bookingId: string, reason: string, expectedStatus: BookingStatus): Promise<BookingChange>;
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

/** How long the list waits for the property names before it shows the bookings without them. */
export const PROPERTY_NAME_WAIT_MS = 1000;

export function createHttpBookingService(http: HttpClient): BookingService {
  const path = (bookingId: string, action = '') => `/api/v1/bookings/${encodeURIComponent(bookingId)}${action}`;

  // The Booking Service does not store the property's name yet (#284), so it sends `branchAddress: null`. The room
  // service knows it. The list waits for it at most PROPERTY_NAME_WAIT_MS and then shows the bookings with the names
  // known so far, or "Your property" (propertyName in bookingList.ts). A late answer is not thrown away: it fills
  // knownNames for the next load (#310 review). The call stops only when the page goes. The booking page does not show
  // the property, so it does not ask.
  const knownNames = new Map<string, string>();
  const propertyNames = async (signal?: AbortSignal): Promise<ReadonlyMap<string, string>> => {
    const names = http
      .get<BranchName[]>('/api/v1/branches', { signal })
      .then((branches) => {
        for (const b of branches) knownNames.set(b.branchId, `${b.name}, ${b.cityName}`);
      })
      .catch(() => {
        // The names are optional: the bookings show without the new ones.
      });
    let timer: ReturnType<typeof setTimeout> | undefined;
    const waited = new Promise<void>((resolve) => {
      timer = setTimeout(resolve, PROPERTY_NAME_WAIT_MS);
    });
    await Promise.race([names, waited]);
    clearTimeout(timer);
    return knownNames;
  };
  const named = (booking: BookingListItem, names: ReadonlyMap<string, string>): BookingListItem =>
    booking.branchAddress ? booking : { ...booking, branchAddress: names.get(booking.branchId) ?? null };

  return {
    listBookings: async (signal) => {
      const [bookings, names] = await Promise.all([http.get<BookingListItem[]>('/api/v1/bookings', { signal }), propertyNames(signal)]);
      return bookings.map((b) => named(b, names));
    },
    getBooking: (bookingId, signal) => http.get<BookingDetail>(path(bookingId), { signal }),
    approve: (bookingId) => http.post<BookingChange>(path(bookingId, '/approve')),
    cancel: (bookingId, reason, expectedStatus) => http.post<BookingChange>(path(bookingId, '/cancel'), { body: { reason, expectedStatus } }),
    archive: (bookingId) => http.post<BookingChange>(path(bookingId, '/archive')),
    unarchive: (bookingId) => http.post<BookingChange>(path(bookingId, '/unarchive')),
  };
}
