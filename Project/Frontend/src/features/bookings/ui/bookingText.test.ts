import { describe, expect, it } from 'vitest';
import type { BookingListItem } from '../types';
import { cancelDialog, cancelToast, checkInDay, datesText, declineDialog, footerText, guestName, guestsText, leadText, moneyNote, nightsBetween, outcomeToast, roomText, stayText, timeAgo, totalOf } from './bookingText';

function booking(overrides: Partial<BookingListItem> = {}): BookingListItem {
  return {
    bookingId: 'bk-1', orderId: 'o-1', providerId: 'p-1', providerName: 'Lotus', branchId: 'b-1', branchAddress: 'Riverside, Da Nang',
    roomId: 'r-1', roomName: 'Deluxe Double', checkIn: '2027-01-12', checkOut: '2027-01-16', quantity: 1, adults: 2, children: 0,
    reservationVersion: 1, bookingStatus: 'PENDING', totalAmount: { amount: 6_400_000, currency: 'VND' },
    propertyTimeZone: 'Asia/Ho_Chi_Minh', customerName: 'Nguyen Thi Mai', receivedAt: '2027-01-08T08:56:00Z', archivedAt: null,
    ...overrides,
  };
}

describe('dates', () => {
  it('writes the check-in day big and the stay under it, as in Figma', () => {
    const b = booking();

    expect(checkInDay(b)).toBe('12');
    expect(stayText(b)).toBe('Jan → 16, 4 nights');
  });

  it('adds the month of the check-out when the stay crosses a month, and says "1 night"', () => {
    expect(stayText(booking({ checkIn: '2027-01-30', checkOut: '2027-02-02' }))).toBe('Jan → 2 Feb, 3 nights');
    expect(stayText(booking({ checkIn: '2027-01-14', checkOut: '2027-01-15' }))).toBe('Jan → 15, 1 night');
    expect(nightsBetween('2027-02-27', '2027-03-02')).toBe(3);
  });
});

describe('the Decline dialog', () => {
  it('writes the month once, or twice when the stay crosses a month', () => {
    expect(datesText(booking())).toBe('12–16 Jan');
    expect(datesText(booking({ checkIn: '2027-01-30', checkOut: '2027-02-02' }))).toBe('30 Jan – 2 Feb');
  });

  it('speaks of one room in the singular, and does without a name', () => {
    const { title, message } = declineDialog(booking({ customerName: null }));

    expect(title).toBe('Decline this request?');
    expect(message).toMatch(/^12–16 Jan · Deluxe Double\. The room becomes free again/);
  });
});

describe('the message after an action', () => {
  it.each([
    ['CANCELLED_BY_CUSTOMER', 'This booking just changed: Nguyen Thi Mai cancelled it. We’ve updated your list.'],
    ['CANCELLED_BY_PROVIDER', 'This booking just changed: it was already declined. We’ve updated your list.'],
    ['APPROVED', 'This booking just changed: it was already confirmed, so nothing was cancelled. We’ve updated your list.'],
    ['COMPLETED', 'This booking just changed: it is not a new request any more. We’ve updated your list.'],
  ] as const)('explains %s, and stays until it is closed', (bookingStatus, message) => {
    expect(outcomeToast('decline', booking(), { kind: 'changed', booking: booking({ bookingStatus }) })).toMatchObject({ message, durationMs: 0 });
  });

  it('says so when the result is not known', () => {
    expect(outcomeToast('decline', booking(), { kind: 'unknown' }).message).toBe(
      'We can’t tell if the request from Nguyen Thi Mai was declined. Reload the page to check.',
    );
  });

  it('says a request can’t be declined on its check-in day, instead of "Please try again"', () => {
    const toast = outcomeToast('decline', booking(), { kind: 'failed', reason: 'not-cancellable' });

    expect(toast.message).toBe('This booking can’t be cancelled any more, because the check-in day has started.');
    expect(toast).toMatchObject({ tone: 'danger', durationMs: 0 });
    expect(cancelToast(booking(), { kind: 'failed', reason: 'not-cancellable' }).message).toBe(toast.message);
  });

  it('reads well without a name', () => {
    const noName = booking({ customerName: null });

    expect(outcomeToast('confirm', noName, { kind: 'done' }).message).toBe('Booking confirmed. The guest gets an email.');
    expect(outcomeToast('decline', noName, { kind: 'failed', reason: 'other' }).message).toBe('We couldn’t decline the request from the guest. Please try again.');
  });
});

describe('Cancel booking', () => {
  it('reads well without a name and with more rooms', () => {
    const noName = booking({ customerName: null, quantity: 2 });

    expect(cancelDialog(noName).title).toBe('Cancel this stay?');
    expect(cancelDialog(noName).message).toMatch(/^12–16 Jan · 2 × Deluxe Double\. The rooms become free again/);
    expect(cancelToast(noName, { kind: 'done' }).message).toBe('Booking cancelled. The guest gets ₫6,400,000 back.');
  });

  it.each([
    ['COMPLETED', 'Nguyen Thi Mai has checked out.'],
    ['PENDING', 'it can’t be cancelled any more.'],
  ] as const)('explains %s, and stays until it is closed', (bookingStatus, what) => {
    expect(cancelToast(booking(), { kind: 'changed', booking: booking({ bookingStatus }) })).toMatchObject({
      message: `This booking just changed: ${what} We’ve updated the page.`,
      durationMs: 0,
    });
  });
});

