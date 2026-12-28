// Shapes for 2.5 Search. They match PP-01 and PP-02 in the PP API contract (§3), so the provider sees what the Customer
// Portal gets.
import type { Money } from '../../utils/money';
import type { ProviderCategory } from '../profile';
import type { RoomType } from '../rooms';

/** Where, when and for whom: what the search form asks. */
export interface Stay {
  /** A city code from GET /api/v1/cities, or '' while none is chosen. */
  city: string;
  /** YYYY-MM-DD */
  checkIn: string;
  /** YYYY-MM-DD, the day the guests leave. */
  checkOut: string;
  adults: number;
  children: number;
  rooms: number;
  /** Part of a property name, or other words to look for; '' when not used. */
  q: string;
}

/** Any value inside one group can match; every group that has values must match (contract §3.1, D3). */
export interface Filters {
  categories: ProviderCategory[];
  /** Amenity codes, see AMENITIES in the rooms feature. */
  amenities: string[];
}

/** The contract also allows `roomTypes`; Figma's Guest view has no field for it. */
export interface SearchCriteria extends Stay, Filters {
  /** ISO 3166-1 alpha-2: it selects the search shard. */
  country: string;
}

export interface ProviderSummary {
  providerId: string;
  name: string;
  logoUrl: string | null;
  city: string;
  country: string;
  category: ProviderCategory;
  roomTypes: RoomType[];
  amenities: string[];
  availableQuantity: number;
  minPricePerNight: Money;
  /** Null until the first review. */
  overallRating: number | null;
  ratingCount: number;
}

export interface RoomListing {
  roomId: string;
  branchId: string;
  name: string;
  roomType: RoomType;
  /** Guests per room. */
  capacity: number;
  /** The smallest number of free rooms across the nights. */
  availableQuantity: number;
  pricePerNight: Money;
  images: string[];
  amenities: string[];
}

/** One room for its own page: PP-03, plus the property's name and rating, which PP-03 does not have. */
export interface GuestRoom extends RoomListing {
  description: string;
  branchAddress: string | null;
  /** Null until the property's profile is published. */
  providerName: string | null;
  /** Null until the first review. */
  overallRating: number | null;
  ratingCount: number;
}

export interface ProviderPage {
  items: ProviderSummary[];
  /** Null on the last page. The contract sends no total. */
  nextCursor: string | null;
}
