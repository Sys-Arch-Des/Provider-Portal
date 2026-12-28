// Loads the provider's bookings once and derives what the page shows from them and from the filter store:
// tab counts, the properties to choose from, and the rows of the open tab.
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { bookingFilterStore, useBookingFilter, type BookingFilterStore } from '../../../stores/bookingFilterStore';
import { ALL_PROPERTIES, countByTab, filterableProperties, inProperty, visibleBookings, withChange, type PropertyOption } from '../bookingList';
import { useBookingService } from '../services/BookingServiceContext';
import type { BookingChange } from '../services/bookingService';
import type { BookingListItem, BookingTab } from '../types';

type Load = { status: 'loading' } | { status: 'error' } | { status: 'ready'; items: BookingListItem[] };

export type BookingsState =
  | { status: 'loading' }
  | { status: 'error' }
  | {
      status: 'ready';
      /** The properties the filter offers; empty hides the filter. */
      properties: PropertyOption[];
      /** The open property: a branch id, or all properties. */
      branchId: string;
      /** Every booking of the open property, all tabs: the lead sentence is built from them. */
      inProperty: BookingListItem[];
      counts: Record<BookingTab, number>;
      /** The rows of the open tab in the open property. */
      visible: BookingListItem[];
    };

export interface UseBookings {
  state: BookingsState;
  tab: BookingTab;
  setTab: (tab: BookingTab) => void;
  setBranch: (branchId: string) => void;
  /** Loads from the start, with the loading state. */
  reload: () => void;
  /** Reads the bookings again while the page stays in place. Null when that failed; the page then keeps what it shows. */
  refresh: () => Promise<BookingListItem[] | null>;
  /** Shows a change the server answered, without reading the whole list again. An older one than on the page is ignored. */
  apply: (change: BookingChange) => void;
}

/**
 * Newer of the two for each booking: a list that was read before an action finished must not undo it on the page.
 * Archiving does not raise the version, so `keepArchive` names the bookings whose archive time on the page is newer.
 */
function merge(fetched: BookingListItem[], shown: readonly BookingListItem[], keepArchive: ReadonlySet<string>): BookingListItem[] {
  const byId = new Map(shown.map((b) => [b.bookingId, b]));
  return fetched.map((b) => {
    const current = byId.get(b.bookingId);
    if (!current) return b;
    if (current.reservationVersion > b.reservationVersion) return current;
    return keepArchive.has(b.bookingId) ? { ...b, archivedAt: current.archivedAt } : b;
  });
}

export function useBookings(store: BookingFilterStore = bookingFilterStore): UseBookings {
  const service = useBookingService();
  const { tab, branchId } = useBookingFilter(store);
  const [load, setLoad] = useState<Load>({ status: 'loading' });
  const [attempt, setAttempt] = useState(0);
  // Refreshes can overlap. An answer is shown unless a newer one is on the page already.
  const lastRefresh = useRef(0);
  const shownRefresh = useRef(0);
  // For each booking archived or unarchived here: the last refresh that had started by then. It may have read the old state.
  const archiveChanges = useRef(new Map<string, number>());

  useEffect(() => {
    const ctrl = new AbortController();
    service
      .listBookings(ctrl.signal)
      .then((items) => !ctrl.signal.aborted && setLoad({ status: 'ready', items }))
      .catch(() => !ctrl.signal.aborted && setLoad({ status: 'error' }));
    return () => ctrl.abort();
  }, [service, attempt]);

  const state = useMemo<BookingsState>(() => {
    if (load.status !== 'ready') return load;
    const properties = filterableProperties(load.items);
    // A property that is no longer in the data or in the filter (for example after a reload) falls back to all properties.
    const open = properties.some((p) => p.branchId === branchId) ? branchId : ALL_PROPERTIES;
    return {
      status: 'ready',
      properties,
      branchId: open,
      inProperty: inProperty(load.items, open),
      counts: countByTab(load.items, open),
      visible: visibleBookings(load.items, tab, open),
    };
  }, [load, tab, branchId]);

  const reload = useCallback(() => {
    setLoad({ status: 'loading' });
    setAttempt((n) => n + 1);
  }, []);

  const refresh = useCallback(async () => {
    const mine = ++lastRefresh.current;
    try {
      const items = await service.listBookings();
      if (mine > shownRefresh.current) {
        shownRefresh.current = mine;
        const keepArchive = new Set([...archiveChanges.current].filter(([, started]) => mine <= started).map(([id]) => id));
        setLoad((l) => (l.status === 'ready' ? { status: 'ready', items: merge(items, l.items, keepArchive) } : l));
      }
      return items;
    } catch {
      return null;
    }
  }, [service]);

  const apply = useCallback((change: BookingChange) => {
    if (change.archivedAt !== undefined) archiveChanges.current.set(change.bookingId, lastRefresh.current);
    setLoad((l) =>
      l.status === 'ready' ? { status: 'ready', items: l.items.map((b) => (b.bookingId === change.bookingId ? withChange(b, change) : b)) } : l,
    );
  }, []);

  return { state, tab, setTab: store.setTab, setBranch: store.setBranch, reload, refresh, apply };
}
