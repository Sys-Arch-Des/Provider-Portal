// In-memory RoomService with the data of the Figma frame "2.4 Rooms".
// Hoi An is in the design only: room-service doesn't list it as a city.
import type { ArchivedRoomDetail, ArchivedRoomView, BranchView, CityView, NightStatus, Occupancy, RoomImageView, RoomType, RoomView, Tonight } from '../types';
import { HttpError } from '../../../services/http/httpClient';
import type { RoomService } from './roomService';

const sleep = (ms: number) => new Promise<void>((r) => setTimeout(r, ms));
const CREATED = '2026-12-01T00:00:00Z';

function branch(branchId: string, name: string, cityCode: string, cityName: string): BranchView {
  return {
    branchId, name, cityCode, cityName,
    addressLine: '1 Example Street', district: null, countryCode: 'VN', postcode: '550000', phone: '+84905123456',
    version: 1, createdAt: CREATED, updatedAt: CREATED,
  };
}

function room(
  roomId: string, branchId: string, name: string, roomType: RoomType, quantity: number, amount: number,
  amenities: string[], images: RoomImageView[] = [],
): RoomView {
  return {
    roomId, branchId, name, roomType, quantity, amenities, images,
    description: '', maxGuests: 2, pricePerNight: { amount, currency: 'VND' },
    availableFrom: null, availableUntil: null, bookable: true,
    version: 1, createdAt: CREATED, updatedAt: CREATED,
  };
}

/** A flat coloured picture standing in for an uploaded photo. */
function picture(label: string, color: string, sortOrder: number): RoomImageView {
  const svg = `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 96 96"><rect x="-96" width="288" height="96" fill="${color}"/><text x="48" y="52" font-family="sans-serif" font-size="13" text-anchor="middle" fill="#3a3935">${label}</text></svg>`;
  const url = `data:image/svg+xml,${encodeURIComponent(svg)}`;
  return { imageId: `${label.toLowerCase()}-${sortOrder}`, url, thumbUrl: url, sortOrder, altText: label };
}

// The seed of room-service (db/shard/V2__reference_data.sql and V4__viet_tri_city.sql), in the order GET /api/v1/cities gives.
const CITIES: CityView[] = [
  { cityCode: 'chicago', name: 'Chicago', countryCode: 'US', currency: 'USD' },
  { cityCode: 'los-angeles', name: 'Los Angeles', countryCode: 'US', currency: 'USD' },
  { cityCode: 'new-york', name: 'New York', countryCode: 'US', currency: 'USD' },
  { cityCode: 'da-nang', name: 'Da Nang', countryCode: 'VN', currency: 'VND' },
  { cityCode: 'hanoi', name: 'Hanoi', countryCode: 'VN', currency: 'VND' },
  { cityCode: 'hcmc', name: 'Ho Chi Minh City', countryCode: 'VN', currency: 'VND' },
  { cityCode: 'viet-tri', name: 'Viet Tri, Phu Tho', countryCode: 'VN', currency: 'VND' },
];

const BRANCHES = [
  branch('riverside', 'Riverside', 'da-nang', 'Da Nang'),
  branch('old-town', 'Old Town', 'hoi-an', 'Hoi An'),
  branch('district-1', 'District 1', 'hcmc', 'Ho Chi Minh City'),
];

const BASICS = ['FREE_WIFI', 'PRIVATE_BATHROOM', 'AIR_CONDITIONING'];

const ROOMS = [
  room('deluxe-double', 'riverside', 'Deluxe Double', 'DOUBLE_BED', 10, 1_200_000, BASICS, [
    picture('Bed', '#5f9fd8', 0),
    picture('Lamp', '#c7a96a', 1),
  ]),
  room('river-view-double', 'riverside', 'River View Double', 'DOUBLE_BED', 6, 1_650_000, [...BASICS, 'KITCHEN']),
  room('garden-twin', 'riverside', 'Garden Twin', 'SINGLE_TWIN_BED', 8, 1_250_000, [...BASICS, 'PETS_ALLOWED']),
  room('lantern-double', 'old-town', 'Lantern Double', 'DOUBLE_BED', 7, 980_000, BASICS),
  room('courtyard-twin', 'old-town', 'Courtyard Twin', 'SINGLE_TWIN_BED', 5, 900_000, ['FREE_WIFI']),
  room('city-double', 'district-1', 'City Double', 'DOUBLE_BED', 12, 1_400_000, BASICS),
  room('bunk-room', 'district-1', 'Bunk Room', 'BUNK_BED', 6, 450_000, ['FREE_WIFI', 'WASHING_MACHINE']),
];

