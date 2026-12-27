import { describe, expect, it } from 'vitest';
import type { BookingDetail } from '../types';
import { canCancel, priceText, statusOf } from './bookingDetailText';

const NOW = new Date('2027-01-08T09:00:00Z');

function booking(fields: Partial<BookingDetail> = {}): BookingDetail {
  return {
    bookingId: 'bk-1', orderId: 'o-1', providerId: 'p-1', providerName: 'Lotus', branchId: 'b-1', branchAddress: 'Riverside, Da Nang',
    roomId: 'r-1', roomName: 'Deluxe Double', checkIn: '2027-01-18', checkOut: '2027-01-21', quantity: 1, adults: 2, children: 0,
    reservationVersion: 1, bookingStatus: 'APPROVED', totalAmount: { amount: 2_700_000, currency: 'VND' },
    propertyTimeZone: 'Asia/Ho_Chi_Minh', customerName: 'Ngo Thi Lan', receivedAt: '2027-01-04T05:00:00Z', archivedAt: null,
    membership: 'PREMIUM', subtotalAmount: { amount: 3_000_000, currency: 'VND' }, discountPercent: 10,
    approvedAt: '2027-01-04T06:30:00Z', reviewEligibleFrom: '2027-01-18T00:00:00+07:00', cancelledAt: null, cancellationReason: null, moneyReturn: null,
    ...fields,
  };
}

describe('the words of the booking page', () => {
  it('writes "yesterday" with a small y in the middle of the sentence', () => {
    expect(statusOf(booking({ bookingStatus: 'PENDING', receivedAt: '2027-01-07T08:00:00Z' }), NOW).text).toBe('New request, yesterday');
  });

  it('says "Premium" only for a Premium member', () => {
    expect(priceText(booking())).toBe('₫3,000,000, less 10% Premium discount');
    expect(priceText(booking({ membership: 'STANDARD' }))).toBe('₫3,000,000, less 10% discount');
  });

  it('offers Cancel until the day of check-in, on the property’s calendar', () => {
    const stay = booking();

    // 23:59 on 17 Jan and 00:00 on 18 Jan in Vietnam (UTC+7).
    expect(canCancel(stay, new Date('2027-01-17T16:59:00Z'))).toBe(true);
    expect(canCancel(stay, new Date('2027-01-17T17:00:00Z'))).toBe(false);
    expect(canCancel({ ...stay, bookingStatus: 'PENDING' }, NOW)).toBe(false);
  });
});
