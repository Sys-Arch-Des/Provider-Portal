// Data and actions for the Promotions page (SRS 2.8): the provider's packages, which room uses which package, and the
// provider's rooms. Every action refreshes the data afterwards, also when it fails, so the page never shows a state
// the server no longer has (for example a draft someone else started in another tab).
import { useCallback, useEffect, useRef, useState } from 'react';
import { useDiscountService } from '../services/DiscountServiceContext';
import { DiscountError, type DiscountService } from '../services/discountService';
import type { DiscountPackage, PackageInput, PackageStatus, PromotionRoom, RoomPolicy } from '../types';

export type PromotionsState =
  | { status: 'loading' }
  | { status: 'error' }
  | {
      status: 'ready';
      /** Running first, then drafts, then ended; newest first within each. */
      packages: DiscountPackage[];
      policies: RoomPolicy[];
      /** null when room-service could not be reached: the packages still show, the room switches don't. */
      rooms: PromotionRoom[] | null;
    };

export type ActionResult =
  | { ok: true; packageId: string; /** Set when the main step worked but a follow-up step did not. */ warning?: string }
  | { ok: false; message: string };

export interface SaveRequest {
  /** Omit to create a new package. */
  packageId?: string;
  input: PackageInput;
  /** true: save as draft. false: start it (and give it the chosen rooms). */
  draft: boolean;
  /** Rooms to give the package when it starts. A draft cannot hold rooms (discount-service gives rooms only to ACTIVE packages). */
  roomIds: string[];
}

const ORDER: Record<PackageStatus, number> = { ACTIVE: 0, DRAFT: 1, CANCELLED: 2 };

function sortPackages(packages: DiscountPackage[]): DiscountPackage[] {
  const when = (p: DiscountPackage) => p.cancelledAt ?? p.updatedAt;
  return [...packages].sort((a, b) => ORDER[a.status] - ORDER[b.status] || when(b).localeCompare(when(a)));
}

/** Words for the provider. The code decides the sentence; the server's own message is for logs only. */
export function messageFor(error: unknown): string {
  if (error instanceof DiscountError) {
    switch (error.code) {
      case 'PACKAGE_NOT_DRAFT':
        return 'This promotion has already started, so it can no longer be edited. The list is up to date again.';
      case 'PACKAGE_NOT_ACTIVE':
        return 'This promotion is not running any more. The list is up to date again.';
      case 'NOT_FOUND':
        return 'This promotion or room no longer exists. The list is up to date again.';
      case 'VALIDATION_ERROR':
        return 'Check the name and the discount, then try again.';
      case 'CONCURRENT_UPDATE':
        return 'This promotion was changed at the same moment somewhere else. The list is up to date again; try once more.';
      case 'FORBIDDEN':
        return 'This room or promotion belongs to another account.';
      case 'ROOM_ARCHIVED':
        return 'This room is archived, so it can\'t get a promotion. The list is up to date again.';
    }
  }
  return 'That did not work. Check your connection and try again.';
}

async function load(service: DiscountService, signal?: AbortSignal) {
  const [packages, policies, rooms] = await Promise.all([
    service.listPackages(signal),
    service.listRoomPolicies(signal),
    service.listRooms(signal).catch(() => null),
  ]);
  return { status: 'ready' as const, packages: sortPackages(packages), policies, rooms };
}

export function usePromotions() {
  const service = useDiscountService();
  const [state, setState] = useState<PromotionsState>({ status: 'loading' });
  const [attempt, setAttempt] = useState(0);
  const mounted = useRef(true);
  // Each load gets a number; only the newest one may set the state, so a slow older answer never overwrites a newer one.
  const loadSeq = useRef(0);

  useEffect(() => {
    mounted.current = true;
    return () => {
      mounted.current = false;
    };
  }, []);

  useEffect(() => {
    const ctrl = new AbortController();
    const seq = ++loadSeq.current;
    const current = () => !ctrl.signal.aborted && seq === loadSeq.current;
    load(service, ctrl.signal)
      .then((ready) => current() && setState(ready))
      .catch(() => current() && setState({ status: 'error' }));
    return () => ctrl.abort();
  }, [service, attempt]);

  const reload = useCallback(() => {
    setState({ status: 'loading' });
    setAttempt((n) => n + 1);
  }, []);

  /** Re-reads the data without a loading state, so the page stays in place. */
  const refresh = useCallback(async () => {
    const seq = ++loadSeq.current;
    try {
      const ready = await load(service);
      if (mounted.current && seq === loadSeq.current) setState(ready);
    } catch {
      // Keep what is shown; the next action or a reload tries again.
    }
  }, [service]);

  /** Runs one action, refreshes, and turns an error into a sentence. */
  const run = useCallback(
    async (action: () => Promise<{ packageId: string; warning?: string }>): Promise<ActionResult> => {
      try {
        const result = await action();
        await refresh();
        return { ok: true, ...result };
      } catch (e) {
        await refresh();
        return { ok: false, message: messageFor(e) };
      }
    },
    [refresh],
  );

  const save = useCallback(
    ({ packageId, input, draft, roomIds }: SaveRequest) =>
      run(async () => {
        let pkg: DiscountPackage;
        if (packageId === undefined) {
          pkg = await service.createPackage(input, draft);
        } else {
          pkg = await service.updateDraft(packageId, input);
          if (!draft) pkg = await service.startPackage(packageId);
        }
        if (draft || roomIds.length === 0) return { packageId: pkg.packageId };
        // The package is running now; give it its rooms. A room that fails does not undo the start.
        const results = await Promise.allSettled(roomIds.map((roomId) => service.assignPackage(roomId, pkg.packageId)));
        const failed = results.filter((r) => r.status === 'rejected').length;
        return {
          packageId: pkg.packageId,
          warning:
            failed > 0
              ? `${failed === 1 ? '1 room' : `${failed} rooms`} could not be given this promotion. Switch ${failed === 1 ? 'it' : 'them'} on again below.`
              : undefined,
        };
      }),
    [run, service],
  );

  const end = useCallback(
    (packageId: string) =>
      run(async () => {
        await service.endPackage(packageId);
        return { packageId };
      }),
    [run, service],
  );

  /** Switches a running package on or off for one room. On replaces the room's other package. */
  const setRoom = useCallback(
    (packageId: string, roomId: string, on: boolean) =>
      run(async () => {
        if (on) await service.assignPackage(roomId, packageId);
        else await service.unassignPackage(roomId);
        return { packageId };
      }),
    [run, service],
  );

  return { ...state, reload, save, end, setRoom };
}
