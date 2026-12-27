// In-memory BookingService with the people and properties of the Figma frame "2.6 New requests".
// Dates are relative to `now`, so the list always has requests that "just arrived" and stays still to come.
import { HttpError } from '../../../services/http/httpClient';
import type { BookingDetail, BookingStatus, MoneyReturn } from '../types';
import type { BookingChange, BookingService } from './bookingService';

const refusal = (status: number, code: string) => new HttpError(status, { code, message: code, retryable: false });
const sleep = (ms: number) => new Promise<void>((r) => setTimeout(r, ms));

const RIVERSIDE = { branchId: 'b-riverside', branchAddress: 'Riverside, Da Nang' };
const OLD_TOWN = { branchId: 'b-old-town', branchAddress: 'Old Town, Hoi An' };
const DISTRICT_1 = { branchId: 'b-district-1', branchAddress: 'District 1, Ho Chi Minh City' };

interface Seed {
  customerName: string;
  property: typeof RIVERSIDE;
  roomName: string;
  /** Check-in this many days from now (negative: in the past). */
  startInDays: number;
  nights: number;
  adults: number;
  children?: number;
  rooms?: number;
  vnd: number;
  /** A Premium member with this discount; `vnd` is the total after it. */
  premiumPercent?: number;
  status: BookingStatus;
  receivedMinutesAgo: number;
  /** For a cancelled booking: how long ago, the guest's words, and how its money return went ("PENDING" when left out). */
  cancelledMinutesAgo?: number;
  reason?: string;
  moneyReturn?: Partial<MoneyReturn>;
  archivedDaysAgo?: number;
}

const MINUTE = 60_000;
const DAY = 24 * 60 * MINUTE;
const day = (ms: number) => new Date(ms).toISOString().slice(0, 10);

const SEEDS: readonly Seed[] = [
  { customerName: 'Nguyen Thi Mai', property: RIVERSIDE, roomName: 'Deluxe Double', startInDays: 4, nights: 4, adults: 3, children: 1, rooms: 2, vnd: 6_400_000, status: 'PENDING', receivedMinutesAgo: 4 },
  { customerName: 'Tran Minh Duc', property: OLD_TOWN, roomName: 'Single or twin', startInDays: 6, nights: 1, adults: 1, vnd: 850_000, status: 'PENDING', receivedMinutesAgo: 22 },
  { customerName: 'Le Hoang Anh', property: RIVERSIDE, roomName: 'Family bunk room', startInDays: 12, nights: 3, adults: 2, children: 2, vnd: 3_150_000, status: 'PENDING', receivedMinutesAgo: 60 },
  { customerName: 'Pham Quoc Bao', property: DISTRICT_1, roomName: 'Deluxe Double', startInDays: 25, nights: 3, adults: 2, vnd: 4_200_000, status: 'PENDING', receivedMinutesAgo: 180 },
  { customerName: 'Vo Thanh Huong', property: OLD_TOWN, roomName: 'Single or twin', startInDays: 31, nights: 2, adults: 3, rooms: 2, vnd: 2_890_000, status: 'PENDING', receivedMinutesAgo: 1_500 },
  { customerName: 'Dang Gia Linh', property: RIVERSIDE, roomName: 'Deluxe Double', startInDays: 37, nights: 3, adults: 2, vnd: 3_600_000, premiumPercent: 10, status: 'PENDING', receivedMinutesAgo: 1_800 },
  { customerName: 'Bui Quang Huy', property: RIVERSIDE, roomName: 'River View Double', startInDays: 2, nights: 3, adults: 2, vnd: 3_900_000, status: 'APPROVED', receivedMinutesAgo: 4_000 },
  { customerName: 'Ngo Thi Lan', property: OLD_TOWN, roomName: 'Courtyard Twin', startInDays: 10, nights: 3, adults: 2, vnd: 2_700_000, premiumPercent: 10, status: 'APPROVED', receivedMinutesAgo: 6_000 },
  { customerName: 'Hoang Van Nam', property: DISTRICT_1, roomName: 'Deluxe Double', startInDays: 17, nights: 2, adults: 2, vnd: 2_800_000, status: 'APPROVED', receivedMinutesAgo: 7_000 },
  { customerName: 'Do Thi Hoa', property: RIVERSIDE, roomName: 'Garden Twin', startInDays: -2, nights: 3, adults: 2, vnd: 2_400_000, status: 'CANCELLED_BY_CUSTOMER', receivedMinutesAgo: 9_000, cancelledMinutesAgo: 4_500, reason: 'Our flight was moved.' },
  { customerName: 'Truong Minh Tam', property: OLD_TOWN, roomName: 'Single or twin', startInDays: -5, nights: 1, adults: 1, vnd: 800_000, status: 'CANCELLED_BY_PROVIDER', receivedMinutesAgo: 12_000, cancelledMinutesAgo: 11_000, moneyReturn: { status: 'SUCCEEDED', reference: 'RP-7F3A21-1' } },
  { customerName: 'Luu Bao Ngoc', property: RIVERSIDE, roomName: 'Deluxe Double', startInDays: -11, nights: 3, adults: 2, vnd: 3_600_000, status: 'COMPLETED', receivedMinutesAgo: 30_000 },
  { customerName: 'Phan Duc Thang', property: DISTRICT_1, roomName: 'Deluxe Double', startInDays: -15, nights: 2, adults: 2, vnd: 2_800_000, status: 'COMPLETED', receivedMinutesAgo: 40_000 },
  { customerName: 'Vu Khanh Chi', property: OLD_TOWN, roomName: 'Courtyard Twin', startInDays: -29, nights: 2, adults: 2, vnd: 1_800_000, status: 'COMPLETED', receivedMinutesAgo: 60_000, archivedDaysAgo: 19 },
];

