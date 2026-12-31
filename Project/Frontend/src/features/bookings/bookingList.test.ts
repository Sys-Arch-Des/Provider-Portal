import { describe, expect, it } from 'vitest';
import { ALL_PROPERTIES, countByTab, filterableProperties, propertiesOf, visibleBookings, withChange } from './bookingList';
import { createMockBookingService } from './services/bookingService.mock';
import { tabOf, type BookingListItem } from './types';

const NOW = new Date('2027-01-08T09:00:00Z');
const bookings: Promise<BookingListItem[]> = createMockBookingService(0, () => NOW).listBookings();

const names = (items: BookingListItem[]) => items.map((b) => b.customerName);

describe('tabOf', () => {
  it('puts each status in the tab Figma names, and an archived booking only in Archived', async () => {
    const all = await bookings;
    const byName = (n: string) => all.find((b) => b.customerName === n)!;

    expect(tabOf(byName('Nguyen Thi Mai'))).toBe('new');
    expect(tabOf(byName('Bui Quang Huy'))).toBe('confirmed');
    expect(tabOf(byName('Do Thi Hoa'))).toBe('cancelled'); // by the customer
    expect(tabOf(byName('Truong Minh Tam'))).toBe('cancelled'); // by the provider
    expect(tabOf(byName('Luu Bao Ngoc'))).toBe('checked-out');
    expect(tabOf(byName('Vu Khanh Chi'))).toBe('archived'); // COMPLETED, but archived
  });
});

describe('propertiesOf', () => {
  it('lists each property once, in the order they first appear', async () => {
    expect((await propertiesOf(await bookings)).map((p) => p.name)).toEqual([
      'Riverside, Da Nang',
      'Old Town, Hoi An',
      'District 1, Ho Chi Minh City',
    ]);
  });

  it('offers no filter when two properties have no name, so the provider is never shown two "Your property"', async () => {
    const [first] = await bookings;
    const riverside = { ...first, branchId: 'b-1', branchAddress: 'Riverside, Da Nang' };
    const unnamed1 = { ...first, branchId: 'b-2', branchAddress: null };
    const unnamed2 = { ...first, branchId: 'b-3', branchAddress: null };

    expect(filterableProperties([riverside, unnamed1]).map((p) => p.name)).toEqual(['Riverside, Da Nang', 'Your property']);
    expect(filterableProperties([riverside, unnamed1, unnamed2])).toEqual([]);
  });

  it('says "Your property" for a property without a name', async () => {
    const [first] = await bookings;
    expect(propertiesOf([{ ...first, branchAddress: null }, { ...first, branchId: 'b-2', branchAddress: '  ' }]).map((p) => p.name)).toEqual([
      'Your property',
      'Your property',
    ]);
  });
});

describe('countByTab', () => {
  it('counts every tab, and counts only the open property when one is chosen', async () => {
    const all = await bookings;

    expect(countByTab(all, ALL_PROPERTIES)).toEqual({ new: 6, confirmed: 3, cancelled: 2, 'checked-out': 2, archived: 1 });
    expect(countByTab(all, 'b-old-town')).toEqual({ new: 2, confirmed: 1, cancelled: 1, 'checked-out': 0, archived: 1 });
  });
});

describe('visibleBookings', () => {
  it('shows new requests with the newest first', async () => {
    const shown = visibleBookings(await bookings, 'new', ALL_PROPERTIES);

    expect(names(shown)).toEqual([
      'Nguyen Thi Mai',
      'Tran Minh Duc',
      'Le Hoang Anh',
      'Pham Quoc Bao',
      'Vo Thanh Huong',
      'Dang Gia Linh',
    ]);
  });

  it('shows confirmed bookings with the next arrival first', async () => {
    expect(names(visibleBookings(await bookings, 'confirmed', ALL_PROPERTIES))).toEqual([
      'Bui Quang Huy',
      'Ngo Thi Lan',
      'Hoang Van Nam',
    ]);
  });

  it('shows past stays with the most recent first', async () => {
    expect(names(visibleBookings(await bookings, 'checked-out', ALL_PROPERTIES))).toEqual(['Luu Bao Ngoc', 'Phan Duc Thang']);
  });

  it('filters by property and does not change the list it is given', async () => {
    const all = await bookings;
    const copy = [...all];

    expect(names(visibleBookings(all, 'new', 'b-district-1'))).toEqual(['Pham Quoc Bao']);
    expect(all).toEqual(copy);
  });
});

describe('withChange', () => {
  it('takes a newer answer, and from one with the same version only the archive time', async () => {
    const booking = (await bookings)[0]; // PENDING, version 1
    const answer = { bookingId: booking.bookingId, bookingStatus: 'APPROVED' as const, reservationVersion: 2 };

    expect(withChange(booking, answer).bookingStatus).toBe('APPROVED');
    expect(withChange(booking, { ...answer, reservationVersion: 1 })).toBe(booking);

    const archived = withChange(booking, { ...answer, reservationVersion: 1, archivedAt: NOW.toISOString() });
    expect(archived).toEqual({ ...booking, archivedAt: NOW.toISOString() });
    expect(withChange(archived, { ...answer, reservationVersion: 1, archivedAt: null })).toEqual(booking);
  });
});
