// Headless booking actions (FE-U01): confirm and cancel one booking, for the list row and later the detail page (#240).
//
// After an error the bookings are read again and their status decides the outcome, not the error: an answer can get lost
// after the server did the work, and the guest can cancel at the same moment.
import { useCallback, useRef, useState } from 'react';
import { HttpError } from '../../../services/http/httpClient';
import { useBookingService } from '../services/BookingServiceContext';
import type { BookingChange } from '../services/bookingService';
import type { BookingListItem, BookingStatus } from '../types';

export type ActionOutcome =
  | { kind: 'done' }
  /** The booking had already changed. `booking` is how it is now, or null when it is not in the list any more. */
  | { kind: 'changed'; booking: BookingListItem | null }
  /** The booking is still as it was, so the provider can try again. */
  | { kind: 'failed'; reason: 'payment-not-received' | 'other' }
  /** The bookings could not be read either: the action may or may not have worked. */
  | { kind: 'unknown' };

export interface UseBookingActionsOptions {
  /** Shows the new status the server answered. */
  apply: (change: BookingChange) => void;
  /** Reads the bookings again; null when that fails too. */
  refresh: () => Promise<BookingListItem[] | null>;
}

export function useBookingActions({ apply, refresh }: UseBookingActionsOptions) {
  const service = useBookingService();
  // The ref stops a second click in the same moment; the state shows the row as busy.
  const running = useRef(new Set<string>());
  const [busyIds, setBusyIds] = useState<ReadonlySet<string>>(new Set());

  const run = useCallback(
    async (booking: BookingListItem, target: BookingStatus, call: () => Promise<BookingChange>): Promise<ActionOutcome | null> => {
      const id = booking.bookingId;
      if (running.current.has(id)) return null;
      running.current.add(id);
      setBusyIds(new Set(running.current));
      try {
        apply(await call());
        return { kind: 'done' };
      } catch (e) {
        const code = e instanceof HttpError ? e.code : null;
        const reason = code === 'PAYMENT_NOT_RECEIVED' ? 'payment-not-received' : 'other';
        const items = await refresh();
        if (!items) return reason === 'payment-not-received' ? { kind: 'failed', reason } : { kind: 'unknown' };
        const now = items.find((b) => b.bookingId === id) ?? null;
        if (now?.bookingStatus === target) return { kind: 'done' };
        if (now?.bookingStatus === booking.bookingStatus) return { kind: 'failed', reason };
        return { kind: 'changed', booking: now };
      } finally {
        running.current.delete(id);
        setBusyIds(new Set(running.current));
      }
    },
    [apply, refresh],
  );

  /** Both resolve to null when an action on the same booking is still running. */
  const confirm = useCallback((b: BookingListItem) => run(b, 'APPROVED', () => service.approve(b.bookingId)), [run, service]);
  const cancel = useCallback(
    (b: BookingListItem, message: string) => run(b, 'CANCELLED_BY_PROVIDER', () => service.cancel(b.bookingId, message)),
    [run, service],
  );

  return { busyIds, confirm, cancel };
}