/** The mock's guests were confirmed this long after they paid. */
const CONFIRMED_AFTER = 90 * MINUTE;

function cancellation(at: Date, reason: string | null, moneyReturn: Partial<MoneyReturn> = {}): Pick<BookingDetail, 'cancelledAt' | 'cancellationReason' | 'moneyReturn'> {
  return {
    cancelledAt: at.toISOString(),
    cancellationReason: reason,
    moneyReturn: { status: 'PENDING', reference: null, failureCode: null, updatedAt: new Date(at.getTime() + 6 * MINUTE).toISOString(), ...moneyReturn },
  };
}

function bookingsAt(now: Date): BookingDetail[] {
  return SEEDS.map((s, i) => {
    const checkIn = now.getTime() + s.startInDays * DAY;
    const paidAt = now.getTime() - s.receivedMinutesAgo * MINUTE;
    const confirmed = s.status !== 'PENDING' && s.status !== 'CANCELLED_BY_PROVIDER';
    return {
      bookingId: `bk-${i + 1}`,
      orderId: `o-${i + 1}`,
      providerId: 'p-1',
      providerName: 'Lotus Riverside Hotel',
      ...s.property,
      roomId: `r-${s.roomName.toLowerCase().replace(/\W+/g, '-')}`,
      roomName: s.roomName,
      checkIn: day(checkIn),
      checkOut: day(checkIn + s.nights * DAY),
      quantity: s.rooms ?? 1,
      adults: s.adults,
      children: s.children ?? 0,
      reservationVersion: 1,
      bookingStatus: s.status,
      totalAmount: { amount: s.vnd, currency: 'VND' },
      propertyTimeZone: 'Asia/Ho_Chi_Minh',
      customerName: s.customerName,
      receivedAt: new Date(paidAt).toISOString(),
      archivedAt: s.archivedDaysAgo === undefined ? null : new Date(now.getTime() - s.archivedDaysAgo * DAY).toISOString(),
      membership: s.premiumPercent ? 'PREMIUM' : 'STANDARD',
      subtotalAmount: { amount: Math.round(s.vnd / (1 - (s.premiumPercent ?? 0) / 100)), currency: 'VND' },
      discountPercent: s.premiumPercent ?? null,
      approvedAt: confirmed ? new Date(paidAt + CONFIRMED_AFTER).toISOString() : null,
      // The start of the check-in day at the property (contract §PP-06).
      reviewEligibleFrom: `${day(checkIn)}T00:00:00+07:00`,
      ...(s.cancelledMinutesAgo === undefined
        ? { cancelledAt: null, cancellationReason: null, moneyReturn: null }
        : cancellation(new Date(now.getTime() - s.cancelledMinutesAgo * MINUTE), s.reason ?? null, s.moneyReturn)),
    };
  });
}

/**
 * Actions change the bookings of this one mock until the page is reloaded. `latencyMs` is the pause before each answer
 * and `now` the moment the data is relative to; tests pass 0 and a fixed date.
 */
export function createMockBookingService(latencyMs = 300, now: () => Date = () => new Date()): BookingService {
  const changes = new Map<string, Partial<BookingDetail>>();
  const bookings = () => bookingsAt(now()).map((b) => ({ ...b, ...changes.get(b.bookingId) }));

  async function change(bookingId: string, from: BookingStatus[], to: BookingStatus, details: Partial<BookingDetail>): Promise<BookingChange> {
    await sleep(latencyMs);
    const booking = bookings().find((b) => b.bookingId === bookingId);
    if (!booking) throw refusal(404, 'BOOKING_NOT_FOUND');
    if (!from.includes(booking.bookingStatus)) throw refusal(409, to === 'APPROVED' ? 'BOOKING_NOT_PENDING' : 'BOOKING_NOT_CANCELLABLE');
    const result = { bookingId, bookingStatus: to, reservationVersion: booking.reservationVersion + 1 };
    changes.set(bookingId, { ...changes.get(bookingId), ...details, ...result });
    return result;
  }

  async function setArchived(bookingId: string, archivedAt: string | null): Promise<BookingChange> {
    await sleep(latencyMs);
    const booking = bookings().find((b) => b.bookingId === bookingId);
    if (!booking) throw refusal(404, 'BOOKING_NOT_FOUND');
    changes.set(bookingId, { ...changes.get(bookingId), archivedAt });
    return { bookingId, bookingStatus: booking.bookingStatus, reservationVersion: booking.reservationVersion, archivedAt };
  }

  return {
    async listBookings() {
      await sleep(latencyMs);
      return bookings();
    },
    async getBooking(bookingId) {
      await sleep(latencyMs);
      const booking = bookings().find((b) => b.bookingId === bookingId);
      if (!booking) throw refusal(404, 'BOOKING_NOT_FOUND');
      return booking;
    },
    approve: (bookingId) => change(bookingId, ['PENDING'], 'APPROVED', { approvedAt: now().toISOString() }),
    cancel: (bookingId, message) => change(bookingId, ['PENDING', 'APPROVED'], 'CANCELLED_BY_PROVIDER', cancellation(now(), message)),
    archive: (bookingId) => setArchived(bookingId, now().toISOString()),
    unarchive: (bookingId) => setArchived(bookingId, null),
  };
}
