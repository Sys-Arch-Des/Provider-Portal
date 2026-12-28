// Pure rules of the Bookings list: which bookings a tab shows, in which order, and the counts on the tabs.
import type { BookingChange } from './services/bookingService';
import { tabOf, type BookingListItem, type BookingTab } from './types';

export const ALL_PROPERTIES = 'all';

export interface PropertyOption {
  branchId: string;
  /** The property's name as the list shows it, for example "Riverside, Da Nang". */
  name: string;
  /** False when no name is known and `name` is "Your property". */
  named: boolean;
}

/** The property's name, or "Your property" when neither the Booking Service nor the room service gave one. */
export function propertyName(booking: Pick<BookingListItem, 'branchAddress'>) {
  return booking.branchAddress?.trim() || 'Your property';
}

/** The properties that have bookings, in the order they first appear. */
export function propertiesOf(items: readonly BookingListItem[]): PropertyOption[] {
  const seen = new Map<string, PropertyOption>();
  for (const b of items) {
    if (!seen.has(b.branchId)) seen.set(b.branchId, { branchId: b.branchId, name: propertyName(b), named: !!b.branchAddress?.trim() });
  }
  return [...seen.values()];
}

/**
 * The properties the filter offers. None when two or more have no name: they would all read "Your property" and the
 * provider could not tell them apart. The list then shows all properties.
 */
export function filterableProperties(items: readonly BookingListItem[]): PropertyOption[] {
  const properties = propertiesOf(items);
  return properties.filter((p) => !p.named).length > 1 ? [] : properties;
}

/** The bookings of one property, or of all of them. */
export function inProperty(items: readonly BookingListItem[], branchId: string) {
  return branchId === ALL_PROPERTIES ? [...items] : items.filter((b) => b.branchId === branchId);
}

export function countByTab(items: readonly BookingListItem[], branchId: string): Record<BookingTab, number> {
  const counts: Record<BookingTab, number> = { new: 0, confirmed: 0, cancelled: 0, 'checked-out': 0, archived: 0 };
  for (const b of inProperty(items, branchId)) counts[tabOf(b)] += 1;
  return counts;
}

// New requests: newest first, so the one that just arrived is on top. Confirmed: the next arrival first.
// The other tabs are history: the most recent stay first. (Figma fixes only "newest pending first".)
const ORDER: Record<BookingTab, (a: BookingListItem, b: BookingListItem) => number> = {
  new: (a, b) => b.receivedAt.localeCompare(a.receivedAt),
  confirmed: (a, b) => a.checkIn.localeCompare(b.checkIn),
  cancelled: (a, b) => b.checkIn.localeCompare(a.checkIn),
  'checked-out': (a, b) => b.checkIn.localeCompare(a.checkIn),
  archived: (a, b) => (b.archivedAt ?? '').localeCompare(a.archivedAt ?? ''),
};

export function visibleBookings(items: readonly BookingListItem[], tab: BookingTab, branchId: string) {
  return inProperty(items, branchId)
    .filter((b) => tabOf(b) === tab)
    .sort(ORDER[tab]);
}

/**
 * The booking after an action's answer. An answer that is not newer than the booking changes only the archive time:
 * archiving does not raise the version.
 */
export function withChange<B extends BookingListItem>(booking: B, change: BookingChange): B {
  if (change.reservationVersion > booking.reservationVersion) return { ...booking, ...change };
  return change.archivedAt === undefined ? booking : { ...booking, archivedAt: change.archivedAt };
}
