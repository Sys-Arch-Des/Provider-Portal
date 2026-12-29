// Words and formats of the Bookings list (Figma "2.6 Bookings"). Pure functions; `now` is passed in so tests are exact.
import { formatMoney, type Money } from '../../../utils/money';
import type { ToastInput } from '../../../components/headless/useToastQueue';
import type { ConfirmOptions } from '../../../components/headless/useConfirmDialog';
import type { ActionOutcome } from '../headless/useBookingActions';
import { BOOKING_TABS, tabOf, type BookingListItem, type BookingTab } from '../types';

const MONTHS = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'];
const DAY_MS = 24 * 60 * 60 * 1000;

function parts(date: string) {
  const [year, month, day] = date.split('-').map(Number);
  return { year, month, day, time: Date.UTC(year, month - 1, day) };
}

export function plural(n: number, one: string, many: string) {
  return `${n} ${n === 1 ? one : many}`;
}

export function nightsBetween(checkIn: string, checkOut: string) {
  return Math.round((parts(checkOut).time - parts(checkIn).time) / DAY_MS);
}

/** The big number of the date column: the check-in day. */
export function checkInDay(booking: BookingListItem) {
  return String(parts(booking.checkIn).day);
}

/** The line under it: "Jan → 16, 4 nights" (the check-out month is added when the stay crosses a month). */
export function stayText(booking: BookingListItem) {
  const inn = parts(booking.checkIn);
  const out = parts(booking.checkOut);
  const to = out.month === inn.month ? String(out.day) : `${out.day} ${MONTHS[out.month - 1]}`;
  return `${MONTHS[inn.month - 1]} → ${to}, ${plural(nightsBetween(booking.checkIn, booking.checkOut), 'night', 'nights')}`;
}

/** "12–16 Jan", or "30 Jan – 2 Feb" when the stay crosses a month. */
export function datesText({ checkIn, checkOut }: Pick<BookingListItem, 'checkIn' | 'checkOut'>) {
  const inn = parts(checkIn);
  const out = parts(checkOut);
  const month = (m: number) => MONTHS[m - 1];
  return inn.month === out.month && inn.year === out.year
    ? `${inn.day}–${out.day} ${month(out.month)}`
    : `${inn.day} ${month(inn.month)} – ${out.day} ${month(out.month)}`;
}

export function guestsText(booking: Pick<BookingListItem, 'adults' | 'children'>) {
  const adults = plural(booking.adults, 'adult', 'adults');
  return booking.children > 0 ? `${adults}, ${plural(booking.children, 'child', 'children')}` : adults;
}

/** "2 × Deluxe Double · 3 adults, 1 child". */
export function roomText(booking: BookingListItem) {
  const room = booking.quantity > 1 ? `${booking.quantity} × ${booking.roomName}` : booking.roomName;
  return `${room} · ${guestsText(booking)}`;
}

/** The calendar date of a moment in a time zone, as `YYYY-MM-DD`. */
export function dateIn(timeZone: string, moment: Date) {
  return new Intl.DateTimeFormat('en-CA', { timeZone, year: 'numeric', month: '2-digit', day: '2-digit' }).format(moment);
}

/**
 * "just now", "4 min ago", "3 hours ago", then "Yesterday" and the date. Days are the property's calendar days
 * (`timeZone`), so a request that arrived at 2 a.m. there is not shown under the day before.
 */
export function timeAgo(iso: string, now: Date, timeZone = 'UTC') {
  const then = new Date(iso);
  const minutes = Math.floor((now.getTime() - then.getTime()) / 60_000);
  if (minutes < 1) return 'just now';
  if (minutes < 60) return `${minutes} min ago`;
  if (minutes < 24 * 60) return `${plural(Math.floor(minutes / 60), 'hour', 'hours')} ago`;
  const day = dateIn(timeZone, then);
  if (nightsBetween(day, dateIn(timeZone, now)) === 1) return 'Yesterday';
  const { month, day: dayOfMonth } = parts(day);
  return `${dayOfMonth} ${MONTHS[month - 1]}`;
}

/** The guest's name, or "Guest" when PP-04 sent none. */
export function guestName(booking: Pick<BookingListItem, 'customerName'>) {
  return booking.customerName?.trim() || 'Guest';
}

/**
 * What declining or cancelling does, and why. Both dialogs say the same (Figma 60:1691, 9:1144). Figma calls the reason a
 * message that the guest gets by email, but CP-01 has no field for it, so it never leaves the Provider Portal.
 */
