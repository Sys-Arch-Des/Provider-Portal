// Booking data for the Bookings page. `BookingSummary` follows the PP API contract v0.6 (PP-06a and PP-06b); the fields the
// list never reads (platformId, reviewEligibleFrom, …) are left out. `BookingListItem` adds what the provider's list
// needs and the contract's summary does not carry yet: the guest's name (sent in PP-04), when the request arrived
// (paidAt in PP-04) and the provider's own archive flag. Logged in DESIGN-CHANGES.
import type { Money } from '../../utils/money';

export type BookingStatus =
  | 'PENDING'
  | 'APPROVED'
  | 'CANCELLED_BY_CUSTOMER'
  | 'CANCELLED_BY_PROVIDER'
  | 'COMPLETED';

export interface BookingSummary {
  bookingId: string;
  orderId: string;
  providerId: string;
  /** Null until the Booking Service stores it (#284). The pages do not show it. */
  providerName: string | null;
  branchId: string;
  /** The property column shows this, for example "Riverside, Da Nang". Null when no name is known (see propertyName). */
  branchAddress: string | null;
  roomId: string;
  roomName: string;
  /** Dates as `YYYY-MM-DD`, in the property's time zone. */
  checkIn: string;
  checkOut: string;
  quantity: number;
  adults: number;
  children: number;
  reservationVersion: number;
  bookingStatus: BookingStatus;
  totalAmount: Money;
  propertyTimeZone: string;
}

export interface BookingListItem extends BookingSummary {
  /** PP-04 may send no name (the contract allows null); the list then says "Guest". */
  customerName: string | null;
  /** When the guest paid and the request arrived (ISO 8601). */
  receivedAt: string;
  /** Set when the provider archived the booking; archiving changes nothing for the guest or the money. */
  archivedAt: string | null;
}

/** The transfer that gives the guest's money back after a cancellation (PP-09, CP-05). Never part of the booking's status. */
export interface MoneyReturn {
  /** PP-09's operation status. The two not-final ones are PENDING and UNKNOWN_REQUIRES_RECONCILIATION. */
  status: 'PENDING' | 'SUCCEEDED' | 'FAILED' | 'UNSUPPORTED' | 'UNKNOWN_REQUIRES_RECONCILIATION';
  /** The payment provider's reference of the transfer; null until there is one. */
  reference: string | null;
  /** Why it failed: PayPal's own code, for example RECEIVER_UNREGISTERED, or the Customer Portal's, for example ALREADY_RETURNED. */
  failureCode: string | null;
  /** When the status last changed (ISO 8601). */
  updatedAt: string;
}

/** One booking with what its own page shows (GET /api/v1/bookings/{bookingId}). */
export interface BookingDetail extends BookingListItem {
  membership: 'STANDARD' | 'PREMIUM';
  /** The price before the discount. `totalAmount` is what the guest paid. */
  subtotalAmount: Money;
  /** 10 means 10%. Null when there was no discount. */
  discountPercent: number | null;
  /** When the provider confirmed (ISO 8601). Stays set when the booking is cancelled later. */
  approvedAt: string | null;
  /** From when the guest can review the stay (ISO 8601). Null when the booking gives no review. */
  reviewEligibleFrom: string | null;
  /** The provider's or the guest's cancellation (ISO 8601), and the words that came with it. */
  cancelledAt: string | null;
  cancellationReason: string | null;
  /** Null when no money has to go back. */
  moneyReturn: MoneyReturn | null;
}

export type BookingTab = 'new' | 'confirmed' | 'cancelled' | 'checked-out' | 'archived';

/** Tab names are Figma's (they replace the design doc's Pending / Approved / … names). */
export const BOOKING_TABS: readonly { value: BookingTab; label: string }[] = [
  { value: 'new', label: 'New requests' },
  { value: 'confirmed', label: 'Confirmed' },
  { value: 'cancelled', label: 'Cancelled' },
  { value: 'checked-out', label: 'Checked out' },
  { value: 'archived', label: 'Archived' },
];

const TAB_OF_STATUS: Record<BookingStatus, Exclude<BookingTab, 'archived'>> = {
  PENDING: 'new',
  APPROVED: 'confirmed',
  CANCELLED_BY_CUSTOMER: 'cancelled',
  CANCELLED_BY_PROVIDER: 'cancelled',
  COMPLETED: 'checked-out',
};

/** An archived booking is only in the Archived tab, whatever its status. */
export function tabOf(booking: BookingListItem): BookingTab {
  return booking.archivedAt ? 'archived' : TAB_OF_STATUS[booking.bookingStatus];
}
