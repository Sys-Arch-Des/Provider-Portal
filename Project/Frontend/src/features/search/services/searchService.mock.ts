// In-memory SearchService with the properties of the Figma frame "2.5 Guest view" and enough others in Da Nang to page
// through. It applies the contract's matching rules (§3.1), so filters and guest numbers change the result as they will
// with the real service. Free rooms do not depend on the dates.
import { HttpError } from '../../../services/http/httpClient';
import type { ProviderCategory } from '../../profile';
import type { RoomType } from '../../rooms';
import type { ProviderSummary, RoomListing, SearchCriteria } from '../types';
import type { SearchService } from './searchService';

const PAGE_SIZE = 10;

const sleep = (ms: number) => new Promise<void>((r) => setTimeout(r, ms));

interface Property {
  id: string;
  name: string;
  city: string;
  category: ProviderCategory;
  amenities: string[];
  rating: number | null;
  reviews: number;
  rooms: RoomListing[];
}

type RoomSeed = [name: string, type: RoomType, capacity: number, free: number, vnd: number];

function property(
  id: string, name: string, city: string, category: ProviderCategory, amenities: string[], rating: number | null, reviews: number,
  rooms: RoomSeed[],
): Property {
  return {
    id, name, city, category, amenities, rating, reviews,
    rooms: rooms.map(([roomName, roomType, capacity, availableQuantity, amount], i) => ({
      roomId: `${id}-${i + 1}`, branchId: `${id}-branch`, name: roomName, roomType, capacity, availableQuantity,
      pricePerNight: { amount, currency: 'VND' }, images: DETAILS[`${id}-${i + 1}`]?.images ?? [], amenities,
    })),
  };
}