// One letter per night: Booked, new Request, Free.
const NIGHT_COUNT = 14;
const NIGHTS: Record<string, string> = {
  'deluxe-double': 'BBBRRRFFBBBBBF',
  'river-view-double': 'FFBBBBFFFFRRBB',
  'garden-twin': 'BBFFFFBBBFFFBB',
  'lantern-double': 'FFFBBBBFFRRFFF',
  'courtyard-twin': 'BBBBFFFFFFFBBB',
  'city-double': 'BBBBBBBFFRRRBB',
  'bunk-room': 'FFFFFBBFFFFFBB',
};
const NIGHT: Record<string, NightStatus> = { B: 'BOOKED', R: 'NEW_REQUEST', F: 'FREE' };

// From the phone frame. It disagrees with the desktop one on Garden Twin: "all free" here, booked there.
const TONIGHT: Record<string, Tonight> = {
  'deluxe-double': { booked: 4, newRequests: 0 },
  'river-view-double': { booked: 0, newRequests: 1 },
  'garden-twin': { booked: 0, newRequests: 0 },
  'lantern-double': { booked: 0, newRequests: 0 },
  'courtyard-twin': { booked: 5, newRequests: 0 },
  'city-double': { booked: 9, newRequests: 2 },
  'bunk-room': { booked: 0, newRequests: 0 },
};

// The archived rooms as they were when archived: what "View details" shows.
const ARCHIVED_DETAILS: ArchivedRoomDetail[] = [
  {
    room: {
      ...room('attic-twin', 'riverside', 'Attic Twin', 'SINGLE_TWIN_BED', 3, 850_000, ['FREE_WIFI', 'PRIVATE_BATHROOM'], [
        picture('Attic', '#9fb7c9', 0),
      ]),
      description: 'Two single beds under the roof, with a skylight.',
      availableFrom: '2026-01-01',
      availableUntil: '2026-10-31',
    },
    archivedAt: '2026-11-02T03:00:00Z',
    reason: 'Closed for renovation',
  },
  {
    room: {
      ...room('family-bunk', 'district-1', 'Family Bunk', 'BUNK_BED', 2, 600_000, ['FREE_WIFI', 'WASHING_MACHINE']),
      maxGuests: 4,
      bookable: false,
    },
    archivedAt: '2026-10-18T03:00:00Z',
    reason: 'Room turned into a staff room',
  },
];

/** Today in the browser's time zone, YYYY-MM-DD. */
function localToday(): string {
  const d = new Date();
  return [d.getFullYear(), d.getMonth() + 1, d.getDate()].map((n) => String(n).padStart(2, '0')).join('-');
}

const MAX_PHOTOS = 10;

const roomNotFound = () =>
  new HttpError(404, { code: 'ROOM_NOT_FOUND', message: 'The room does not exist.', retryable: false });

function touch(room: RoomView) {
  room.version += 1;
  room.updatedAt = new Date().toISOString();
}

