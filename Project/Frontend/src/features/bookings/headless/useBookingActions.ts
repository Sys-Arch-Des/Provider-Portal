// Headless booking actions (FE-U01): confirm, cancel, archive and unarchive one booking, for the list row and the booking page.
//
// After an error the bookings are read again and they decide the outcome, not the error: an answer can get lost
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
  /**
   * The booking is still as it was. `other` can be tried again; the two others cannot: the payment has not arrived, or
   * the check-in day has started, so the booking can no longer be cancelled (known only once the booking was read again).
   */
  | { kind: 'failed'; reason: FailReason }
  /** The bookings could not be read either: the action may or may not have worked. */
  | { kind: 'unknown' };

export interface UseBookingActionsOptions {
  /** Shows the change the server answered. */
  apply: (change: BookingChange) => void;
  /** Reads the bookings again; null when that fails too. */
  refresh: () => Promise<BookingListItem[] | null>;
}

export type FailReason = 'payment-not-received' | 'not-cancellable' | 'other';

/** Refusals that say why, so trying again would get the same answer. */
const REFUSALS: ReadonlyMap<string, FailReason> = new Map([
  ['PAYMENT_NOT_RECEIVED', 'payment-not-received'],
  ['BOOKING_NOT_CANCELLABLE', 'not-cancellable'],
]);

const hasStatus = (status: BookingStatus) => (b: BookingListItem) => b.bookingStatus === status;

export function useBookingActions({ apply, refresh }: UseBookingActionsOptions) {
  const service = useBookingService();
  // The ref stops a second click in the same moment; the state shows the row as busy.
  const running = useRef(new Set<string>());
  const [busyIds, setBusyIds] = useState<ReadonlySet<string>>(new Set());

  const run = useCallback(
    async (booking: BookingListItem, isDone: (now: BookingListItem) => boolean, call: () => Promise<BookingChange>): Promise<ActionOutcome | null> => {
      const id = booking.bookingId;
      if (running.current.has(id)) return null;
      running.current.add(id);
      setBusyIds(new Set(running.current));
      try {
        apply(await call());
        return { kind: 'done' };
      } catch (e) {
        const code = e instanceof HttpError ? e.code : undefined;
        const reason: FailReason = (code && REFUSALS.get(code)) || 'other';
        const items = await refresh();
        // Only a missing payment is certain without reading the booking again. BOOKING_NOT_CANCELLABLE also comes for a
        // booking that is already cancelled or completed, perhaps by this very action, so it needs the read (#310 review).
        if (!items) return reason === 'payment-not-received' ? { kind: 'failed', reason } : { kind: 'unknown' };
        const now = items.find((b) => b.bookingId === id) ?? null;
        if (now && isDone(now)) return { kind: 'done' };
        if (now?.bookingStatus === booking.bookingStatus) return { kind: 'failed', reason };
        return { kind: 'changed', booking: now };
      } finally {
        running.current.delete(id);
        setBusyIds(new Set(running.current));
      }
    },
    [apply, refresh],
  );

  /** All resolve to null when an action on the same booking is still running. */
  const confirm = useCallback((b: BookingListItem) => run(b, hasStatus('APPROVED'), () => service.approve(b.bookingId)), [run, service]);
  const cancel = useCallback(
    (b: BookingListItem, message: string) => run(b, hasStatus('CANCELLED_BY_PROVIDER'), () => service.cancel(b.bookingId, message)),
    [run, service],
  );

  const archive = useCallback((b: BookingListItem) => run(b, (now) => now.archivedAt !== null, () => service.archive(b.bookingId)), [run, service]);
  const unarchive = useCallback((b: BookingListItem) => run(b, (now) => now.archivedAt === null, () => service.unarchive(b.bookingId)), [run, service]);

  return { busyIds, confirm, cancel, archive, unarchive };
}