// The photos and words of the Figma frame "2.5 Room as guests see it". Other rooms have none, as a new room has.
const photo = (label: string, color: string) =>
  `data:image/svg+xml,${encodeURIComponent(
    `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 790 408"><rect x="-790" y="-408" width="2370" height="1224" fill="${color}"/><text x="395" y="208" font-family="sans-serif" font-size="16" text-anchor="middle" fill="#3a3935">${label}</text></svg>`,
  )}`;
const DETAILS: Record<string, { description: string; images: string[] }> = {
  'lotus-riverside-1': {
    description: 'River-facing room on floors 3–5, with a walk-in shower and a desk.',
    images: [photo('Deluxe Double bed', '#5e9fd8'), photo('Bedside lamp', '#c6a969'), photo('Wardrobe', '#8a9150')],
  },
};
const ADDRESSES: Record<string, string> = {
  'lotus-riverside': 'Hai Chau, Da Nang', 'da-nang': 'Da Nang', hcmc: 'Ho Chi Minh City', hanoi: 'Hanoi',
};

const STREETS = [
  'An Thuong', 'Bach Dang', 'Hai Chau', 'Ngu Hanh Son', 'Non Nuoc', 'Pham Van Dong', 'Son Tra', 'Tran Phu', 'Vo Nguyen Giap', 'Xuan Thieu',
  'Hoa Khanh', 'Lien Chieu', 'Man Thai', 'Nguyen Tat Thanh', 'Phuoc My', 'Thanh Khe', 'Tho Quang', 'Hoa Xuan', 'Cam Le', 'My An',
];
const KINDS: [ProviderCategory, string][] = [['HOTEL', 'Hotel'], ['HOMESTAY', 'Homestay'], ['RESORT', 'Resort'], ['MOTEL_HOSTEL', 'Hostel']];

const PROPERTIES: readonly Property[] = [
  property('lotus-riverside', 'Lotus Riverside Hotel', 'da-nang', 'HOTEL', ['FREE_WIFI', 'PRIVATE_BATHROOM', 'AIR_CONDITIONING'], 4.6, 212, [
    ['Deluxe Double', 'DOUBLE_BED', 2, 4, 1_200_000],
    ['River View Double', 'DOUBLE_BED', 2, 3, 1_650_000],
    ['Garden Twin', 'SINGLE_TWIN_BED', 2, 2, 1_250_000],
  ]),
  property('han-river', 'Han River Homestay', 'da-nang', 'HOMESTAY', ['FREE_WIFI', 'KITCHEN'], 4.8, 96, [['River Room', 'DOUBLE_BED', 2, 3, 690_000]]),
  property('my-khe-riverside', 'My Khe Riverside Stay', 'da-nang', 'HOMESTAY', ['FREE_WIFI', 'PETS_ALLOWED'], 4.5, 58, [['Beach Twin', 'SINGLE_TWIN_BED', 2, 2, 540_000]]),
  ...STREETS.map((street, i) => {
    const [category, word] = KINDS[i % KINDS.length];
    const amenities = ['FREE_WIFI', ...(i % 2 ? ['PRIVATE_BATHROOM'] : []), ...(i % 3 ? ['AIR_CONDITIONING'] : ['DISABLED_FACILITIES'])];
    return property(`da-nang-${i + 1}`, `${street} ${word}`, 'da-nang', category, amenities, i === 7 ? null : 4.4 - i * 0.1, i === 7 ? 0 : 80 - i * 3, [
      ['Standard Double', 'DOUBLE_BED', 2, 2 + (i % 4), 450_000 + i * 35_000],
      ['Bunk Room', 'BUNK_BED', 4, 1 + (i % 3), 300_000 + i * 20_000],
    ]);
  }),
  property('saigon-central', 'Saigon Central Hotel', 'hcmc', 'HOTEL', ['FREE_WIFI', 'AIR_CONDITIONING'], 4.3, 140, [['City Double', 'DOUBLE_BED', 2, 5, 1_400_000]]),
  property('old-quarter', 'Old Quarter Hostel', 'hanoi', 'MOTEL_HOSTEL', ['FREE_WIFI'], 4.1, 77, [['Six-bed Bunk Room', 'BUNK_BED', 6, 3, 220_000]]),
];

const matchesAny = (wanted: readonly string[], has: readonly string[]) => wanted.length === 0 || wanted.some((w) => has.includes(w));

/** Lower case, without accents, as the contract compares: "Đà Nẵng" becomes "da nang". */
const plain = (text: string) => text.normalize('NFD').replace(/\p{M}/gu, '').toLowerCase().replaceAll('đ', 'd');

const nameHas = (p: Property, q: string) => q !== '' && plain(p.name).includes(plain(q));

/** The keyword is part of the name, or all its words are somewhere in the name, room, type and services. */
function matchesKeyword(p: Property, r: RoomListing, q: string): boolean {
  if (q === '' || nameHas(p, q)) return true;
  const text = plain([p.name, r.name, r.roomType, p.category, ...r.amenities].join(' ')).replaceAll('_', ' ').split(/[\s-]+/);
  return plain(q).split(/[\s-]+/).every((word) => text.includes(word));
}

/** The rooms that are free for every room asked for and hold the whole party. */
function roomsFor(p: Property, c: SearchCriteria): RoomListing[] {
  if (p.city !== c.city || !matchesAny(c.categories, [p.category])) return [];
  return p.rooms.filter(
    (r) => r.availableQuantity >= c.rooms && c.rooms * r.capacity >= c.adults + c.children && matchesAny(c.amenities, r.amenities) && matchesKeyword(p, r, c.q),
  );
}

function summary(p: Property, rooms: RoomListing[], country: string): ProviderSummary {
  return {
    providerId: p.id, name: p.name, logoUrl: null, city: p.city, country, category: p.category,
    roomTypes: [...new Set(rooms.map((r) => r.roomType))],
    amenities: p.amenities,
    availableQuantity: rooms.reduce((sum, r) => sum + r.availableQuantity, 0),
    minPricePerNight: { amount: Math.min(...rooms.map((r) => r.pricePerNight.amount)), currency: 'VND' },
    overallRating: p.rating === null ? null : Number(p.rating.toFixed(1)),
    ratingCount: p.reviews,
  };
}

/** `latencyMs` is the pause before each answer; tests pass 0. */
export function createMockSearchService(latencyMs = 300): SearchService {
  return {
    async searchProviders(criteria, cursor) {
      await sleep(latencyMs);
      const found = PROPERTIES.map((p) => ({ p, rooms: roomsFor(p, criteria) }))
        .filter(({ rooms }) => rooms.length > 0)
        .sort(
          (a, b) =>
            Number(nameHas(b.p, criteria.q)) - Number(nameHas(a.p, criteria.q)) || (b.p.rating ?? -1) - (a.p.rating ?? -1) || a.p.id.localeCompare(b.p.id),
        )
        .map(({ p, rooms }) => summary(p, rooms, criteria.country));
      const from = cursor ? Number(cursor) : 0;
      const to = from + PAGE_SIZE;
      return { items: found.slice(from, to), nextCursor: to < found.length ? String(to) : null };
    },
    async listRooms(providerId, criteria) {
      await sleep(latencyMs);
      const found = PROPERTIES.find((p) => p.id === providerId);
      if (!found) throw new Error(`PROVIDER_NOT_FOUND: ${providerId}`);
      return structuredClone(roomsFor(found, criteria));
    },
    async getRoom(roomId) {
      await sleep(latencyMs);
      for (const p of PROPERTIES) {
        const room = p.rooms.find((r) => r.roomId === roomId);
        if (!room) continue;
        return structuredClone({
          ...room,
          description: DETAILS[roomId]?.description ?? '',
          branchAddress: ADDRESSES[p.id] ?? ADDRESSES[p.city],
          providerName: p.name,
          overallRating: p.rating === null ? null : Number(p.rating.toFixed(1)),
          ratingCount: p.reviews,
        });
      }
      throw new HttpError(404, { code: 'ROOM_NOT_FOUND', message: roomId, retryable: false });
    },
  };
}
