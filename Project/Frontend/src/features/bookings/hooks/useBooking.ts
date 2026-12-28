// Loads one booking for its page. The page has the booking id as its key, so another booking starts from a new hook and
// an answer for this one can never reach it.
import { useCallback, useEffect, useState } from 'react';
import { HttpError } from '../../../services/http/httpClient';
import { bookingFilterStore, useBookingFilter } from '../../../stores/bookingFilterStore';
import { ALL_PROPERTIES, withChange } from '../bookingList';
import { useBookingService } from '../services/BookingServiceContext';
import type { BookingChange } from '../services/bookingService';
import type { BookingDetail, BookingTab } from '../types';

export type BookingState =
  | { status: 'loading' }
  | { status: 'ready'; booking: BookingDetail }
  | { status: 'not-found' }
  | { status: 'error' };

/** 404, or 400 for an address whose id is not a booking id (for example /bookings/foo): trying again can't find it either. */
const isNotFound = (e: unknown) => e instanceof HttpError && (e.status === 404 || (e.status === 400 && e.code === 'VALIDATION_ERROR'));

export interface UseBooking {
  state: BookingState;
  /** The tab the list is on. The filter store keeps it and the property, so a plain link to the list returns to both. */
  tab: BookingTab;
  /** Makes the list open on this tab, and on all properties when its filter would hide a booking of this property. */
  showInList: (tab: BookingTab, branchId: string) => void;
  /** Loads from the start, with the loading state. */
  retry: () => void;
  /** Shows a change the server answered. An older one than on the page is ignored. */
  apply: (change: BookingChange) => void;
  /** Reads the booking again while the page stays in place: a list of one, empty when it is gone, null when that failed. */
  refresh: () => Promise<BookingDetail[] | null>;
}

function showInList(tab: BookingTab, branchId: string) {
  bookingFilterStore.setTab(tab);
  if (bookingFilterStore.get().branchId !== branchId) bookingFilterStore.setBranch(ALL_PROPERTIES);
}

export function useBooking(bookingId: string): UseBooking {
  const service = useBookingService();
  const { tab } = useBookingFilter();
  const [attempt, setAttempt] = useState(0);
  const [state, setState] = useState<BookingState>({ status: 'loading' });

  useEffect(() => {
    const ctrl = new AbortController();
    const show = (next: BookingState) => !ctrl.signal.aborted && setState(next);
    service
      .getBooking(bookingId, ctrl.signal)
      .then((booking) => show({ status: 'ready', booking }))
      .catch((e: unknown) => show({ status: isNotFound(e) ? 'not-found' : 'error' }));
    return () => ctrl.abort();
  }, [service, bookingId, attempt]);

  const retry = useCallback(() => {
    setState({ status: 'loading' });
    setAttempt((n) => n + 1);
  }, []);

  const apply = useCallback((change: BookingChange) => {
    setState((s) => (s.status === 'ready' ? { status: 'ready', booking: withChange(s.booking, change) } : s));
  }, []);

  const refresh = useCallback(async () => {
    try {
      const booking = await service.getBooking(bookingId);
      setState({ status: 'ready', booking });
      return [booking];
    } catch (e) {
      if (!isNotFound(e)) return null;
      setState({ status: 'not-found' });
      return [];
    }
  }, [service, bookingId]);

  return { state, tab, showInList, retry, apply, refresh };
}
