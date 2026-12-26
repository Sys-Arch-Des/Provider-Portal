// Words and formats of the booking page (Figma "2.6 Booking detail"). Like the Decline dialog it says "the guest" where
// Figma has a first name: we can't tell a first name from a full name.
import { formatMoney } from '../../../utils/money';
import type { StatusTone } from '../../../components/common/Status';
import type { BookingDetail, BookingListItem, BookingTab } from '../types';
import { dateIn, nightsBetween, plural, timeAgo } from './bookingText';

/** The back link names the tab it returns to. */
export const BACK_LABEL: Record<BookingTab, string> = {
  new: 'New requests',
  confirmed: 'Confirmed bookings',
  cancelled: 'Cancelled bookings',
  'checked-out': 'Checked out bookings',
  archived: 'Archived bookings',
};

/** The short number people read out: the first six characters of the booking id, for example "7F3A21". */
export function bookingNumber(bookingId: string) {
  return bookingId.replace(/-/g, '').slice(0, 6).toUpperCase();
}

const format = (moment: Date, timeZone: string, options: Intl.DateTimeFormatOptions) =>
  new Intl.DateTimeFormat('en-US', { timeZone, ...options }).format(moment);

/** "10 Jan" on the property's calendar. */
export function dayText(iso: string, timeZone: string) {
  const moment = new Date(iso);
  return `${format(moment, timeZone, { day: 'numeric' })} ${format(moment, timeZone, { month: 'short' })}`;
}

/** "9 Jan 21:40" on the property's clock. */
export function momentText(iso: string, timeZone: string) {
  const time = format(new Date(iso), timeZone, { hour: '2-digit', minute: '2-digit', hourCycle: 'h23' });
  return `${dayText(iso, timeZone)} ${time}`;
}

/** A stay date as the page shows it: the big day, and the line under it in full and for phones. */
export function stayDate(date: string) {
  const moment = new Date(`${date}T00:00:00Z`);
  const part = (options: Intl.DateTimeFormatOptions) => format(moment, 'UTC', options);
  return {
    day: part({ day: 'numeric' }),
    long: `${part({ weekday: 'long' })}, ${part({ month: 'long' })}`,
    short: `${part({ weekday: 'short' })}, ${part({ month: 'short' })}`,
  };
}

export function statusOf(booking: BookingDetail, now: Date): { tone: StatusTone; text: string } {
  switch (booking.bookingStatus) {
    case 'PENDING':
      return { tone: 'new-request', text: `New request, ${timeAgo(booking.receivedAt, now, booking.propertyTimeZone).replace('Yesterday', 'yesterday')}` };
    case 'APPROVED':
      return { tone: 'ok', text: booking.approvedAt ? `Confirmed on ${dayText(booking.approvedAt, booking.propertyTimeZone)}.` : 'Confirmed' };
    case 'CANCELLED_BY_CUSTOMER':
      return { tone: 'danger', text: 'Cancelled by guest' };
    case 'CANCELLED_BY_PROVIDER':
      return { tone: 'danger', text: 'Cancelled by you' };
    case 'COMPLETED':
      return { tone: 'muted', text: 'Checked out' };
  }
}

/** A confirmed booking can be cancelled until the day of check-in at the property (2.5-2.6-frontend.md §3.5). */
export function canCancel(booking: BookingListItem, now: Date) {
  return booking.bookingStatus === 'APPROVED' && dateIn(booking.propertyTimeZone, now) < booking.checkIn;
}

/** "2 × Deluxe Double, 3 nights". */
export function roomsText(booking: BookingListItem) {
  const nights = plural(nightsBetween(booking.checkIn, booking.checkOut), 'night', 'nights');
  return `${booking.quantity} × ${booking.roomName}, ${nights}`;
}

/** "₫7,200,000, less 10% Premium discount", or only the price when there was no discount. */
export function priceText(booking: BookingDetail) {
  const price = formatMoney(booking.subtotalAmount);
  if (!booking.discountPercent) return price;
  return `${price}, less ${booking.discountPercent}% ${booking.membership === 'PREMIUM' ? 'Premium ' : ''}discount`;
}

/** Null when the stay gives no review: only a confirmed or finished one does. */
export function reviewText(booking: BookingDetail) {
  const counts = booking.bookingStatus === 'APPROVED' || booking.bookingStatus === 'COMPLETED';
  if (!counts || !booking.reviewEligibleFrom) return null;
  return `The guest can leave a review from ${dayText(booking.reviewEligibleFrom, booking.propertyTimeZone)}`;
}

export interface PaymentStep {
  title: string;
  text: string;
  at: string;
}

/** The payment history, oldest first. The steps of a money return come with M2-55c (#241). */
export function paymentSteps(booking: BookingDetail): PaymentStep[] {
  const steps: PaymentStep[] = [
    {
      title: 'Guest paid',
      text: 'Paid with PayPal before the request reached you. The money went to your property’s account.',
      at: booking.receivedAt,
    },
  ];
  if (booking.approvedAt) {
    steps.push({ title: 'You confirmed', text: 'No money moved. The guest wasn’t charged again.', at: booking.approvedAt });
  }
  return steps;
}
