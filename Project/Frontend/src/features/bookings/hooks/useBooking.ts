// Loads one booking for its page. The answer records which booking and attempt it belongs to, so another booking or a
// retry reads as "loading" (same pattern as useArchivedRoom).
import { useCallback, useEffect, useState } from 'react';
import { HttpError } from '../../../services/http/httpClient';
import { useBookingFilter } from '../../../stores/bookingFilterStore';
import { useBookingService } from '../services/BookingServiceContext';
import type { BookingDetail, BookingTab } from '../types';

type Result = { status: 'ready'; booking: BookingDetail } | { status: 'not-found' } | { status: 'error' };
export type BookingState = { status: 'loading' } | Result;

export interface UseBooking {
  state: BookingState;
  /** The tab the list is on. The filter store keeps it and the property, so a plain link to the list returns to both. */
  tab: BookingTab;
  retry: () => void;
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
      .catch((e: unknown) => show({ status: e instanceof HttpError && e.status === 404 ? 'not-found' : 'error' }));
    return () => ctrl.abort();
  }, [service, bookingId, key]);

  const retry = useCallback(() => setAttempt((n) => n + 1), []);
  return { state: answer?.key === key ? answer.result : { status: 'loading' }, tab, retry };
}
