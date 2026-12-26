// Words and formats of the booking page (Figma "2.6 Booking detail"). Like the Decline dialog it says "the guest" where
// Figma has a first name: we can't tell a first name from a full name.
import { formatMoney } from '../../../utils/money';
import type { StatusTone } from '../../../components/common/Status';
import type { BookingDetail, BookingListItem, BookingTab, MoneyReturn } from '../types';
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

/** Added after "Cancelled by you on 12 Jan." A return that is still on its way adds nothing. */
const RETURN_RESULT: Partial<Record<MoneyReturn['status'], string>> = {
  SUCCEEDED: 'Money returned.',
  FAILED: 'Money return failed.',
  UNSUPPORTED: 'Return not supported.',
};

function cancelledText(who: string, { cancelledAt, moneyReturn, propertyTimeZone }: BookingDetail) {
  const when = cancelledAt ? ` on ${dayText(cancelledAt, propertyTimeZone)}` : '';
  const result = moneyReturn && RETURN_RESULT[moneyReturn.status];
  return result ? `${who}${when}. ${result}` : `${who}${when}.`;
}

export function statusOf(booking: BookingDetail, now: Date): { tone: StatusTone; text: string } {
  switch (booking.bookingStatus) {
    case 'PENDING':
      return { tone: 'new-request', text: `New request, ${timeAgo(booking.receivedAt, now, booking.propertyTimeZone).replace('Yesterday', 'yesterday')}` };
    case 'APPROVED':
      return { tone: 'ok', text: booking.approvedAt ? `Confirmed on ${dayText(booking.approvedAt, booking.propertyTimeZone)}.` : 'Confirmed' };
    case 'CANCELLED_BY_CUSTOMER':
      return { tone: 'danger', text: cancelledText('Cancelled by guest', booking) };
    case 'CANCELLED_BY_PROVIDER':
      return { tone: 'danger', text: cancelledText('Cancelled by you', booking) };
    case 'COMPLETED':
      return { tone: 'muted', text: 'Checked out' };
  }
}

