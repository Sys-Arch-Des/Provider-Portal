import { afterEach, describe, expect, it, vi } from 'vitest';
import { HttpClient } from '../../../services/http/httpClient';
import { createHttpRoomService } from './roomService';

afterEach(() => vi.unstubAllGlobals());

describe('createHttpRoomService', () => {
  it('calls the M2-04 endpoints through HttpClient', async () => {
    const fetchMock = vi.fn(async () => new Response('[]', { status: 200 }));
    vi.stubGlobal('fetch', fetchMock);
    const service = createHttpRoomService(new HttpClient({ baseUrl: '' }));

    expect(await service.listBranches()).toEqual([]);
    expect(await service.listRooms('b-1')).toEqual([]);
    expect(fetchMock.mock.calls.map((c: unknown[]) => c[0])).toEqual([
      '/api/v1/branches',
      '/api/v1/branches/b-1/rooms',
    ]);
  });

  it('creates a property with POST and reads the cities', async () => {
    const fetchMock = vi.fn(async () => new Response('{}', { status: 200 }));
    vi.stubGlobal('fetch', fetchMock);
    const service = createHttpRoomService(new HttpClient({ baseUrl: '' }));

    await service.createBranch({ name: 'Lotus', addressLine: 'Tran Phu Street', cityCode: 'da-nang' });
    await service.listCities();

    const [createUrl, createInit] = fetchMock.mock.calls[0] as unknown as [string, RequestInit];
    expect(createUrl).toBe('/api/v1/branches');
    expect(createInit.method).toBe('POST');
    expect(JSON.parse(createInit.body as string)).toEqual({ name: 'Lotus', addressLine: 'Tran Phu Street', cityCode: 'da-nang' });
    expect((fetchMock.mock.calls[1] as unknown as [string])[0]).toBe('/api/v1/cities');
  });

  it('creates a room in its property with POST', async () => {
    const fetchMock = vi.fn(async () => new Response('{}', { status: 200 }));
    vi.stubGlobal('fetch', fetchMock);
    const service = createHttpRoomService(new HttpClient({ baseUrl: '' }));

    await service.createRoom('b 1', {
      name: 'Garden Double', roomType: 'DOUBLE_BED', maxGuests: 2, quantity: 4, pricePerNightMinor: 900000,
      bookable: true, amenities: [],
    });

    const [url, init] = fetchMock.mock.calls[0] as unknown as [string, RequestInit];
    expect(url).toBe('/api/v1/branches/b%201/rooms');
    expect(init.method).toBe('POST');
    expect(JSON.parse(init.body as string)).toMatchObject({ name: 'Garden Double', pricePerNightMinor: 900000 });
  });

  it('updates a room with PUT and the edited version as If-Match', async () => {
    const fetchMock = vi.fn(async () => new Response('{}', { status: 200 }));
    vi.stubGlobal('fetch', fetchMock);
    const service = createHttpRoomService(new HttpClient({ baseUrl: '' }));

    await service.updateRoom('r 1', 7, {
      name: 'Garden Double', roomType: 'DOUBLE_BED', maxGuests: 2, quantity: 4, pricePerNightMinor: 900000,
      bookable: false, amenities: [],
    });

    const [url, init] = fetchMock.mock.calls[0] as unknown as [string, RequestInit];
    expect(url).toBe('/api/v1/rooms/r%201');
    expect(init.method).toBe('PUT');
    expect((init.headers as Record<string, string>)['If-Match']).toBe('7');
    expect(JSON.parse(init.body as string)).toMatchObject({ bookable: false, amenities: [] });
  });

  it('archives a room with POST', async () => {
    const fetchMock = vi.fn(async () => new Response('{}', { status: 200 }));
    vi.stubGlobal('fetch', fetchMock);

    await createHttpRoomService(new HttpClient({ baseUrl: '' })).archiveRoom('r 1');

    const [url, init] = fetchMock.mock.calls[0] as unknown as [string, RequestInit];
    expect([init.method, url]).toEqual(['POST', '/api/v1/rooms/r%201/archive']);
  });

  it('reads archived rooms', async () => {
    const fetchMock = vi.fn(async () => new Response('[]', { status: 200 }));
    vi.stubGlobal('fetch', fetchMock);
    const service = createHttpRoomService(new HttpClient({ baseUrl: '' }));

    expect(await service.listArchivedRooms('b-1')).toEqual([]);
    await service.getArchivedRoom('r-1');
    expect(fetchMock.mock.calls.map((c: unknown[]) => c[0])).toEqual([
      '/api/v1/branches/b-1/rooms/archived',
      '/api/v1/rooms/archived/r-1',
    ]);
  });

  it('reads the next nights from Booking Service', async () => {
    const free = { booked: 0, newRequests: 0 };
    const fetchMock = vi.fn(async () => new Response(JSON.stringify({
      from: '2027-01-10',
      rooms: [{ roomId: 'r-1', nights: [{ booked: 2, newRequests: 1 }, { booked: 0, newRequests: 1 }, free] }],
    }), { status: 200 }));
    vi.stubGlobal('fetch', fetchMock);

    const occupancy = await createHttpRoomService(new HttpClient({ baseUrl: '' })).getOccupancy('b 1');

    expect((fetchMock.mock.calls[0] as unknown as [string])[0]).toBe('/api/v1/bookings/nights?branchId=b%201');
    expect(occupancy).toEqual({
      from: '2027-01-10',
      nightsByRoom: { 'r-1': ['BOOKED', 'NEW_REQUEST', 'FREE'] },
      tonightByRoom: { 'r-1': { booked: 2, newRequests: 1 } },
    });
  });

  it('has no nights for a branch that Booking Service does not know', async () => {
    vi.stubGlobal('fetch', vi.fn(async () => new Response('{"from":null,"rooms":[]}', { status: 200 })));
    expect(await createHttpRoomService(new HttpClient({ baseUrl: '' })).getOccupancy('b-1')).toBeNull();
  });

  it('uploads a photo as multipart and removes one with DELETE', async () => {
    const fetchMock = vi.fn(async () => new Response('{}', { status: 200 }));
    vi.stubGlobal('fetch', fetchMock);
    const service = createHttpRoomService(new HttpClient({ baseUrl: '' }));
    const file = new File(['jpeg'], 'bed.jpg', { type: 'image/jpeg' });

    await service.uploadRoomImage('r-1', file);
    await service.removeRoomImage('r-1', 'i-1');

    const [uploadUrl, uploadInit] = fetchMock.mock.calls[0] as unknown as [string, RequestInit];
    expect(uploadUrl).toBe('/api/v1/rooms/r-1/images');
    expect(uploadInit.method).toBe('POST');
    expect((uploadInit.body as FormData).get('file')).toBe(file);
    // The browser sets the multipart boundary itself.
    expect((uploadInit.headers as Record<string, string>)['Content-Type']).toBeUndefined();
    const [removeUrl, removeInit] = fetchMock.mock.calls[1] as unknown as [string, RequestInit];
    expect(removeUrl).toBe('/api/v1/rooms/r-1/images/i-1');
    expect(removeInit.method).toBe('DELETE');
  });
});
