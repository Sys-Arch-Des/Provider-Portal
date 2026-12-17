// In-memory PromotionService with the data of the Figma frame "2.8 Promotions". It keeps discount-service's rules
// (only a draft can be edited or started, only an active package can be ended or given to a room, one package per
// room, ending a package takes it off its rooms), so the page meets the same errors as against the backend.
import type { DiscountPackage, PackageInput, PromotionRoom, RoomPolicy } from '../types';
import { PromotionError, type PromotionService } from './promotionService';

const sleep = (ms: number) => new Promise<void>((r) => setTimeout(r, ms));

const ROOMS: PromotionRoom[] = [
  { roomId: 'deluxe-double', name: 'Deluxe Double', propertyName: 'Riverside' },
  { roomId: 'river-view-double', name: 'River View Double', propertyName: 'Riverside' },
  { roomId: 'garden-twin', name: 'Garden Twin', propertyName: 'Riverside' },
];

function seedPackages(): DiscountPackage[] {
  return [
    {
      packageId: 'every-night', name: '10% off every night', discountPercent: 10, status: 'ACTIVE',
      createdAt: '2026-11-28T03:00:00Z', updatedAt: '2026-12-01T01:00:00Z', cancelledAt: null,
    },
    {
      packageId: 'long-stays', name: '15% off long stays', discountPercent: 15, status: 'DRAFT',
      createdAt: '2026-12-10T03:00:00Z', updatedAt: '2026-12-10T03:00:00Z', cancelledAt: null,
    },
    {
      packageId: 'early-season', name: '8% off early season', discountPercent: 8, status: 'CANCELLED',
      createdAt: '2026-10-01T03:00:00Z', updatedAt: '2026-11-30T10:00:00Z', cancelledAt: '2026-11-30T10:00:00Z',
    },
  ];
}

function seedPolicies(): RoomPolicy[] {
  return [
    { roomId: 'deluxe-double', packageId: 'every-night', assignedAt: '2026-12-01T01:00:00Z' },
    { roomId: 'river-view-double', packageId: 'every-night', assignedAt: '2026-12-01T01:00:00Z' },
  ];
}

export interface MockPromotionServiceOptions {
  latencyMs?: number;
  /** Start with no packages, as in "2.8 No promotions yet". */
  empty?: boolean;
}

export function createMockPromotionService({ latencyMs = 300, empty = false }: MockPromotionServiceOptions = {}): PromotionService {
  let packages = empty ? [] : seedPackages();
  let policies = empty ? [] : seedPolicies();
  let next = 1;
  const now = () => new Date().toISOString();

  function find(packageId: string): DiscountPackage {
    const pkg = packages.find((p) => p.packageId === packageId);
    if (!pkg) throw new PromotionError('NOT_FOUND', 'Package not found', 404);
    return pkg;
  }
  function replace(updated: DiscountPackage): DiscountPackage {
    packages = packages.map((p) => (p.packageId === updated.packageId ? updated : p));
    return structuredClone(updated);
  }
  function requireStatus(pkg: DiscountPackage, status: DiscountPackage['status'], code: string, message: string) {
    if (pkg.status !== status) throw new PromotionError(code, `${message} (status is ${pkg.status})`, 409);
  }

  return {
    async listPackages() {
      await sleep(latencyMs);
      return structuredClone(packages);
    },
    async listRoomPolicies() {
      await sleep(latencyMs);
      return structuredClone(policies);
    },
    async listRooms() {
      await sleep(latencyMs);
      return structuredClone(ROOMS);
    },
    async createPackage(input: PackageInput, draft: boolean) {
      await sleep(latencyMs);
      const at = now();
      const pkg: DiscountPackage = {
        packageId: `new-${next++}`, name: input.name.trim(), discountPercent: input.discountPercent,
        status: draft ? 'DRAFT' : 'ACTIVE', createdAt: at, updatedAt: at, cancelledAt: null,
      };
      packages = [...packages, pkg];
      return structuredClone(pkg);
    },
    async updateDraft(packageId, input) {
      await sleep(latencyMs);
      const pkg = find(packageId);
      requireStatus(pkg, 'DRAFT', 'PACKAGE_NOT_DRAFT', 'Only a draft can be edited');
      return replace({ ...pkg, name: input.name.trim(), discountPercent: input.discountPercent, updatedAt: now() });
    },
    async startPackage(packageId) {
      await sleep(latencyMs);
      const pkg = find(packageId);
      requireStatus(pkg, 'DRAFT', 'PACKAGE_NOT_DRAFT', 'Only a draft can be started');
      return replace({ ...pkg, status: 'ACTIVE', updatedAt: now() });
    },
    async endPackage(packageId) {
      await sleep(latencyMs);
      const pkg = find(packageId);
      requireStatus(pkg, 'ACTIVE', 'PACKAGE_NOT_ACTIVE', 'Only an active package can be ended');
      policies = policies.filter((p) => p.packageId !== packageId);
      const at = now();
      return replace({ ...pkg, status: 'CANCELLED', updatedAt: at, cancelledAt: at });
    },
    async assignPackage(roomId, packageId) {
      await sleep(latencyMs);
      const pkg = find(packageId);
      if (pkg.status !== 'ACTIVE') {
        throw new PromotionError('PACKAGE_NOT_ACTIVE', 'Only an active package can be given to a room', 409);
      }
      if (!ROOMS.some((r) => r.roomId === roomId)) throw new PromotionError('NOT_FOUND', 'Room not found', 404);
      const policy: RoomPolicy = { roomId, packageId, assignedAt: now() };
      policies = [...policies.filter((p) => p.roomId !== roomId), policy];
      return structuredClone(policy);
    },
    async unassignPackage(roomId) {
      await sleep(latencyMs);
      if (!policies.some((p) => p.roomId === roomId)) throw new PromotionError('NOT_FOUND', 'This room has no package', 404);
      policies = policies.filter((p) => p.roomId !== roomId);
    },
  };
}
