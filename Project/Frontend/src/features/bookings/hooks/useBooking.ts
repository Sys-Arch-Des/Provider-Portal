// Loads one booking for its page. The answer records which booking and attempt it belongs to, so another booking or a
// retry reads as "loading" (same pattern as useArchivedRoom).
import { useCallback, useEffect, useState } from 'react';
import { HttpError } from '../../../services/http/httpClient';
import { useBookingFilter } from '../../../stores/bookingFilterStore';
import { useBookingService } from '../services/BookingServiceContext';
import type { BookingChange } from '../services/bookingService';
import type { BookingDetail, BookingTab } from '../types';

type Result = { status: 'ready'; booking: BookingDetail } | { status: 'not-found' } | { status: 'error' };
export type BookingState = { status: 'loading' } | Result;

const isNotFound = (e: unknown) => e instanceof HttpError && e.status === 404;

export interface UseBooking {
  state: BookingState;
  /** The tab the list is on. The filter store keeps it and the property, so a plain link to the list returns to both. */
  tab: BookingTab;
  /** Loads from the start, with the loading state. */
  retry: () => void;
  /** Shows a status the server answered. An older one than on the page is ignored. */
  apply: (change: BookingChange) => void;
  /** Reads the booking again while the page stays in place: a list of one, empty when it is gone, null when that failed. */
  refresh: () => Promise<BookingDetail[] | null>;
}

export function useBooking(bookingId: string): UseBooking {
  const service = useBookingService();
  const { tab } = useBookingFilter();
  const [attempt, setAttempt] = useState(0);
  const [answer, setAnswer] = useState<{ key: string; result: Result } | null>(null);
  const key = `${bookingId}#${attempt}`;

  useEffect(() => {
    const ctrl = new AbortController();
    const show = (result: Result) => !ctrl.signal.aborted && setAnswer({ key, result });
    service
      .getBooking(bookingId, ctrl.signal)
      .then((booking) => show({ status: 'ready', booking }))
      .catch((e: unknown) => show({ status: isNotFound(e) ? 'not-found' : 'error' }));
    return () => ctrl.abort();
  }, [service, bookingId, key]);

  const retry = useCallback(() => setAttempt((n) => n + 1), []);
  const apply = useCallback((change: BookingChange) => {
    setAnswer((a) => {
      if (a?.result.status !== 'ready') return a;
      const { booking } = a.result;
      const newer = change.bookingId === booking.bookingId && change.reservationVersion > booking.reservationVersion;
      return newer ? { ...a, result: { status: 'ready', booking: { ...booking, ...change } } } : a;
    });
  }, []);

  const refresh = useCallback(async () => {
    try {
      const booking = await service.getBooking(bookingId);
      setAnswer({ key, result: { status: 'ready', booking } });
      return [booking];
    } catch (e) {
      if (!isNotFound(e)) return null;
      setAnswer({ key, result: { status: 'not-found' } });
      return [];
    }
  }, [service, bookingId, key]);

  return { state: answer?.key === key ? answer.result : { status: 'loading' }, tab, retry, apply, refresh };
}
