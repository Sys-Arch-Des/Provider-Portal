// Service layer (FE-L04): all backend communication for 2.8 Discounts. Hooks depend on the DiscountService interface
// only, so the mock and the HTTP version are interchangeable.
import { HttpError, type HttpClient } from '../../../services/http/httpClient';
import type { DiscountPackage, PackageInput, PromotionRoom, RoomPolicy } from '../types';

export interface DiscountService {
  /** Every package of the provider, in any status. */
  listPackages(signal?: AbortSignal): Promise<DiscountPackage[]>;
  /** Which package each room uses. Rooms without a package are left out. */
  listRoomPolicies(signal?: AbortSignal): Promise<RoomPolicy[]>;
  /** The provider's rooms, across all properties, for the "Rooms that use it" switches. */
  listRooms(signal?: AbortSignal): Promise<PromotionRoom[]>;
  /** Saves a draft, or starts the package straight away. */
  createPackage(input: PackageInput, draft: boolean): Promise<DiscountPackage>;
  /** Only a DRAFT can be edited (409 PACKAGE_NOT_DRAFT). */
  updateDraft(packageId: string, input: PackageInput): Promise<DiscountPackage>;
  /** DRAFT to ACTIVE. */
  startPackage(packageId: string): Promise<DiscountPackage>;
  /** ACTIVE to CANCELLED. The rooms that used it lose it; quotes already made keep their price. */
  endPackage(packageId: string): Promise<DiscountPackage>;
  /** Gives a room an ACTIVE package, replacing the one it had (409 PACKAGE_NOT_ACTIVE otherwise, 409 ROOM_ARCHIVED for an archived room). */
  assignPackage(roomId: string, packageId: string): Promise<RoomPolicy>;
  /** Takes the package off a room. */
  unassignPackage(roomId: string): Promise<void>;
}

/** A failed call, with discount-service's error code (for example PACKAGE_NOT_DRAFT) when it sent one. */
export class DiscountError extends Error {
  readonly code: string;
  readonly status: number | null;

  constructor(code: string, message: string, status: number | null = null) {
    super(message);
    this.name = 'DiscountError';
    this.code = code;
    this.status = status;
  }
}

// discount-service wraps its error as { "error": { code, message, retryable } } (the contract's Error shape), while
// HttpClient reads code and message at the top level. Accept both.
function toDiscountError(e: unknown): unknown {
  if (!(e instanceof HttpError)) return e;
  const body = e.body as unknown as { code?: string; message?: string; error?: { code?: string; message?: string } } | null;
  const code = body?.error?.code ?? body?.code ?? `HTTP_${e.status}`;
  const message = body?.error?.message ?? body?.message ?? e.message;
  return new DiscountError(code, message, e.status);
}

async function call<T>(request: Promise<T>): Promise<T> {
  try {
    return await request;
  } catch (e) {
    throw toDiscountError(e);
  }
}

const DISCOUNTS = '/api/v1/discounts';
const id = (value: string) => encodeURIComponent(value);

interface BranchSummary {
  branchId: string;
  name: string;
}
interface RoomSummary {
  roomId: string;
  name: string;
}

export function createHttpDiscountService(http: HttpClient): DiscountService {
  return {
    listPackages: (signal) => call(http.get<DiscountPackage[]>(`${DISCOUNTS}/packages`, { signal })),
    listRoomPolicies: (signal) => call(http.get<RoomPolicy[]>(`${DISCOUNTS}/rooms`, { signal })),
    // room-service has no "all my rooms" call, so read every property's rooms (same calls as the Rooms page).
    async listRooms(signal) {
      const branches = await http.get<BranchSummary[]>('/api/v1/branches', { signal });
      const perBranch = await Promise.all(
        branches.map(async (branch) => {
          const rooms = await http.get<RoomSummary[]>(`/api/v1/branches/${id(branch.branchId)}/rooms`, { signal });
          return rooms.map((room) => ({ roomId: room.roomId, name: room.name, propertyName: branch.name }));
        }),
      );
      return perBranch.flat();
    },
    createPackage: (input, draft) =>
      call(http.post<DiscountPackage>(`${DISCOUNTS}/packages`, { body: { ...input, draft } })),
    updateDraft: (packageId, input) =>
      call(http.put<DiscountPackage>(`${DISCOUNTS}/packages/${id(packageId)}`, { body: input })),
    startPackage: (packageId) => call(http.post<DiscountPackage>(`${DISCOUNTS}/packages/${id(packageId)}/start`)),
    endPackage: (packageId) => call(http.post<DiscountPackage>(`${DISCOUNTS}/packages/${id(packageId)}/end`)),
    assignPackage: (roomId, packageId) =>
      call(http.put<RoomPolicy>(`${DISCOUNTS}/rooms/${id(roomId)}/package`, { body: { packageId } })),
    unassignPackage: (roomId) => call(http.delete<void>(`${DISCOUNTS}/rooms/${id(roomId)}/package`)),
  };
}