/** A confirmed booking can be cancelled until the day of check-in at the property (2.5-2.6-frontend.md §3.5). */
export function canCancel(booking: BookingListItem, now: Date) {
  return booking.bookingStatus === 'APPROVED' && !booking.archivedAt && dateIn(booking.propertyTimeZone, now) < booking.checkIn;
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

export function isCancelled({ bookingStatus }: BookingListItem) {
  return bookingStatus === 'CANCELLED_BY_CUSTOMER' || bookingStatus === 'CANCELLED_BY_PROVIDER';
}

/** Only a booking that is over. Archiving a confirmed one before the stay is still open with Room (2.5-2.6-frontend.md §7). */
export function canArchive(booking: BookingListItem) {
  return isCancelled(booking) || booking.bookingStatus === 'COMPLETED';
}

/** Null for a new request: it is not known yet if the stay happens. */
export function reviewText(booking: BookingDetail) {
  if (isCancelled(booking)) return 'Cancelled stays can’t be reviewed';
  if (booking.bookingStatus === 'PENDING' || !booking.reviewEligibleFrom) return null;
  return `The guest can leave a review from ${dayText(booking.reviewEligibleFrom, booking.propertyTimeZone)}`;
}

export interface PaymentStep {
  title: string;
  text: string;
  /** Null while the step is not finished; the page then says "pending". */
  at: string | null;
  state: 'done' | 'pending' | 'failed';
}

/** The payment history, oldest first. The cancellation and the money return are separate steps: one can fail without the other. */
export function paymentSteps(booking: BookingDetail): PaymentStep[] {
  const steps: PaymentStep[] = [
    {
      title: 'Guest paid',
      text: 'Paid with PayPal before the request reached you. The money went to your property’s account.',
      at: booking.receivedAt,
      state: 'done',
    },
  ];
  if (booking.approvedAt) {
    steps.push({ title: 'You confirmed', text: 'No money moved. The guest wasn’t charged again.', at: booking.approvedAt, state: 'done' });
  }
  if (booking.cancelledAt) steps.push(cancellationStep(booking, booking.cancelledAt));
  if (booking.moneyReturn) steps.push(moneyReturnStep(booking, booking.moneyReturn));
  return steps;
}

function cancellationStep(booking: BookingDetail, at: string): PaymentStep {
  const free = booking.quantity > 1 ? 'The rooms are free again.' : 'The room is free again.';
  if (booking.bookingStatus === 'CANCELLED_BY_CUSTOMER') {
    const reason = booking.cancellationReason?.trim();
    const text = [reason && `Reason: “${reason}”`, !booking.approvedAt && 'Before you could confirm.', free].filter(Boolean).join(' ');
    return { title: 'The guest cancelled', text, at, state: 'done' };
  }
  return { title: booking.approvedAt ? 'You cancelled' : 'You declined', text: `${free} The guest was told in the RoomScanner app.`, at, state: 'done' };
}

/** What a CP-05 failure code means. CP can also refuse a return itself, so only PayPal's own codes name PayPal. */
const FAILURES: Record<string, string> = {
  RECEIVER_UNREGISTERED: 'PayPal: the receiving account can’t accept payments',
  PAYER_NOT_FOUND: 'We couldn’t find the PayPal account the guest paid with',
  ALREADY_RETURNED: 'Another return for this payment was already made or sent',
};

function failureText(code: string | null) {
  if (!code) return 'The money could not be sent back.';
  return `${FAILURES[code] ?? 'The money could not be sent back'} (${code}).`;
}

function moneyReturnStep(booking: BookingDetail, { status, reference, failureCode, updatedAt }: MoneyReturn): PaymentStep {
  const amount = formatMoney(booking.totalAmount);
  const ref = reference ? ` Ref ${reference}.` : '';
  switch (status) {
    case 'PENDING':
    case 'UNKNOWN_REQUIRES_RECONCILIATION':
      return {
        title: 'Money return started',
        text: `${amount} from your account back to the guest. Separate transfer, not a card refund.${ref}`,
        at: null,
        state: 'pending',
      };
    case 'SUCCEEDED':
      return { title: 'Money returned', text: `PayPal sent ${amount} to the guest.${ref}`, at: updatedAt, state: 'done' };
    case 'FAILED':
      return { title: 'Money return failed', text: failureText(failureCode), at: updatedAt, state: 'failed' };
    case 'UNSUPPORTED':
      return { title: 'Return not supported', text: 'We can’t send money from your account yet, so no transfer was made.', at: updatedAt, state: 'failed' };
  }
}

export interface PaymentNotice {
  tone: 'info' | 'ok' | 'warning';
  text: string;
}

/** The box under the history: what happens next, if anything. */
export function paymentNotice(booking: BookingDetail): PaymentNotice | null {
  if (booking.bookingStatus === 'PENDING' || booking.bookingStatus === 'APPROVED') {
    return {
      tone: 'info',
      text: 'If this stay is cancelled, the guest’s money goes back as a separate transfer from your property’s account. You’ll see that transfer here.',
    };
  }
  switch (booking.moneyReturn?.status) {
    case 'PENDING':
    case 'UNKNOWN_REQUIRES_RECONCILIATION':
      return booking.bookingStatus === 'CANCELLED_BY_CUSTOMER'
        ? { tone: 'info', text: 'You don’t need to approve a guest’s cancellation. We’ll show the return here when PayPal confirms it.' }
        : { tone: 'info', text: 'We’ll update this as soon as PayPal confirms the transfer. Nothing for you to do.' };
    case 'SUCCEEDED':
      return { tone: 'ok', text: 'Done. The original payment and the return are both kept on this booking.' };
    case 'FAILED':
    case 'UNSUPPORTED':
      if (booking.moneyReturn.failureCode === 'ALREADY_RETURNED') {
        return { tone: 'info', text: 'The booking stays cancelled. No second transfer was made.' };
      }
      // Figma says "We resend the same return request" for a failed one, but a failed return is final (contract PP-09, CP-05).
      return { tone: 'warning', text: 'The booking stays cancelled. RoomScanner support will arrange the guest’s money with you directly.' };
    default:
      return null;
  }
}