function giveBackDialog(booking: BookingListItem) {
  const rooms = booking.quantity > 1 ? `${booking.quantity} × ${booking.roomName}. The rooms become` : `${booking.roomName}. The room becomes`;
  return {
    message: `${datesText(booking)} · ${rooms} free again, and the guest gets ${formatMoney(booking.totalAmount)} back as a separate transfer from your account.`,
    reason: { label: 'Reason', required: true, maxLength: 500, hint: 'We save this with the booking. The guest doesn’t see it.' },
    tone: 'danger' as const,
  };
}

/** The words of the Decline dialog (Figma 60:1691). It says "the guest": we can't tell a first name from a full name. */
export function declineDialog(booking: BookingListItem): ConfirmOptions {
  const name = booking.customerName?.trim();
  return {
    ...giveBackDialog(booking),
    title: name ? `Decline ${name}’s request?` : 'Decline this request?',
    confirmLabel: 'Decline and return money',
    cancelLabel: 'Keep request',
  };
}

/** The words of the Cancel booking dialog (Figma 9:1144, phone 67:1517). */
export function cancelDialog(booking: BookingListItem): ConfirmOptions {
  const name = booking.customerName?.trim();
  return {
    ...giveBackDialog(booking),
    title: name ? `Cancel ${name}’s stay?` : 'Cancel this stay?',
    confirmLabel: 'Cancel and return money',
    cancelLabel: 'Keep booking',
  };
}

/** The Booking Service refused: a booking can be cancelled or declined only before its check-in day. Trying again can't help. */
const NOT_CANCELLABLE: ToastInput = {
  message: 'This booking can’t be cancelled any more, because the check-in day has started.',
  tone: 'danger',
  durationMs: 0,
};

/** The message after Cancel booking. One that says the booking changed, or that we can't tell, stays until it is closed. */
export function cancelToast(booking: BookingListItem, outcome: ActionOutcome): ToastInput {
  const name = booking.customerName?.trim() || 'the guest';
  const Name = booking.customerName?.trim() || 'The guest';
  switch (outcome.kind) {
    case 'done':
      return { message: `Booking cancelled. ${Name} gets ${formatMoney(booking.totalAmount)} back.`, tone: 'ok' };
    case 'failed':
      if (outcome.reason === 'not-cancellable') return NOT_CANCELLABLE;
      return { message: `We couldn’t cancel the stay of ${name}. Please try again.`, tone: 'danger' };
    case 'unknown':
      return { message: `We can’t tell if the stay of ${name} was cancelled. Reload the page to check.`, tone: 'danger', durationMs: 0 };
    case 'changed': {
      const what =
        outcome.booking?.bookingStatus === 'CANCELLED_BY_CUSTOMER' ? `${name} cancelled it.`
        : outcome.booking?.bookingStatus === 'COMPLETED' ? `${name} has checked out.`
        : 'it can’t be cancelled any more.';
      return { message: `This booking just changed: ${what} We’ve updated the page.`, tone: 'info', durationMs: 0 };
    }
  }
}

/** After a cancel that worked, when the booking could not be read again. */
export const MONEY_RETURN_NOT_LOADED: ToastInput = {
  message: 'We couldn’t load the money return. Reload the page to see it.',
  tone: 'info',
  durationMs: 0,
};

/** The message after Confirm or Decline. One that says the booking changed stays until it is closed, as in Figma. */
export function outcomeToast(action: 'confirm' | 'decline', booking: BookingListItem, outcome: ActionOutcome): ToastInput {
  const name = booking.customerName?.trim() || 'the guest';
  const Name = booking.customerName?.trim() || 'The guest';
  if (outcome.kind === 'done') {
    // Figma adds "and started your payout", but no money moves with pay-now, and with escrow CP has only been asked.
    return action === 'confirm'
      ? { message: `Booking confirmed. ${Name} gets an email.`, tone: 'ok' }
      : { message: `Request declined. ${Name} gets ${formatMoney(booking.totalAmount)} back.`, tone: 'ok' };
  }
  if (outcome.kind === 'failed') {
    if (outcome.reason === 'payment-not-received') {
      return { message: `The payment from ${name} hasn’t arrived yet, so this booking can’t be confirmed.`, tone: 'danger' };
    }
    if (outcome.reason === 'not-cancellable') return NOT_CANCELLABLE;
    return { message: `We couldn’t ${action} the request from ${name}. Please try again.`, tone: 'danger' };
  }
  if (outcome.kind === 'unknown') {
    const done = action === 'confirm' ? 'confirmed' : 'declined';
    return { message: `We can’t tell if the request from ${name} was ${done}. Reload the page to check.`, tone: 'danger', durationMs: 0 };
  }
  const changed = (what: string): ToastInput => ({ message: `This booking just changed: ${what} We’ve updated your list.`, tone: 'info', durationMs: 0 });
  switch (outcome.booking?.bookingStatus) {
    case 'CANCELLED_BY_CUSTOMER':
      return changed(`${name} cancelled it.`);
    case 'CANCELLED_BY_PROVIDER':
      return changed('it was already declined.');
    case 'APPROVED':
      return changed(action === 'decline' ? 'it was already confirmed, so nothing was cancelled.' : 'it was already confirmed.');
    default:
      return changed('it is not a new request any more.');
  }
}

