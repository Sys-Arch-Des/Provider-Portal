import type { ReactNode } from 'react';
import { act, renderHook } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { HttpError } from '../../../services/http/httpClient';
import { BookingServiceProvider } from '../services/BookingServiceContext';
import { createMockBookingService } from '../services/bookingService.mock';
import type { BookingListItem } from '../types';
import { useBookingActions } from './useBookingActions';

const mock = createMockBookingService(0, () => new Date('2027-01-08T09:00:00Z'));
const refusal = (code: string) => new HttpError(409, { code, message: 'x', retryable: false });

function renderActions(code: string, refresh: () => Promise<BookingListItem[] | null>) {
  const service = { ...mock, cancel: vi.fn().mockRejectedValue(refusal(code)) };
  const wrapper = ({ children }: { children: ReactNode }) => <BookingServiceProvider service={service}>{children}</BookingServiceProvider>;
  return renderHook(() => useBookingActions({ apply: () => {}, refresh }), { wrapper });
}

describe('useBookingActions', () => {
  it.each([['read again', true], ['not read again', false]])('says a request can’t be declined any more when its check-in day has started: %s', async (_, read) => {
    const [request] = (await mock.listBookings()).filter((b) => b.bookingStatus === 'PENDING');
    const { result } = renderActions('BOOKING_NOT_CANCELLABLE', async () => (read ? [request] : null));

    let outcome;
    await act(async () => {
      outcome = await result.current.cancel(request, '');
    });

    expect(outcome).toEqual({ kind: 'failed', reason: 'not-cancellable' });
  });

  /** The booking may have changed through an earlier try of the same action, whose answer was lost. */
  it('says it can’t tell when the booking changed and can’t be read again', async () => {
    const [request] = (await mock.listBookings()).filter((b) => b.bookingStatus === 'PENDING');
    const { result } = renderActions('BOOKING_CHANGED', async () => null);

    let outcome;
    await act(async () => {
      outcome = await result.current.cancel(request, '');
    });

    expect(outcome).toEqual({ kind: 'unknown' });
  });

  it('says a second try worked when the first one did but its answer was lost', async () => {
    const [request] = (await mock.listBookings()).filter((b) => b.bookingStatus === 'PENDING');
    const { result } = renderActions('BOOKING_CHANGED', async () => [{ ...request, bookingStatus: 'CANCELLED_BY_PROVIDER' }]);

    let outcome;
    await act(async () => {
      outcome = await result.current.cancel(request, '');
    });

    expect(outcome).toEqual({ kind: 'done' });
  });
});
