// In-memory RatingService with the figures of the Figma frame "2.7 Reviews". Like rating-service, it hands the
// figures over as they are: nothing here is worked out from the reviews.
import type { RatingSummary, ReviewItem, ReviewPage } from '../types';
import { RatingError, type RatingService } from './ratingService';

const sleep = (ms: number) => new Promise<void>((r) => setTimeout(r, ms));

export const MOCK_PROVIDER_ID = 'lotus-riverside';

export function mockSummary(providerId = MOCK_PROVIDER_ID): RatingSummary {
  return {
    providerId,
    overall: { average: 4.6, count: 212 },
    subcategories: {
      SERVICE: {
        average: 4.7,
        count: 212,
        presetOptions: [
          { optionId: 'SERVICE_SORTED_QUICKLY', label: 'Staff sorted things out quickly', starGroup: '4-5', count: 124, percentage: 64 },
          { optionId: 'SERVICE_EASY_CHECKIN', label: 'Check-in was easy', starGroup: '4-5', count: 80, percentage: 41 },
        ],
      },
      FRIENDLINESS: { average: 4.8, count: 212, presetOptions: [] },
      ROOM: { average: 4.4, count: 212, presetOptions: [] },
    },
  };
}

export function emptySummary(providerId = MOCK_PROVIDER_ID): RatingSummary {
  const none = { average: null, count: 0, presetOptions: [] };
  return {
    providerId,
    overall: { average: null, count: 0 },
    subcategories: { SERVICE: none, FRIENDLINESS: none, ROOM: none },
  };
}

// Times are at midday UTC. Tests run with TZ=UTC (vite.config.ts), so they read "16 Jan 2027" there.
export const MOCK_REVIEWS: ReviewItem[] = [
  {
    reviewId: 'rev-mai',
    customerName: 'Mai',
    overall: 5,
    comment: 'The river room was quiet even on Saturday night, and the front desk let us check in two hours early with the kids.',
    createdAt: '2027-01-16T12:00:00Z',
  },
  {
    reviewId: 'rev-duc',
    customerName: 'Duc',
    overall: 4,
    comment: 'Clean and close to the river. The air-conditioning was loud the first night; they moved me without a fuss.',
    createdAt: '2027-01-15T12:00:00Z',
  },
  {
    reviewId: 'rev-linh',
    customerName: 'Linh',
    overall: 5,
    comment: 'Breakfast on the terrace was the best part.',
    createdAt: '2027-01-10T12:00:00Z',
  },
];

export interface MockRatingServiceOptions {
  latencyMs?: number;
  /** No ratings yet, as in "2.7 No reviews yet". */
  empty?: boolean;
  /** Fail every call: 'unavailable' is the 503 after the D1 resends, 'refused' is CP's 502. */
  fail?: 'unavailable' | 'refused';
}

export function createMockRatingService({ latencyMs = 300, empty = false, fail }: MockRatingServiceOptions = {}): RatingService {
  const reviews = empty ? [] : MOCK_REVIEWS;

  async function answer<T>(value: () => T): Promise<T> {
    await sleep(latencyMs);
    if (fail === 'unavailable') throw new RatingError('TEMPORARILY_UNAVAILABLE', 'Ratings are temporarily unavailable', 503, true);
    if (fail === 'refused') throw new RatingError('PROVIDER_NOT_FOUND', 'The Customer Portal refused the request', 502, false);
    return value();
  }

  return {
    getSummary: () => answer(() => (empty ? emptySummary() : mockSummary())),
    listReviews: ({ cursor, limit = 10 }) =>
      answer((): ReviewPage => {
        const start = cursor ? Number(cursor) : 0;
        const items = reviews.slice(start, start + limit);
        const next = start + limit;
        return { items: structuredClone(items), nextCursor: next < reviews.length ? String(next) : null };
      }),
  };
}
