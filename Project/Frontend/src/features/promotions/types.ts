// Shapes for discount packages and room policies (SRS 2.8). DiscountPackage and RoomPolicy mirror discount-service's
// PackageResponse and RoomPolicyResponse; see Project/Backend/services/discount-service/README.md.

/** DRAFT -> ACTIVE -> CANCELLED. Ending a package sets CANCELLED; the row stays for quotes already made. */
export type PackageStatus = 'DRAFT' | 'ACTIVE' | 'CANCELLED';

/** One discount package. GET /api/v1/discounts/packages */
export interface DiscountPackage {
  packageId: string;
  name: string;
  /** Percent off for Premium members: more than 0, up to 100, at most two decimals. */
  discountPercent: number;
  status: PackageStatus;
  createdAt: string;
  /** For an ACTIVE package this is when it started: only drafts can be edited. */
  updatedAt: string;
  /** When the package was ended; null until then. */
  cancelledAt: string | null;
}

/** The package a room uses. GET /api/v1/discounts/rooms; a room without a package has no entry. */
export interface RoomPolicy {
  roomId: string;
  packageId: string;
  assignedAt: string;
}

/** A room the provider can give a package to, read from room-service. */
export interface PromotionRoom {
  roomId: string;
  name: string;
  propertyName: string;
}

/** What the provider types: the body of POST /packages and PUT /packages/{id}. */
export interface PackageInput {
  name: string;
  discountPercent: number;
}

/** Limits of discount-service (PackageRequest): name 1-100 characters, percent in (0, 100] with two decimals. */
export const NAME_MAX_LENGTH = 100;
