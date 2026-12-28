import { afterEach, describe, expect, it, vi } from 'vitest';
import { HttpClient, HttpError } from '../../../services/http/httpClient';
import { createHttpBookingService, PROPERTY_NAME_WAIT_MS } from './bookingService';

const answer = (status: number, body: unknown) => new Response(JSON.stringify(body), { status });

/** Answers by path, so the bookings and the properties can come in any order. */
function setUp(answers: Record<string, () => Response | Promise<Response>>) {
  const fetchMock = vi.fn<typeof fetch>().mockImplementation(async (url) => {
    const respond = answers[String(url)];
    if (!respond) throw new Error(`Unexpected request ${String(url)}`);
    return respond();
  });
  vi.stubGlobal('fetch', fetchMock);
  return { fetchMock, service: createHttpBookingService(new HttpClient({ baseUrl: '' })) };
}

const call = (fetchMock: ReturnType<typeof setUp>['fetchMock'], url: string) => fetchMock.mock.calls.find((c) => c[0] === url)?.[1];

const ROW = { bookingId: 'bk-1', branchId: 'b-1', branchAddress: null, providerName: null, roomName: 'Double', bookingStatus: 'PENDING' };
const BRANCHES = [
  { branchId: 'b-1', name: 'Riverside', cityName: 'Da Nang', addressLine: '1 Bach Dang' },
  { branchId: 'b-2', name: 'Old Town', cityName: 'Hoi An', addressLine: '2 Tran Phu' },
];

afterEach(() => vi.unstubAllGlobals());

