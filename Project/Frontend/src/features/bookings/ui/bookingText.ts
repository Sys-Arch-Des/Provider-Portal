// Words and formats of the Bookings list (Figma "2.6 Bookings"). Pure functions; `now` is passed in so tests are exact.
import { formatMoney, type Money } from '../../../utils/money';
import type { BookingListItem, BookingTab } from '../types';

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
function dateIn(timeZone: string, moment: Date) {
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
