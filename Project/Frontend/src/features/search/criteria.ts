// The rules of a search and its place in the address bar. The URL is the only copy of the current search (FE-L05), so
// Back, reload and a shared link all open the same results. Pure functions; `today` is passed in so tests are exact.
import type { ProviderCategory } from '../profile';
import type { Filters, Stay } from './types';

/** Decision D25: the search (PP-01, PP-02) and the quote (PP-08) refuse a longer stay. */
export const MAX_NIGHTS = 30;
export const MAX_GUESTS = 30;
/** Our own limit: the contract gives none. */
export const MAX_KEYWORD = 100;

const DAY_MS = 24 * 60 * 60 * 1000;
const CATEGORIES: readonly ProviderCategory[] = ['RESORT', 'HOTEL', 'MOTEL_HOSTEL', 'HOMESTAY'];

/** Milliseconds of a real calendar date, or NaN ("2027-02-30" is not one). */
function timeOf(date: string): number {
  if (!/^\d{4}-\d{2}-\d{2}$/.test(date)) return NaN;
  const time = Date.parse(`${date}T00:00:00Z`);
  return !Number.isNaN(time) && new Date(time).toISOString().startsWith(date) ? time : NaN;
}

export function addDays(date: string, days: number): string {
  const time = timeOf(date);
  return Number.isNaN(time) ? '' : new Date(time + days * DAY_MS).toISOString().slice(0, 10);
}

export function nightsOf({ checkIn, checkOut }: Pick<Stay, 'checkIn' | 'checkOut'>): number {
  return Math.round((timeOf(checkOut) - timeOf(checkIn)) / DAY_MS);
}

/** Today in the browser's time zone. The property's own date decides later, when the quote is made (PP-08). */
export function localToday(now: Date = new Date()): string {
  const pad = (n: number) => String(n).padStart(2, '0');
  return `${now.getFullYear()}-${pad(now.getMonth() + 1)}-${pad(now.getDate())}`;
}

export function defaultStay(today: string): Stay {
  return { city: '', checkIn: addDays(today, 7), checkOut: addDays(today, 8), adults: 2, children: 0, rooms: 1, q: '' };
}

export interface StayErrors {
  city?: string;
  dates?: string;
}

export function checkStay(stay: Stay, today: string): StayErrors {
  const errors: StayErrors = {};
  if (!stay.city) errors.city = 'Choose a place.';
  const nights = nightsOf(stay);
  if (Number.isNaN(nights)) errors.dates = 'Choose both dates.';
  else if (stay.checkIn < today) errors.dates = 'Check-in can’t be in the past.';
  else if (nights < 1) errors.dates = 'Check-out must be after check-in.';
  else if (nights > MAX_NIGHTS) errors.dates = `A stay can be ${MAX_NIGHTS} nights at most.`;
  return errors;
}

/** Keeps the numbers inside the contract's rules: 1 adult or more, and 1 to (adults + children) rooms. */
export function withGuests(stay: Stay, change: Partial<Pick<Stay, 'adults' | 'children' | 'rooms'>>): Stay {
  const next = { ...stay, ...change };
  const adults = Math.min(Math.max(next.adults, 1), MAX_GUESTS);
  const children = Math.min(Math.max(next.children, 0), MAX_GUESTS - adults);
  return { ...next, adults, children, rooms: Math.min(Math.max(next.rooms, 1), adults + children) };
}

const count = (text: string | null, fallback: number) => (text !== null && /^\d{1,2}$/.test(text) ? Number(text) : fallback);

const dateOrEmpty = (text: string | null) => (text !== null && !Number.isNaN(timeOf(text)) ? text : '');

/** The stay in the URL, or null when nothing has been searched yet. A date that isn't one is empty; checkStay does the rest. */
export function readStay(params: URLSearchParams): Stay | null {
  const city = params.get('city');
  if (!city) return null;
  const q = (params.get('q') ?? '').trim().slice(0, MAX_KEYWORD);
  const stay = { city, q, checkIn: dateOrEmpty(params.get('checkIn')), checkOut: dateOrEmpty(params.get('checkOut')), adults: 2, children: 0, rooms: 1 };
  return withGuests(stay, {
    adults: count(params.get('adults'), 2),
    children: count(params.get('children'), 0),
    rooms: count(params.get('rooms'), 1),
  });
}

/** The filters in the URL. Values we don't know are dropped, so an edited link can't ask for something hidden. */
export function readFilters(params: URLSearchParams, amenityCodes: readonly string[]): Filters {
  return {
    categories: CATEGORIES.filter((c) => params.getAll('category').includes(c)),
    amenities: amenityCodes.filter((a) => params.getAll('amenity').includes(a)),
  };
}

export function toParams(stay: Stay | null, filters: Filters): URLSearchParams {
  const params = new URLSearchParams();
  if (stay) {
    for (const [name, value] of Object.entries(stay)) {
      if (name !== 'q' || value) params.set(name, String(value));
    }
  }
  filters.categories.forEach((c) => params.append('category', c));
  filters.amenities.forEach((a) => params.append('amenity', a));
  return params;
}