/** The message after Archive or Unarchive. */
export function archiveToast(action: 'archive' | 'unarchive', booking: BookingListItem, outcome: ActionOutcome): ToastInput {
  const theBooking = `the booking of ${booking.customerName?.trim() || 'the guest'}`;
  switch (outcome.kind) {
    case 'done': {
      if (action === 'archive') return { message: 'Booking archived. Nothing changes for the guest or the money.', tone: 'ok' };
      const tab = tabOf({ ...booking, archivedAt: null });
      return { message: `Booking unarchived. It’s back in ${BOOKING_TABS.find((t) => t.value === tab)?.label}.`, tone: 'ok' };
    }
    case 'failed':
      return { message: `We couldn’t ${action} ${theBooking}. Please try again.`, tone: 'danger' };
    case 'unknown':
      return { message: `We can’t tell if ${theBooking} was ${action}d. Reload the page to check.`, tone: 'danger', durationMs: 0 };
    case 'changed':
      return { message: `We couldn’t ${action} ${theBooking}, because it just changed.`, tone: 'info', durationMs: 0 };
  }
}

/** What is under the total: for a request, the money is already paid. */
export function moneyNote(booking: BookingListItem) {
  switch (booking.bookingStatus) {
    case 'PENDING':
    case 'APPROVED':
      return 'paid';
    case 'COMPLETED':
      return 'checked out';
    default:
      return 'cancelled';
  }
}

/** The sum of the totals, or null when the bookings are in different currencies. */
export function totalOf(bookings: readonly BookingListItem[]): Money | null {
  if (bookings.length === 0) return null;
  const currency = bookings[0].totalAmount.currency;
  if (bookings.some((b) => b.totalAmount.currency !== currency)) return null;
  return { amount: bookings.reduce((sum, b) => sum + b.totalAmount.amount, 0), currency };
}

export const EMPTY_STATE: Record<BookingTab, { title: string; text: string }> = {
  new: { title: 'No new requests', text: 'New requests show up here first, newest at the top.' },
  confirmed: { title: 'No confirmed bookings', text: 'Bookings you confirm show up here, the next arrival first.' },
  cancelled: { title: 'No cancelled bookings', text: 'Bookings that you or the guest cancel show up here.' },
  'checked-out': { title: 'No past stays yet', text: 'Stays show up here after the guest checks out.' },
  archived: { title: 'Nothing archived', text: 'Archived bookings are hidden from your lists.' },
};

/** The sentence under the page title: the words, and the amount the guests have paid (shown in bold) when it is known. */
export function leadText(tab: BookingTab, newRequests: readonly BookingListItem[]): { lead: string; paid: string | null } {
  if (tab === 'archived') {
    return { lead: 'Archived bookings are hidden from your lists. Nothing changes for the guest or the money.', paid: null };
  }
  if (newRequests.length === 0) return { lead: "You're all caught up.", paid: null };
  const waiting = `${plural(newRequests.length, 'new request is', 'new requests are')} waiting for you.`;
  const total = totalOf(newRequests);
  return total ? { lead: `${waiting} Guests have already paid`, paid: formatMoney(total) } : { lead: waiting, paid: null };
}

export function footerText(tab: BookingTab, shown: number) {
  const noun = tab === 'new' ? ['request', 'requests'] : ['booking', 'bookings'];
  return `Showing all ${plural(shown, noun[0], noun[1])}`;
}
