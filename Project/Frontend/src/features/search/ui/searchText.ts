// Words and formats of Guest view (Figma "2.5 Guest view"). Pure functions.
import { PROVIDER_CATEGORIES } from '../../profile';
import { AMENITIES, ROOM_TYPE_LABELS } from '../../rooms';
import type { Filters, GuestRoom, ProviderSummary, RoomListing, Stay } from '../types';

const MONTHS = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'];

export const plural = (n: number, one: string, many: string) => `${n} ${n === 1 ? one : many}`;

/** "18–21 Jan", or "30 Jan – 2 Feb" when the stay crosses a month. */
export function datesText({ checkIn, checkOut }: Pick<Stay, 'checkIn' | 'checkOut'>): string {
  if (!checkIn || !checkOut) return 'Choose dates';
  const [, inMonth, inDay] = checkIn.split('-').map(Number);
  const [, outMonth, outDay] = checkOut.split('-').map(Number);
  if (checkIn.slice(0, 7) === checkOut.slice(0, 7)) return `${inDay}–${outDay} ${MONTHS[outMonth - 1]}`;
  return `${inDay} ${MONTHS[inMonth - 1]} – ${outDay} ${MONTHS[outMonth - 1]}`;
}

/** "3 adults, 1 child" as in Figma, or "4 guests, 2 rooms": both together do not fit in the box. */
export function guestsText({ adults, children, rooms }: Pick<Stay, 'adults' | 'children' | 'rooms'>, join = ', '): string {
  if (rooms > 1) return `${plural(adults + children, 'guest', 'guests')}, ${rooms} rooms`;
  const parts = [plural(adults, 'adult', 'adults')];
  if (children > 0) parts.push(plural(children, 'child', 'children'));
  return parts.join(join);
}

const categoryLabel = (code: string) => PROVIDER_CATEGORIES.find((c) => c.value === code)?.label ?? code;
const amenityLabel = (code: string) => AMENITIES.find((a) => a.code === code)?.label ?? code;

/** "Hotel · Free Wi-Fi, Private bathroom": the category and the first two services. */
export function metaText(p: ProviderSummary): string {
  return [categoryLabel(p.category), p.amenities.slice(0, 2).map(amenityLabel).join(', ')].filter(Boolean).join(' · ');
}

/** "Double bed · up to 2 guests" */
export function roomMetaText(room: RoomListing): string {
  return `${ROOM_TYPE_LABELS[room.roomType]} · up to ${plural(room.capacity, 'guest', 'guests')}`;
}

export const leftText = (free: number) => `${plural(free, 'room', 'rooms')} left`;

/** "4 rooms left on these dates" */
export const freeText = (free: number) => (free > 0 ? `${leftText(free)} on these dates` : 'No rooms left on these dates');

/** "2 rooms · 3 adults, 1 child" */
export function partyText(stay: Pick<Stay, 'adults' | 'children' | 'rooms'>): string {
  return `${plural(stay.rooms, 'room', 'rooms')} · ${guestsText({ ...stay, rooms: 1 })}`;
}

/** "4.6 from 212 reviews" */
export function ratingText({ overallRating, ratingCount }: Pick<GuestRoom, 'overallRating' | 'ratingCount'>): string {
  return overallRating === null ? 'No reviews yet' : `${overallRating.toFixed(1)} from ${plural(ratingCount, 'review', 'reviews')}`;
}

/** The search sends no total, so the exact number is known only once the last page is here. */
export function countText(shown: number, hasMore: boolean, city: string): string {
  return hasMore ? `First ${plural(shown, 'property', 'properties')} in ${city}` : `${plural(shown, 'property', 'properties')} in ${city}`;
}

export function noMatchText(stay: Stay, filters: Filters, city: string): string {
  const filtered = filters.categories.length + filters.amenities.length > 0;
  const named = stay.q ? ` matching “${stay.q}”` : '';
  const found = `No property${named} in ${city} has a free room for ${guestsText({ ...stay, rooms: 1 }, ' and ')} on ${datesText(stay)}`;
  const rooms = stay.rooms > 1 ? ` in ${stay.rooms} rooms` : '';
  const advice = [stay.q ? 'another name' : 'other dates', filtered ? 'remove a filter' : 'fewer guests'].join(' or ');
  return `${found}${rooms}${filtered ? ' with these filters' : ''}. Try ${advice}.`;
}
