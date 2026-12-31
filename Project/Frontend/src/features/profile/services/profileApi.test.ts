import { afterEach, describe, expect, it, vi } from 'vitest';
import { HttpClient } from '../../../services/http/httpClient';
import { createHttpProfileApi } from './profileApi';

const image = (name: string, sortOrder: number) => ({ imageId: name, url: `/${name}.webp`, thumbUrl: '', sortOrder, altText: null });

const room = (amount: number, over: object = {}) => ({
  pricePerNight: { amount, currency: 'VND' }, bookable: true, availableUntil: null, amenities: [], images: [], ...over,
});

/** Answers each address with its JSON, and 503 for one that is not listed. */
function apiWith(answers: Record<string, unknown>) {
  vi.stubGlobal('fetch', vi.fn(async (url: string) =>
    url in answers ? new Response(JSON.stringify(answers[url]), { status: 200 }) : new Response('{}', { status: 503 })));
  return createHttpProfileApi(new HttpClient({ baseUrl: '' }));
}

const ROOMS_OF = (branch: string) => `/api/v1/branches/${branch}/rooms`;

afterEach(() => vi.unstubAllGlobals());

describe('the guest preview over HTTP', () => {
  it('takes the rating and the review count from Rating Service', async () => {
    const api = apiWith({ '/api/v1/ratings/summary': { providerId: 'p', overall: { average: 4.4, count: 13 }, subcategories: {} } });
    expect(await api.getGuestPreviewReviews()).toEqual({ rating: 4.4, reviewCount: 13 });
  });

  it('shows the lowest price, the facilities and the cover of all properties', async () => {
    const api = apiWith({
      '/api/v1/branches': [{ branchId: 'b-1' }, { branchId: 'b-2' }],
      [ROOMS_OF('b-1')]: [room(900_000, { amenities: ['KITCHEN'] })],
      [ROOMS_OF('b-2')]: [room(700_000, { amenities: ['FREE_WIFI', 'KITCHEN'], images: [image('lamp', 1), image('bed', 0)] })],
    });
    expect(await api.getGuestPreviewRooms()).toEqual({
      photoUrl: '/bed.webp', amenities: ['Free Wi-Fi', 'Kitchen'], fromPrice: { amount: 700_000, currency: 'VND' },
    });
  });

  it('leaves out rooms that guests cannot book, and never compares dong with dollars', async () => {
    const api = apiWith({
      '/api/v1/branches': [{ branchId: 'b-1' }],
      [ROOMS_OF('b-1')]: [
        room(100_000, { bookable: false }), room(200_000, { availableUntil: '2020-01-01' }), room(900_000),
        room(5_000, { pricePerNight: { amount: 5_000, currency: 'USD' } }),
      ],
    });
    expect((await api.getGuestPreviewRooms()).fromPrice).toEqual({ amount: 900_000, currency: 'VND' });
  });

  it('has no price and photo without rooms, and fails when one property cannot be read', async () => {
    expect(await apiWith({ '/api/v1/branches': [] }).getGuestPreviewRooms())
      .toEqual({ photoUrl: null, amenities: [], fromPrice: null });
    await expect(apiWith({ '/api/v1/branches': [{ branchId: 'b-1' }] }).getGuestPreviewRooms()).rejects.toThrow();
  });
});
