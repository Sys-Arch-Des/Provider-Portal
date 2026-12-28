import { afterEach, describe, expect, it, vi } from 'vitest';
import { HttpClient, HttpError } from '../../../services/http/httpClient';
import { createHttpBookingService } from './bookingService';

const answer = (status: number, body: unknown) => new Response(JSON.stringify(body), { status });

function setUp(response: Response) {
  const fetchMock = vi.fn<typeof fetch>().mockResolvedValue(response);
  vi.stubGlobal('fetch', fetchMock);
  return { fetchMock, service: createHttpBookingService(new HttpClient({ baseUrl: '' })) };
}

afterEach(() => vi.unstubAllGlobals());

describe('http booking service', () => {
  it('approves through the booking endpoint and returns the new status', async () => {
    const change = { bookingId: 'a/b', bookingStatus: 'APPROVED', reservationVersion: 2 };
    const { fetchMock, service } = setUp(answer(200, change));

    await expect(service.approve('a/b')).resolves.toEqual(change);
    expect(fetchMock.mock.calls[0][0]).toBe('/api/v1/bookings/a%2Fb/approve');
    expect(fetchMock.mock.calls[0][1]?.method).toBe('POST');
  });

  it('keeps the code of a refusal', async () => {
    const { service } = setUp(answer(409, { error: { code: 'BOOKING_NOT_PENDING', message: 'x', retryable: false } }));

    const error = await service.approve('b').catch((e: unknown) => e);
    expect(error).toBeInstanceOf(HttpError);
    expect((error as HttpError).code).toBe('BOOKING_NOT_PENDING');
  });

  it('fails clearly, without a request, where the backend has no endpoint yet', async () => {
    const { fetchMock, service } = setUp(answer(200, {}));

    await expect(service.listBookings()).rejects.toThrow('no list yet');
    await expect(service.getBooking('b')).rejects.toThrow('no detail yet');
    await expect(service.cancel('b', 'Sorry')).rejects.toThrow('no cancel yet');
    await expect(service.archive('b')).rejects.toThrow('no archive yet');
    await expect(service.unarchive('b')).rejects.toThrow('no unarchive yet');
    expect(fetchMock).not.toHaveBeenCalled();
  });
});
