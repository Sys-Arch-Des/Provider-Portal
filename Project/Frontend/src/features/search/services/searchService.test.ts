import { afterEach, describe, expect, it, vi } from 'vitest';
import { HttpClient } from '../../../services/http/httpClient';
import type { SearchCriteria } from '../types';
import { createHttpSearchService } from './searchService';

const CRITERIA: SearchCriteria = {
  country: 'VN', city: 'da-nang', checkIn: '2027-01-10', checkOut: '2027-01-12', adults: 2, children: 1, rooms: 1, q: '', categories: [], amenities: [],
};
const STAY = 'country=VN&city=da-nang&checkIn=2027-01-10&checkOut=2027-01-12&adults=2&children=1&rooms=1';

function serviceWith(status: number, body: unknown) {
  const fetchMock = vi.fn<(url: string, init?: RequestInit) => Promise<Response>>(() =>
    Promise.resolve(new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } })),
  );
  vi.stubGlobal('fetch', fetchMock);
  return { service: createHttpSearchService(new HttpClient({ baseUrl: '' })), url: () => fetchMock.mock.calls[0][0], options: () => fetchMock.mock.calls.map((call) => call[1]) };
}

afterEach(() => vi.unstubAllGlobals());

describe('createHttpSearchService', () => {
  it('searches without a keyword, filters or cursor when there are none', async () => {
    const page = { items: [], nextCursor: null };
    const { service, url } = serviceWith(200, page);
    await expect(service.searchProviders(CRITERIA)).resolves.toEqual(page);
    expect(url()).toBe(`/api/v1/search/providers?${STAY}`);
  });

  it('sends the keyword, the filters and the cursor', async () => {
    const { service, url } = serviceWith(200, { items: [], nextCursor: null });
    await service.searchProviders({ ...CRITERIA, q: 'Đà & Nẵng', categories: ['HOTEL', 'RESORT'], amenities: ['FREE_WIFI', 'KITCHEN'] }, 'a b/=');
    expect(url().startsWith(`/api/v1/search/providers?${STAY}&`)).toBe(true);
    const query = new URL(url(), 'http://localhost').searchParams;
    expect(query.get('q')).toBe('Đà & Nẵng');
    expect(query.get('categories')).toBe('HOTEL,RESORT');
    expect(query.get('amenities')).toBe('FREE_WIFI,KITCHEN');
    expect(query.get('cursor')).toBe('a b/=');
  });

  it('takes the rooms out of the PP-02 reply', async () => {
    const { service, url } = serviceWith(200, { provider: { providerId: 'p-1' }, rooms: [{ roomId: 'r-1' }] });
    await expect(service.listRooms('p/1', CRITERIA)).resolves.toEqual([{ roomId: 'r-1' }]);
    expect(url()).toBe(`/api/v1/search/providers/p%2F1/rooms?${STAY}`);
  });

  it('asks for a room with its dates only', async () => {
    const { service, url } = serviceWith(200, { roomId: 'r-1' });
    await expect(service.getRoom('r/1', CRITERIA)).resolves.toEqual({ roomId: 'r-1' });
    expect(url()).toBe('/api/v1/search/rooms/r%2F1?checkIn=2027-01-10&checkOut=2027-01-12');
  });

  it('stops the request when the page no longer needs the answer', async () => {
    const { service, options } = serviceWith(200, { items: [], rooms: [] });
    const { signal } = new AbortController();
    await service.searchProviders(CRITERIA, undefined, signal);
    await service.listRooms('p-1', CRITERIA, signal);
    await service.getRoom('r-1', CRITERIA, signal);
    expect(options().map((o) => o?.signal === signal)).toEqual([true, true, true]);
  });

  it('passes the error code on, so the page can tell an unknown room from a search that is down', async () => {
    const unknown = serviceWith(404, { error: { code: 'ROOM_NOT_FOUND', message: 'Room not found', retryable: false } });
    await expect(unknown.service.getRoom('r-1', CRITERIA)).rejects.toMatchObject({ code: 'ROOM_NOT_FOUND', status: 404 });
    const down = serviceWith(503, { error: { code: 'TEMPORARILY_UNAVAILABLE', message: 'Search is temporarily unavailable', retryable: true } });
    await expect(down.service.searchProviders(CRITERIA)).rejects.toMatchObject({ code: 'TEMPORARILY_UNAVAILABLE', status: 503 });
  });
});
