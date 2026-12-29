// Small display helpers shared by the rooms components.
import { formatMoney } from '../../../utils/money';
import type { RoomImageView, RoomView, Tonight } from '../types';

// The price limit of Room Service, in minor units.
const MAX_PRICE_MINOR = 10_000_000_000;

export const plural = (n: number, one: string, many: string) => `${n.toLocaleString('en-US')} ${n === 1 ? one : many}`;

export const editPath = (room: RoomView) => `/rooms/${encodeURIComponent(room.roomId)}/edit`;

export const sortedImages = (room: RoomView): RoomImageView[] =>
  [...room.images].sort((a, b) => a.sortOrder - b.sortOrder);

export const coverOf = (room: RoomView): RoomImageView | undefined => sortedImages(room)[0];

/** "4 booked tonight", "1 new request", both, or "all free". */
export function tonightText({ booked, newRequests }: Tonight): string {
  const parts = [booked > 0 && `${booked} booked tonight`, newRequests > 0 && plural(newRequests, 'new request', 'new requests')];
  return parts.filter(Boolean).join(' · ') || 'all free';
}

/** What is wrong with a price above the limit, in the room's currency; undefined when it is not above it. */
export const priceLimitError = (amount: number, currency: string): string | undefined =>
  amount > MAX_PRICE_MINOR ? `Enter at most ${formatMoney({ amount: MAX_PRICE_MINOR, currency })}.` : undefined;

/** Timestamp -> "2 Nov 2026", in the browser's time zone. */
export const formatDate = (timestamp: string) =>
  new Date(timestamp).toLocaleDateString('en-GB', { day: 'numeric', month: 'short', year: 'numeric' });

/** "2027-01-18" -> "Mon 18 Jan" */
export function formatNight(isoDate: string): string {
  const date = new Date(`${isoDate}T00:00:00Z`);
  const part = (options: Intl.DateTimeFormatOptions) => date.toLocaleDateString('en-GB', { ...options, timeZone: 'UTC' });
  return `${part({ weekday: 'short' })} ${part({ day: 'numeric' })} ${part({ month: 'short' })}`;
}
