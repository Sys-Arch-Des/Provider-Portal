import { afterEach, describe, expect, it, vi } from 'vitest';
import { HttpClient } from '../../../services/http/httpClient';
import { PromotionError, createHttpPromotionService } from './promotionService';

afterEach(() => vi.unstubAllGlobals());

function stubFetch(handler: (url: string, init: RequestInit) => Response) {
  const fetchMock = vi.fn(async (url: string, init: RequestInit) => handler(url, init));
  vi.stubGlobal('fetch', fetchMock);
  return fetchMock;
}

const json = (body: unknown, status = 200) => new Response(JSON.stringify(body), { status });

describe('createHttpPromotionService', () => {
  it('calls the M2-14 discount endpoints with the documented bodies', async () => {
    const fetchMock = stubFetch((url) => (url.endsWith('/package') && url.includes('/rooms/r-2') ? new Response(null, { status: 204 }) : json({})));
    const service = createHttpPromotionService(new HttpClient({ baseUrl: '' }));

    await service.listPackages();
    await service.listRoomPolicies();
    await service.createPackage({ name: '10% off', discountPercent: 10 }, true);
    await service.updateDraft('p 1', { name: '12% off', discountPercent: 12.5 });
    await service.startPackage('p-1');
    await service.endPackage('p-1');
    await service.assignPackage('r-1', 'p-1');
    await service.unassignPackage('r-2');

    expect(fetchMock.mock.calls.map(([url, init]) => [init.method, url, init.body ?? null])).toEqual([
      ['GET', '/api/v1/discounts/packages', null],
      ['GET', '/api/v1/discounts/rooms', null],
      ['POST', '/api/v1/discounts/packages', '{"name":"10% off","discountPercent":10,"draft":true}'],
      ['PUT', '/api/v1/discounts/packages/p%201', '{"name":"12% off","discountPercent":12.5}'],
      ['POST', '/api/v1/discounts/packages/p-1/start', null],
      ['POST', '/api/v1/discounts/packages/p-1/end', null],
      ['PUT', '/api/v1/discounts/rooms/r-1/package', '{"packageId":"p-1"}'],
      ['DELETE', '/api/v1/discounts/rooms/r-2/package', null],
    ]);
  });

  it('reads the rooms of every property from room-service', async () => {
    stubFetch((url) =>
      url === '/api/v1/branches'
        ? json([{ branchId: 'b-1', name: 'Riverside' }, { branchId: 'b-2', name: 'Old Town' }])
        : json([{ roomId: url.includes('b-1') ? 'r-1' : 'r-2', name: url.includes('b-1') ? 'Deluxe Double' : 'Lantern Double' }]),
    );
    const service = createHttpPromotionService(new HttpClient({ baseUrl: '' }));

    expect(await service.listRooms()).toEqual([
      { roomId: 'r-1', name: 'Deluxe Double', propertyName: 'Riverside' },
      { roomId: 'r-2', name: 'Lantern Double', propertyName: 'Old Town' },
    ]);
  });

  it("unwraps discount-service's { error: { code, message } } body into a PromotionError", async () => {
    stubFetch(() => json({ error: { code: 'PACKAGE_NOT_DRAFT', message: 'Only a draft can be started', retryable: false } }, 409));
    const service = createHttpPromotionService(new HttpClient({ baseUrl: '' }));

    const error = await service.startPackage('p-1').catch((e: unknown) => e);
    expect(error).toBeInstanceOf(PromotionError);
    expect(error).toMatchObject({ code: 'PACKAGE_NOT_DRAFT', status: 409, message: 'Only a draft can be started' });
  });

  it('gives an HTTP code when the error body is not JSON', async () => {
    stubFetch(() => new Response('Bad gateway', { status: 502 }));
    const service = createHttpPromotionService(new HttpClient({ baseUrl: '' }));

    await expect(service.listPackages()).rejects.toMatchObject({ code: 'HTTP_502', status: 502 });
  });
});
