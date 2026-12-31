// Loads the provider's properties with their rooms, for the Rooms page.
// Every property's rooms are needed up front because the tabs and the heading show room counts,
// and the API has no "all my rooms" call.
import { useCallback, useEffect, useState } from 'react';
import { useRoomService } from '../services/RoomServiceContext';
import type { RoomService } from '../services/roomService';
import type { ArchivedRoomView, BranchView, Occupancy, RoomView } from '../types';

export interface Property {
  branch: BranchView;
  /** null when this property's rooms could not be loaded; the other properties still work. */
  rooms: RoomView[] | null;
  /** Units across all rooms; null when the rooms could not be loaded. */
  roomCount: number | null;
  /** null when booked nights are not available. */
  occupancy: Occupancy | null;
  /** null when the archive is not available. */
  archivedRooms: ArchivedRoomView[] | null;
}

export type RoomsState =
  | { status: 'loading' }
  | { status: 'error' }
  | {
      status: 'ready';
      properties: Property[];
      /** null when any property's rooms are missing, so a wrong total is never shown. */
      totalRooms: number | null;
    };

// The page waits for the nights this long, then shows the rooms without them. A stopped Booking Service answers sooner
// (503); one that hangs would otherwise hide the rooms until the Gateway gives up, after 35 s.
const NIGHTS_LIMIT_MS = 5000;

async function loadProperty(service: RoomService, branch: BranchView, signal: AbortSignal): Promise<Property> {
  const [rooms, occupancy, archivedRooms] = await Promise.all([
    service.listRooms(branch.branchId, signal).catch(() => null),
    service.getOccupancy(branch.branchId, AbortSignal.any([signal, AbortSignal.timeout(NIGHTS_LIMIT_MS)])).catch(() => null),
    service.listArchivedRooms(branch.branchId, signal).catch(() => null),
  ]);
  return { branch, rooms, roomCount: rooms && rooms.reduce((sum, r) => sum + r.quantity, 0), occupancy, archivedRooms };
}

export function useRooms(): RoomsState & { reload: () => void } {
  const service = useRoomService();
  const [state, setState] = useState<RoomsState>({ status: 'loading' });
  const [attempt, setAttempt] = useState(0);

  useEffect(() => {
    const ctrl = new AbortController();
    service
      .listBranches(ctrl.signal)
      .then((branches) => Promise.all(branches.map((b) => loadProperty(service, b, ctrl.signal))))
      .then((properties) => {
        if (ctrl.signal.aborted) return;
        const totalRooms = properties.reduce<number | null>(
          (sum, p) => (sum === null || p.roomCount === null ? null : sum + p.roomCount),
          0,
        );
        setState({ status: 'ready', properties, totalRooms });
      })
      .catch(() => !ctrl.signal.aborted && setState({ status: 'error' }));
    return () => ctrl.abort();
  }, [service, attempt]);

  const reload = useCallback(() => {
    setState({ status: 'loading' });
    setAttempt((n) => n + 1);
  }, []);

  return { ...state, reload };
}
