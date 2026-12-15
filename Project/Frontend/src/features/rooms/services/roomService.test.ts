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
});
