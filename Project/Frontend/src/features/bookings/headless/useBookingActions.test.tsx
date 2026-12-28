import type { ReactNode } from 'react';
import { act, renderHook } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { HttpError } from '../../../services/http/httpClient';
import { BookingServiceProvider } from '../services/BookingServiceContext';
import { createMockBookingService } from '../services/bookingService.mock';
import type { BookingListItem } from '../types';
import { useBookingActions } from './useBookingActions';

const mock = createMockBookingService(0, () => new Date('2027-01-08T09:00:00Z'));
const notCancellable = new HttpError(409, { code: 'BOOKING_NOT_CANCELLABLE', message: 'x', retryable: false });

function renderActions(refresh: () => Promise<BookingListItem[] | null>) {
  const service = { ...mock, cancel: vi.fn().mockRejectedValue(notCancellable) };
  const wrapper = ({ children }: { children: ReactNode }) => <BookingServiceProvider service={service}>{children}</BookingServiceProvider>;
  return renderHook(() => useBookingActions({ apply: () => {}, refresh }), { wrapper });
}

describe('useBookingActions', () => {
  it('says a request can’t be declined any more when its check-in day has started, not "try again"', async () => {
    const [request] = (await mock.listBookings()).filter((b) => b.bookingStatus === 'PENDING');
    const { result } = renderActions(async () => [request]);

    let outcome;
    await act(async () => {
      outcome = await result.current.cancel(request, '');
    });

    expect(outcome).toEqual({ kind: 'failed', reason: 'not-cancellable' });
  });

  /** The same 409 comes for a booking that is already cancelled, perhaps by an earlier try whose answer was lost. */
  it('says it can’t tell when the bookings can’t be read again, instead of blaming the check-in day', async () => {
    const [request] = (await mock.listBookings()).filter((b) => b.bookingStatus === 'PENDING');
    const { result } = renderActions(async () => null);

    let outcome;
    await act(async () => {
      outcome = await result.current.cancel(request, '');
    });

    expect(outcome).toEqual({ kind: 'unknown' });
  });
});
