// The Bookings page's filter (FE-L05): the open tab and the property. A small external store, so the choice survives
// leaving the page and coming back without a state library.
import { useSyncExternalStore } from 'react';
import { ALL_PROPERTIES } from '../features/bookings/bookingList';
import type { BookingTab } from '../features/bookings/types';

export interface BookingFilter {
  tab: BookingTab;
  /** A branch id, or `ALL_PROPERTIES`. */
  branchId: string;
}

export interface BookingFilterStore {
  get(): BookingFilter;
  subscribe(listener: () => void): () => void;
  setTab(tab: BookingTab): void;
  setBranch(branchId: string): void;
}

const INITIAL: BookingFilter = { tab: 'new', branchId: ALL_PROPERTIES };

export function createBookingFilterStore(): BookingFilterStore {
  let state = INITIAL;
  const listeners = new Set<() => void>();
  const set = (next: BookingFilter) => {
    if (next.tab === state.tab && next.branchId === state.branchId) return;
    state = next;
    listeners.forEach((listener) => listener());
  };
  return {
    get: () => state,
    subscribe(listener) {
      listeners.add(listener);
      return () => listeners.delete(listener);
    },
    setTab: (tab) => set({ ...state, tab }),
    setBranch: (branchId) => set({ ...state, branchId }),
  };
}

export const bookingFilterStore = createBookingFilterStore();

export function useBookingFilter(store: BookingFilterStore = bookingFilterStore): BookingFilter {
  return useSyncExternalStore(store.subscribe, store.get);
}
