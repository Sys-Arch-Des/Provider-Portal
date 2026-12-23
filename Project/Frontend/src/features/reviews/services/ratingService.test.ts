import { afterEach, describe, expect, it, vi } from 'vitest';
import { HttpClient } from '../../../services/http/httpClient';
import { RatingError, createHttpRatingService } from './ratingService';
import { mockSummary } from './ratingService.mock';

function json(status: number, body: unknown) {
  return new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } });
}

function serviceWith(reply: Response) {
  const fetchMock = vi.fn<(url: string, init?: RequestInit) => Promise<Response>>(() => Promise.resolve(reply));
  vi.stubGlobal('fetch', fetchMock);
  return { service: createHttpRatingService(new HttpClient({ baseUrl: '' })), fetchMock };
}

afterEach(() => vi.unstubAllGlobals());

describe('createHttpRatingService', () => {
  it('reads the summary from the Gateway route and passes CP’s figures through', async () => {
    const { service, fetchMock } = serviceWith(json(200, mockSummary()));
    await expect(service.getSummary()).resolves.toEqual(mockSummary());
    expect(fetchMock.mock.calls[0][0]).toBe('/api/v1/ratings/summary');
  });

  it('asks for the first review page without a cursor, and sends the limit', async () => {
    const { service, fetchMock } = serviceWith(json(200, { items: [], nextCursor: null }));
    await service.listReviews({ limit: 2 });
    expect(fetchMock.mock.calls[0][0]).toBe('/api/v1/ratings/reviews?limit=2');
  });

  it('sends CP’s cursor back as it is', async () => {
    const { service, fetchMock } = serviceWith(json(200, { items: [], nextCursor: null }));
    await service.listReviews({ cursor: 'a b/=', limit: 10 });
    expect(fetchMock.mock.calls[0][0]).toBe('/api/v1/ratings/reviews?cursor=a+b%2F%3D&limit=10');
  });

  it('turns a 503 into a retryable RatingError', async () => {
    const { service } = serviceWith(
      json(503, { error: { code: 'TEMPORARILY_UNAVAILABLE', message: 'Ratings are temporarily unavailable', retryable: true } }),
    );
    const error = await service.getSummary().catch((e: unknown) => e);
    expect(error).toBeInstanceOf(RatingError);
    expect(error).toMatchObject({ code: 'TEMPORARILY_UNAVAILABLE', status: 503, retryable: true });
  });

  it('turns CP’s refusal (502, retryable false) into a non-retryable RatingError', async () => {
    const { service } = serviceWith(json(502, { code: 'PROVIDER_NOT_FOUND', message: 'Ratings were refused', retryable: false }));
    await expect(service.listReviews({})).rejects.toMatchObject({ code: 'PROVIDER_NOT_FOUND', status: 502, retryable: false });
  });
});
