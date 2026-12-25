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

/**
 * A full CP-02 reply: all three topics, each with answers for the three star groups (SRS 2.7), including a group
 * nobody fell into yet (every answer at 0 guests and 0%).
 */
export function fullSummary(providerId = MOCK_PROVIDER_ID): RatingSummary {
  const option = (topic: string, id: string, label: string, starGroup: string, count: number, percentage: number) => ({
    optionId: `${topic}_${id}`, label, starGroup, count, percentage,
  });
  return {
    providerId,
    overall: { average: 4.6, count: 212 },
    subcategories: {
      SERVICE: {
        average: 4.7,
        count: 212,
        presetOptions: [
          option('SERVICE', 'QUICK', 'Staff sorted things out quickly', '4-5', 124, 64),
          option('SERVICE', 'EASY_CHECKIN', 'Check-in was easy', '4-5', 80, 41),
          option('SERVICE', 'SLOW_DESK', 'The front desk was slow', '3', 4, 40),
          option('SERVICE', 'NO_HELP', 'Nobody helped with luggage', '3', 3, 30),
          option('SERVICE', 'IGNORED', 'Requests were ignored', '1-2', 2, 25),
          option('SERVICE', 'RUDE', 'Staff were rude', '1-2', 1, 12.5),
        ],
      },
      FRIENDLINESS: {
        average: 4.8,
        count: 212,
        presetOptions: [
          option('FRIENDLINESS', 'WELCOMING', 'Everyone was welcoming', '4-5', 150, 75),
          option('FRIENDLINESS', 'LOCAL_TIPS', 'Staff shared local tips', '4-5', 90, 45),
          option('FRIENDLINESS', 'DISTANT', 'Staff seemed distant', '3', 2, 50),
          option('FRIENDLINESS', 'BUSY', 'Staff were too busy to talk', '3', 1, 25),
          option('FRIENDLINESS', 'UNFRIENDLY', 'Staff were unfriendly', '1-2', 0, 0),
          option('FRIENDLINESS', 'IMPATIENT', 'Staff were impatient', '1-2', 0, 0),
        ],
      },
      ROOM: {
        average: 4.4,
        count: 212,
        presetOptions: [
          option('ROOM', 'CLEAN', 'The room was spotless', '4-5', 110, 60),
          option('ROOM', 'VIEW', 'Great view', '4-5', 70, 38.5),
          option('ROOM', 'SMALL', 'Smaller than the photos', '3', 6, 50),
          option('ROOM', 'NOISY', 'Noisy at night', '3', 5, 41.7),
          option('ROOM', 'DIRTY', 'The room was not clean', '1-2', 3, 60),
          option('ROOM', 'BROKEN', 'Something was broken', '1-2', 1, 20),
        ],
      },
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

/**
 * Older reviews after MOCK_REVIEWS, so "All reviews" has pages to step through in mock mode (Figma "2.7 All reviews"
 * names first). One a day going back from 9 Jan 2027.
 */
export function olderMockReviews(count = 21): ReviewItem[] {
  const guests: Array<[string, number, string | null]> = [
    ['Thao', 5, 'Big window over the river and a proper desk. Breakfast was simple but fresh.'],
    ['Khanh', 3, 'Friendly staff, but the twin room faces the car park and the shower pressure is weak.'],
    ['Quynh', 4, 'Good value for the location. The lift was slow at checkout time.'],
    ['Hieu', 5, null],
    ['Lan', 4, 'Quiet floor and a comfortable bed. The minibar was not restocked.'],
    ['Tuan', 2, 'Our room was not ready until 4 pm and nobody told us.'],
    ['Ngoc', 5, 'Lovely terrace and very kind night staff.'],
  ];
  const first = Date.UTC(2027, 0, 9, 12);
  return Array.from({ length: count }, (_, i) => {
    const [name, overall, comment] = guests[i % guests.length];
    return {
      reviewId: `rev-old-${i + 1}`,
      customerName: name,
      overall,
      comment,
      createdAt: new Date(first - i * 24 * 60 * 60 * 1000).toISOString().replace('.000Z', 'Z'),
    };
  });
}

export interface MockRatingServiceOptions {
  latencyMs?: number;
  /** No ratings yet, as in "2.7 No reviews yet". */
  empty?: boolean;
  /** Fail every call: 'unavailable' is the 503 after the D1 resends, 'refused' is CP's 502. */
  fail?: 'unavailable' | 'refused';
  /** Older reviews after MOCK_REVIEWS, for paging in "All reviews". Default 21 (24 in all). */
  olderReviews?: number;
}

export function createMockRatingService({ latencyMs = 300, empty = false, fail, olderReviews = 21 }: MockRatingServiceOptions = {}): RatingService {
  const reviews = empty ? [] : [...MOCK_REVIEWS, ...olderMockReviews(olderReviews)];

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