describe('guests and rooms', () => {
  it('says adults and children in the singular and the plural', () => {
    expect(guestsText({ adults: 1, children: 0 })).toBe('1 adult');
    expect(guestsText({ adults: 3, children: 1 })).toBe('3 adults, 1 child');
    expect(guestsText({ adults: 2, children: 2 })).toBe('2 adults, 2 children');
  });

  it('puts the number of rooms in front only when it is more than one', () => {
    expect(roomText(booking())).toBe('Deluxe Double · 2 adults');
    expect(roomText(booking({ quantity: 2, adults: 3, children: 1 }))).toBe('2 × Deluxe Double · 3 adults, 1 child');
  });
});

describe('timeAgo', () => {
  const now = new Date('2027-01-08T09:00:00Z');

  it.each([
    ['2027-01-08T09:00:00Z', 'just now'],
    ['2027-01-08T08:56:00Z', '4 min ago'],
    ['2027-01-08T08:01:00Z', '59 min ago'],
    ['2027-01-08T08:00:00Z', '1 hour ago'],
    ['2027-01-08T06:00:00Z', '3 hours ago'],
    ['2027-01-07T08:00:00Z', 'Yesterday'],
    ['2027-01-03T10:00:00Z', '3 Jan'],
  ])('%s is "%s"', (iso, expected) => {
    expect(timeAgo(iso, now)).toBe(expected);
  });

  it('counts days in the time zone of the property, not in UTC', () => {
    const vietnam = 'Asia/Ho_Chi_Minh';
    const later = new Date('2027-01-08T09:00:00Z'); // 16:00 on 8 Jan there

    // 03:00 on 7 Jan in Vietnam is still 6 Jan in UTC.
    expect(timeAgo('2027-01-06T20:00:00Z', later, vietnam)).toBe('Yesterday');
    expect(timeAgo('2027-01-06T20:00:00Z', later)).toBe('6 Jan'); // in UTC the same moment is two days back
    expect(timeAgo('2027-01-03T20:00:00Z', later, vietnam)).toBe('4 Jan');
  });

  it('is not "Yesterday" for something two calendar days old', () => {
    expect(timeAgo('2027-01-06T10:00:00Z', new Date('2027-01-08T09:00:00Z'), 'Asia/Ho_Chi_Minh')).toBe('6 Jan');
  });
});

describe('guestName', () => {
  it('says "Guest" when PP-04 sent no name', () => {
    expect(guestName({ customerName: 'Nguyen Thi Mai' })).toBe('Nguyen Thi Mai');
    expect(guestName({ customerName: null })).toBe('Guest');
    expect(guestName({ customerName: '  ' })).toBe('Guest');
  });
});

describe('money', () => {
  it('sums bookings of one currency and gives nothing for a mix, so a wrong total is never shown', () => {
    const vnd = booking();
    const usd = booking({ totalAmount: { amount: 20_000, currency: 'USD' } });

    expect(totalOf([vnd, vnd])).toEqual({ amount: 12_800_000, currency: 'VND' });
    expect(totalOf([vnd, usd])).toBeNull();
    expect(totalOf([])).toBeNull();
  });

  it('says what is under the total for each status', () => {
    expect(moneyNote(booking({ bookingStatus: 'PENDING' }))).toBe('paid');
    expect(moneyNote(booking({ bookingStatus: 'COMPLETED' }))).toBe('checked out');
    expect(moneyNote(booking({ bookingStatus: 'CANCELLED_BY_PROVIDER' }))).toBe('cancelled');
  });
});

describe('page sentences', () => {
  it('leads with the waiting requests and what the guests have paid', () => {
    expect(leadText('new', [booking(), booking()])).toEqual({
      lead: '2 new requests are waiting for you. Guests have already paid',
      paid: '₫12,800,000',
    });
    expect(leadText('confirmed', [booking()])).toEqual({
      lead: '1 new request is waiting for you. Guests have already paid',
      paid: '₫6,400,000',
    });
  });

  it('is calm when nothing is waiting, and explains the archive on its own tab', () => {
    expect(leadText('new', [])).toEqual({ lead: "You're all caught up.", paid: null });
    expect(leadText('archived', [booking()]).lead).toContain('Nothing changes for the guest or the money.');
  });

  it('leaves the amount out when the requests are in different currencies', () => {
    const usd = booking({ totalAmount: { amount: 20_000, currency: 'USD' } });

    expect(leadText('new', [booking(), usd])).toEqual({ lead: '2 new requests are waiting for you.', paid: null });
  });

  it('counts requests on the first tab and bookings on the others', () => {
    expect(footerText('new', 6)).toBe('Showing all 6 requests');
    expect(footerText('confirmed', 1)).toBe('Showing all 1 booking');
  });
});