export function createMockRoomService(latencyMs = 400): RoomService {
  // Each mock keeps its own list, so a property added in one test or session does not leak into another.
  const branches: BranchView[] = structuredClone(BRANCHES);
  const rooms: RoomView[] = structuredClone(ROOMS);
  const archived: ArchivedRoomDetail[] = structuredClone(ARCHIVED_DETAILS);
  let imageCount = 0;
  return {
    async listBranches() {
      await sleep(latencyMs);
      return structuredClone(branches);
    },
    async createBranch(request) {
      await sleep(latencyMs);
      const city = CITIES.find((c) => c.cityCode === request.cityCode);
      if (!city) throw new Error(`City ${request.cityCode} is not one of the agreed cities`);
      const now = new Date().toISOString();
      const created: BranchView = {
        branchId: `branch-${branches.length + 1}`,
        name: request.name.trim(),
        addressLine: request.addressLine.trim(),
        district: request.district?.trim() || null,
        cityCode: city.cityCode,
        cityName: city.name,
        countryCode: city.countryCode,
        postcode: null,
        phone: null,
        version: 1,
        createdAt: now,
        updatedAt: now,
      };
      branches.unshift(created);
      return structuredClone(created);
    },
    async listCities() {
      await sleep(latencyMs);
      return structuredClone(CITIES);
    },
    async listRooms(branchId) {
      await sleep(latencyMs);
      return structuredClone(rooms.filter((r) => r.branchId === branchId));
    },
    async createRoom(branchId, request) {
      await sleep(latencyMs);
      const owner = branches.find((b) => b.branchId === branchId);
      if (!owner) throw new Error(`No property ${branchId}`);
      const currency = CITIES.find((c) => c.cityCode === owner.cityCode)?.currency ?? 'VND';
      const now = new Date().toISOString();
      const created: RoomView = {
        roomId: `room-${rooms.length + 1}`,
        branchId,
        name: request.name.trim(),
        description: request.description?.trim() ?? '',
        roomType: request.roomType,
        maxGuests: request.maxGuests,
        quantity: request.quantity,
        pricePerNight: { amount: request.pricePerNightMinor, currency },
        availableFrom: request.availableFrom ?? null,
        availableUntil: request.availableUntil ?? null,
        bookable: request.bookable,
        amenities: [...request.amenities],
        images: [],
        version: 1,
        createdAt: now,
        updatedAt: now,
      };
      rooms.unshift(created);
      return structuredClone(created);
    },
    async getRoom(roomId) {
      await sleep(latencyMs);
      const found = rooms.find((r) => r.roomId === roomId);
      if (!found) throw roomNotFound();
      return structuredClone(found);
    },
    async updateRoom(roomId, version, request) {
      await sleep(latencyMs);
      const found = rooms.find((r) => r.roomId === roomId);
      if (!found) throw roomNotFound();
      if (found.version !== version) {
        throw new HttpError(409, {
          code: 'VERSION_CONFLICT', message: 'The room was changed somewhere else.', retryable: false,
        });
      }
      Object.assign(found, {
        name: request.name.trim(),
        description: request.description?.trim() ?? '',
        roomType: request.roomType,
        maxGuests: request.maxGuests,
        quantity: request.quantity,
        pricePerNight: { ...found.pricePerNight, amount: request.pricePerNightMinor },
        availableFrom: request.availableFrom ?? null,
        availableUntil: request.availableUntil ?? null,
        bookable: request.bookable,
        amenities: [...request.amenities].sort(),
      } satisfies Partial<RoomView>);
      touch(found);
      return structuredClone(found);
    },
    async uploadRoomImage(roomId, file) {
      await sleep(latencyMs);
      const found = rooms.find((r) => r.roomId === roomId);
      if (!found) throw roomNotFound();
      if (found.images.length >= MAX_PHOTOS) throw new Error('A room can have at most 10 images');
      // The browser shows the file itself; tests (no object URLs) get a picture with the file's name.
      const url = typeof URL.createObjectURL === 'function' ? URL.createObjectURL(file) : picture(file.name, '#cfd8c4', 0).url;
      found.images.push({
        imageId: `image-${++imageCount}`, url, thumbUrl: url, sortOrder: found.images.length, altText: null,
      });
      touch(found);
      return structuredClone(found);
    },
    async removeRoomImage(roomId, imageId) {
      await sleep(latencyMs);
      const found = rooms.find((r) => r.roomId === roomId);
      if (!found?.images.some((i) => i.imageId === imageId)) throw new Error(`No image ${imageId}`);
      found.images = found.images.filter((i) => i.imageId !== imageId).map((i, sortOrder) => ({ ...i, sortOrder }));
      touch(found);
      return structuredClone(found);
    },
    async archiveRoom(roomId) {
      await sleep(latencyMs);
      const index = rooms.findIndex((r) => r.roomId === roomId);
      if (index < 0) throw roomNotFound();
      const bookings = [...(NIGHTS[roomId] ?? '')].filter((n) => n !== 'F').length;
      if (bookings > 0) {
        throw new HttpError(409, {
          code: 'ROOM_HAS_BOOKINGS', message: 'The room has bookings that have not ended.', retryable: false,
        });
      }
      const [room] = rooms.splice(index, 1);
      const detail = { room, archivedAt: new Date().toISOString(), reason: 'Archived by the provider' };
      archived.unshift(detail);
      return structuredClone(detail);
    },
    async getOccupancy(branchId): Promise<Occupancy> {
      await sleep(latencyMs);
      const branchRooms = rooms.filter((r) => r.branchId === branchId);
      return {
        from: localToday(),
        // A room added in this session has no bookings yet.
        nightsByRoom: Object.fromEntries(branchRooms.map((r) => [
          r.roomId, [...(NIGHTS[r.roomId] ?? 'F'.repeat(NIGHT_COUNT))].map((n) => NIGHT[n]),
        ])),
        tonightByRoom: Object.fromEntries(branchRooms.map((r) => [r.roomId, TONIGHT[r.roomId] ?? { booked: 0, newRequests: 0 }])),
      };
    },
    async listArchivedRooms(branchId) {
      await sleep(latencyMs);
      return archived.filter((d) => d.room.branchId === branchId).map(({ room: r, archivedAt }): ArchivedRoomView => ({
        roomId: r.roomId, branchId, name: r.name, roomType: r.roomType, pricePerNight: { ...r.pricePerNight }, archivedAt,
      }));
    },
    async getArchivedRoom(roomId) {
      await sleep(latencyMs);
      const found = archived.find((d) => d.room.roomId === roomId);
      if (!found) throw roomNotFound();
      return structuredClone(found);
    },
  };
}