describe('http booking service', () => {
  it('lists the bookings and names each property from the room service', async () => {
    const { service } = setUp({
      '/api/v1/bookings': () => answer(200, [ROW, { ...ROW, bookingId: 'bk-2', branchId: 'b-9' }]),
      '/api/v1/branches': () => answer(200, BRANCHES),
    });

    const list = await service.listBookings();

    expect(list.map((b) => [b.bookingId, b.branchAddress])).toEqual([
      ['bk-1', 'Riverside, Da Nang'],
      ['bk-2', null], // a property the room service does not know
    ]);
  });

  it('keeps a name the Booking Service sent', async () => {
    const { service } = setUp({
      '/api/v1/bookings': () => answer(200, [{ ...ROW, branchAddress: 'Lotus, Hue' }]),
      '/api/v1/branches': () => answer(200, BRANCHES),
    });

    expect((await service.listBookings())[0].branchAddress).toBe('Lotus, Hue');
  });

  it('still shows the bookings when the properties cannot be read', async () => {
    const { service } = setUp({
      '/api/v1/bookings': () => answer(200, [ROW]),
      '/api/v1/branches': () => answer(503, { error: { code: 'TEMPORARILY_UNAVAILABLE', message: 'x', retryable: true } }),
    });

    expect(await service.listBookings()).toEqual([ROW]);
  });

  it('shows the bookings after at most a second when the room service does not answer', async () => {
    const { service } = setUp({
      '/api/v1/bookings': () => answer(200, [ROW]),
      '/api/v1/branches': () => new Promise<Response>(() => {}), // never answers
    });

    const start = Date.now();
    const list = await service.listBookings();

    expect(Date.now() - start).toBeLessThan(PROPERTY_NAME_WAIT_MS + 500);
    expect(list).toEqual([ROW]);
  });

  it('uses names that came after the wait on the next load, instead of throwing them away', async () => {
    let answerNames: (r: Response) => void = () => {};
    let firstCall = true;
    const { service } = setUp({
      '/api/v1/bookings': () => answer(200, [ROW]),
      '/api/v1/branches': () => {
        if (!firstCall) return new Promise<Response>(() => {}); // the next call does not answer in time either
        firstCall = false;
        return new Promise<Response>((resolve) => (answerNames = resolve));
      },
    });

    expect((await service.listBookings())[0].branchAddress).toBeNull(); // the names are late
    answerNames(answer(200, BRANCHES));
    await new Promise((r) => setTimeout(r, 0));

    expect((await service.listBookings())[0].branchAddress).toBe('Riverside, Da Nang');
  });

  it('lets the names call run past the wait, and stops it only when the page goes', async () => {
    const { fetchMock, service } = setUp({
      '/api/v1/bookings': () => answer(200, [ROW]),
      '/api/v1/branches': () => new Promise<Response>(() => {}), // never answers
    });
    const page = new AbortController();

    await service.listBookings(page.signal);
    const names = call(fetchMock, '/api/v1/branches')?.signal;

    expect(names?.aborted).toBe(false); // a late answer can still fill the names for the next load
    page.abort();
    expect(names?.aborted).toBe(true);
  });

  it('keeps the names that loaded when a later call for them fails, so a property does not lose its name', async () => {
    let branchesUp = true;
    const { service } = setUp({
      '/api/v1/bookings': () => answer(200, [ROW]),
      '/api/v1/branches': () =>
        branchesUp ? answer(200, BRANCHES) : answer(503, { error: { code: 'TEMPORARILY_UNAVAILABLE', message: 'x', retryable: true } }),
    });
    expect((await service.listBookings())[0].branchAddress).toBe('Riverside, Da Nang');

    branchesUp = false;

    expect((await service.listBookings())[0].branchAddress).toBe('Riverside, Da Nang');
  });

  it('fails when the bookings cannot be read, so the page shows its error instead of an empty list', async () => {
    const { service } = setUp({
      '/api/v1/bookings': () => answer(503, { error: { code: 'TEMPORARILY_UNAVAILABLE', message: 'x', retryable: true } }),
      '/api/v1/branches': () => answer(200, BRANCHES),
    });

    const error = await service.listBookings().catch((e: unknown) => e);
    expect((error as HttpError).code).toBe('TEMPORARILY_UNAVAILABLE');
  });

  it('reads one booking by its id, without asking for the property names it does not show', async () => {
    const detail = { ...ROW, bookingId: 'a/b', moneyReturn: null };
    const { fetchMock, service } = setUp({ '/api/v1/bookings/a%2Fb': () => answer(200, detail) });

    await expect(service.getBooking('a/b')).resolves.toEqual(detail);
    expect(fetchMock).toHaveBeenCalledTimes(1);
    expect(call(fetchMock, '/api/v1/bookings/a%2Fb')?.method).toBe('GET');
  });

  it('keeps the code of a missing booking', async () => {
    const { service } = setUp({
      '/api/v1/bookings/bk-0': () => answer(404, { error: { code: 'BOOKING_NOT_FOUND', message: 'x', retryable: false } }),
      '/api/v1/branches': () => answer(200, BRANCHES),
    });

    const error = await service.getBooking('bk-0').catch((e: unknown) => e);
    expect(error).toBeInstanceOf(HttpError);
    expect((error as HttpError).code).toBe('BOOKING_NOT_FOUND');
  });

  it('approves through the booking endpoint and returns the new status', async () => {
    const change = { bookingId: 'a/b', bookingStatus: 'APPROVED', reservationVersion: 2 };
    const { fetchMock, service } = setUp({ '/api/v1/bookings/a%2Fb/approve': () => answer(200, change) });

    await expect(service.approve('a/b')).resolves.toEqual(change);
    expect(call(fetchMock, '/api/v1/bookings/a%2Fb/approve')?.method).toBe('POST');
  });

  it('keeps the code of a refusal', async () => {
    const { service } = setUp({
      '/api/v1/bookings/b/approve': () => answer(409, { error: { code: 'BOOKING_NOT_PENDING', message: 'x', retryable: false } }),
    });

    const error = await service.approve('b').catch((e: unknown) => e);
    expect(error).toBeInstanceOf(HttpError);
    expect((error as HttpError).code).toBe('BOOKING_NOT_PENDING');
  });

  it('cancels with the provider’s reason, which Booking saves and the guest does not see', async () => {
    const change = { bookingId: 'b', bookingStatus: 'CANCELLED_BY_PROVIDER', reservationVersion: 3 };
    const { fetchMock, service } = setUp({ '/api/v1/bookings/b/cancel': () => answer(200, change) });

    await expect(service.cancel('b', 'A pipe burst.')).resolves.toEqual(change);
    const request = call(fetchMock, '/api/v1/bookings/b/cancel');
    expect(request?.method).toBe('POST');
    expect(JSON.parse(String(request?.body))).toEqual({ reason: 'A pipe burst.' });
  });

  it('archives and unarchives, and keeps archivedAt: null so the answer is told from an approve', async () => {
    const archived = { bookingId: 'b', bookingStatus: 'COMPLETED', reservationVersion: 4, archivedAt: '2027-01-08T09:00:00Z' };
    const back = { ...archived, archivedAt: null };
    const { fetchMock, service } = setUp({
      '/api/v1/bookings/b/archive': () => answer(200, archived),
      '/api/v1/bookings/b/unarchive': () => answer(200, back),
    });

    await expect(service.archive('b')).resolves.toEqual(archived);
    await expect(service.unarchive('b')).resolves.toEqual(back);
    expect(call(fetchMock, '/api/v1/bookings/b/archive')?.method).toBe('POST');
    expect(call(fetchMock, '/api/v1/bookings/b/unarchive')?.method).toBe('POST');
  });
});
