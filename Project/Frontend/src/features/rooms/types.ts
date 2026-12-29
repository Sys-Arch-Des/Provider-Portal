// Shapes for branches and rooms (SRS 2.4). BranchView and RoomView mirror the room-service
// records of the same name; see Project/Backend/services/room-service/README.md.
import type { Money } from '../../utils/money';

export type RoomType = 'BUNK_BED' | 'SINGLE_TWIN_BED' | 'DOUBLE_BED';

/** One property. GET /api/v1/branches */
export interface BranchView {
  branchId: string;
  name: string;
  /** The street line. */
  addressLine: string;
  district: string | null;
  cityCode: string;
  cityName: string;
  countryCode: string;
  postcode: string | null;
  phone: string | null;
  version: number;
  createdAt: string;
  updatedAt: string;
}

/** Body of POST /api/v1/branches ("2.4 Add a property"). The country comes from the city. */
export interface BranchRequest {
  name: string;
  addressLine: string;
  district?: string;
  cityCode: string;
}

/** Body of POST /api/v1/branches/{branchId}/rooms. The currency comes from the property's city. */
export interface RoomRequest {
  name: string;
  description?: string;
  roomType: RoomType;
  maxGuests: number;
  quantity: number;
  /** In the smallest unit of the city's currency: dong for VND, cents for USD. */
  pricePerNightMinor: number;
  /** YYYY-MM-DD; left out means no limit. */
  availableFrom?: string;
  availableUntil?: string;
  bookable: boolean;
  amenities: string[];
}

/**
 * Body of PUT /api/v1/rooms/{roomId}: every field is replaced, so a description or date left out is cleared.
 * The currency stays the one of the property's city.
 */
export type RoomUpdateRequest = RoomRequest;

/** A city a property can be in. GET /api/v1/cities */
export interface CityView {
  cityCode: string;
  name: string;
  countryCode: string;
  /** Rooms in this city are priced in this currency. */
  currency: string;
}

export interface RoomImageView {
  imageId: string;
  /** WebP, at most 1600 px wide. */
  url: string;
  /** WebP, 400 px wide. */
  thumbUrl: string;
  /** 0 is the cover. */
  sortOrder: number;
  altText: string | null;
}

/** One room listing. GET /api/v1/branches/{branchId}/rooms */
export interface RoomView {
  roomId: string;
  branchId: string;
  name: string;
  description: string;
  roomType: RoomType;
  maxGuests: number;
  /** Total units of this room, not the free ones. */
  quantity: number;
  pricePerNight: Money;
  /** YYYY-MM-DD; null means no limit. */
  availableFrom: string | null;
  availableUntil: string | null;
  bookable: boolean;
  /** Amenity codes, see AMENITIES. */
  amenities: string[];
  images: RoomImageView[];
  version: number;
  createdAt: string;
  updatedAt: string;
}

/** One room's units that are taken on one night. */
export interface TakenUnits {
  booked: number;
  /** Booking requests the provider hasn't answered yet. */
  newRequests: number;
}

/** GET /api/v1/bookings/nights?branchId=… (Booking Service): the next 14 nights of a branch's rooms. */
export interface BranchNights {
  /** Tonight at the property, YYYY-MM-DD; null when Booking Service knows no rooms of the branch. */
  from: string | null;
  /** nights[0] is `from`. A room added a moment ago can be missing. */
  rooms: { roomId: string; nights: TakenUnits[] }[];
}

/** BOOKED when any unit of the room is booked, else NEW_REQUEST when there is one, else FREE. */
export type NightStatus = 'BOOKED' | 'NEW_REQUEST' | 'FREE';

/** The next nights of every room in one branch. */
export interface Occupancy {
  /** First night, YYYY-MM-DD. */
  from: string;
  nightsByRoom: Record<string, NightStatus[]>;
  tonightByRoom: Record<string, Tonight>;
}

/** How many units of one room are taken tonight. */
export type Tonight = TakenUnits;

/** One archived room, read-only. GET /api/v1/rooms/archived/{roomId} */
export interface ArchivedRoomDetail {
  /** The room as it was when it was archived. */
  room: RoomView;
  archivedAt: string;
  reason: string;
}

/** A deleted room, from the room_archive table (ERD 2.4). GET /api/v1/branches/{branchId}/rooms/archived */
export interface ArchivedRoomView {
  roomId: string;
  branchId: string;
  name: string;
  roomType: RoomType;
  pricePerNight: Money;
  archivedAt: string;
}

// room-service sends codes only and has no /reference endpoints yet, so the labels live here.
export const ROOM_TYPE_LABELS: Record<RoomType, string> = {
  BUNK_BED: 'Bunk bed',
  SINGLE_TWIN_BED: 'Two single beds',
  DOUBLE_BED: 'Double bed',
};

/** The fixed amenity list of room-service, in display order. */
export const AMENITIES: readonly { code: string; label: string }[] = [
  { code: 'FREE_WIFI', label: 'Free Wi-Fi' },
  { code: 'PRIVATE_BATHROOM', label: 'Private bathroom' },
  { code: 'AIR_CONDITIONING', label: 'Air conditioning' },
  { code: 'KITCHEN', label: 'Kitchen' },
  { code: 'PETS_ALLOWED', label: 'Pets allowed' },
  { code: 'WASHING_MACHINE', label: 'Washing machine' },
  { code: 'DISABLED_FACILITIES', label: 'Disabled facilities' },
];
