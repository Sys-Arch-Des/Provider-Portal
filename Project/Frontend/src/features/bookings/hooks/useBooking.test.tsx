import type { ReactNode } from 'react';
import { act, renderHook, waitFor } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import { HttpError } from '../../../services/http/httpClient';
import { BookingServiceProvider } from '../services/BookingServiceContext';
import type { BookingService } from '../services/bookingService';
import { createMockBookingService } from '../services/bookingService.mock';
import { useBooking } from './useBooking';

const mock = createMockBookingService(0, () => new Date('2027-01-08T09:00:00Z'));

function renderBooking(getBooking: BookingService['getBooking'] = mock.getBooking) {
  const service = { ...mock, getBooking };
  const wrapper = ({ children }: { children: ReactNode }) => <BookingServiceProvider service={service}>{children}</BookingServiceProvider>;
  return renderHook(({ id }) => useBooking(id), { wrapper, initialProps: { id: 'bk-8' } });
}

const statusOf = (result: ReturnType<typeof renderBooking>['result']) => {
  const { state } = result.current;
  return state.status === 'ready' ? state.booking.bookingStatus : state.status;
};

describe('useBooking', () => {
  it('shows a newer status and ignores one that is older or the same', async () => {
    const { result } = renderBooking();
    await waitFor(() => expect(statusOf(result)).toBe('APPROVED'));

    act(() => result.current.apply({ bookingId: 'bk-8', bookingStatus: 'CANCELLED_BY_CUSTOMER', reservationVersion: 3 }));
    expect(statusOf(result)).toBe('CANCELLED_BY_CUSTOMER');

    act(() => result.current.apply({ bookingId: 'bk-8', bookingStatus: 'APPROVED', reservationVersion: 2 }));
    act(() => result.current.apply({ bookingId: 'bk-8', bookingStatus: 'APPROVED', reservationVersion: 3 }));
    expect(statusOf(result)).toBe('CANCELLED_BY_CUSTOMER');
  });

  it('ignores the answer of a load that was stopped', async () => {
    let failFirst: () => void = () => {};
    const { result, rerender } = renderBooking((id) =>
      id === 'bk-8' ? new Promise((_, reject) => (failFirst = () => reject(new Error('aborted')))) : mock.getBooking(id),
    );
    rerender({ id: 'bk-1' }); // stops the load of bk-8
    await waitFor(() => expect(statusOf(result)).toBe('PENDING'));

    await act(async () => failFirst());

    expect(statusOf(result)).toBe('PENDING');
  });

  it('says "not found" for an address whose id the API refuses (400), where "Try again" could not help', async () => {
    const { result } = renderBooking(() =>
      Promise.reject(new HttpError(400, { code: 'VALIDATION_ERROR', message: 'bookingId is not valid', retryable: false })),
    );

    await waitFor(() => expect(statusOf(result)).toBe('not-found'));
  });

  it('refresh: an empty list and "not found" when the booking is gone, null and no change when it can’t be read', async () => {
    let failure: Error | null = null;
    const { result } = renderBooking((id) => (failure ? Promise.reject(failure) : mock.getBooking(id)));
    await waitFor(() => expect(statusOf(result)).toBe('APPROVED'));

    failure = new Error('down');
    await act(async () => expect(await result.current.refresh()).toBeNull());
    expect(statusOf(result)).toBe('APPROVED');

    failure = new HttpError(404, { code: 'BOOKING_NOT_FOUND', message: 'x', retryable: false });
    await act(async () => expect(await result.current.refresh()).toEqual([]));
    expect(statusOf(result)).toBe('not-found');
  });
});
