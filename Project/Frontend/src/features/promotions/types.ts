// Shapes for discount packages and room policies (SRS 2.8). DiscountPackage and RoomPolicy mirror discount-service's
// PackageResponse and RoomPolicyResponse; see Project/Backend/services/discount-service/README.md.

/** DRAFT -> ACTIVE -> CANCELLED. Ending a package sets CANCELLED; the row stays for quotes already made. */
export type PackageStatus = 'DRAFT' | 'ACTIVE' | 'CANCELLED';

/** One discount package. GET /api/v1/discounts/packages */
export interface DiscountPackage {
  packageId: string;
  name: string;
  /**
   * Percent off for Premium members, more than 0, at most two decimals. A new or draft package gives at most
   * MAX_DISCOUNT_PERCENT; an ended package may keep an older, higher percentage.
   */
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

/** Highest discount a package may give (D23 in PP contract v0.6.1, agreed with CP). */
export const MAX_DISCOUNT_PERCENT = 90;
