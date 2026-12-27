// Service layer (FE-L04): all backend communication for 2.7 Ratings. Hooks depend on the RatingService interface
// only, so the mock and the HTTP version are interchangeable.
import { HttpError, type HttpClient } from '../../../services/http/httpClient';
import type { RatingSummary, ReviewPage } from '../types';

export interface RatingService {
  /** The signed-in provider's scores, as CP sent them (the Gateway picks the provider from the sign-in). */
  getSummary(signal?: AbortSignal): Promise<RatingSummary>;
  /** One page of the provider's active reviews, newest first. Leave cursor out for the first page. */
  listReviews(page: { cursor?: string; limit?: number }, signal?: AbortSignal): Promise<ReviewPage>;
}

/**
 * A failed call. retryable is rating-service's flag: true for 503 TEMPORARILY_UNAVAILABLE (CP did not answer after
 * the resends), false when CP refused the request (502 with CP's code) or the request itself was wrong.
 */
export class RatingError extends Error {
  readonly code: string;
  readonly status: number | null;
  readonly retryable: boolean;

  constructor(code: string, message: string, status: number | null = null, retryable = status === null || status >= 500) {
    super(message);
    this.name = 'RatingError';
    this.code = code;
    this.status = status;
    this.retryable = retryable;
  }
}

function toRatingError(e: unknown): unknown {
  if (!(e instanceof HttpError)) return e;
  return new RatingError(e.code, e.message, e.status, e.retryable);
}

async function call<T>(request: Promise<T>): Promise<T> {
  try {
    return await request;
  } catch (e) {
    throw toRatingError(e);
  }
}

const RATINGS = '/api/v1/ratings';

export function createHttpRatingService(http: HttpClient): RatingService {
  return {
    getSummary: (signal) => call(http.get<RatingSummary>(`${RATINGS}/summary`, { signal })),
    listReviews({ cursor, limit }, signal) {
      const query = new URLSearchParams();
      if (cursor !== undefined) query.set('cursor', cursor);
      if (limit !== undefined) query.set('limit', String(limit));
      const qs = query.toString();
      return call(http.get<ReviewPage>(`${RATINGS}/reviews${qs ? `?${qs}` : ''}`, { signal }));
    },
  };
}
