// Headless data hook for the Reviews page (SRS 2.7, M2-39b): the provider's scores (CP-02) and newest reviews (CP-03),
// through the RatingService. It shows CP's figures as they came and never works a figure out from the reviews.
//
// The scores decide the page: they show as soon as they arrive, "no ratings yet" comes from them alone, and a failed
// review list only marks that part as failed (rating-service caches the scores but not the list, so the list can fail
// while the scores load).
//
// Stale replies: every request belongs to one provider and one attempt. Changing the provider (or pressing Try again)
// aborts the requests in flight, and a reply is only shown while its provider and attempt are still the current
// ones, so a slow answer for the previous provider can never replace the active provider's page.
import { useCallback, useEffect, useState } from 'react';
import { useRatingService } from '../services/RatingServiceContext';
import { RatingError, type RatingService } from '../services/ratingService';
import type { RatingSummary, ReviewItem } from '../types';

/** Newest reviews shown on the overview (Figma "2.7 Reviews"); the full list is "All reviews" (M2-51c). */
export const LATEST_COUNT = 2;

/**
 * Why a request failed, so the page can say who to blame:
 * - unavailable: 503 TEMPORARILY_UNAVAILABLE. Either rating-service could not get CP's answer after the resends, or the
 *   Gateway could not reach rating-service (its ServiceUnavailableHandler sends the same status and code). The two
 *   cannot be told apart, so the page's words for it must hold for both;
 * - refused: the Customer Portal turned the request down (502 with CP's code);
 * - other: anything else (401, 400, a 500, a network failure, a reply for another provider).
 */
export type FailureReason = 'unavailable' | 'refused' | 'other';

export interface Failure {
  reason: FailureReason;
  /** Whether trying again may help (rating-service's retryable flag; true for a network failure). */
  retryable: boolean;
}

export type LatestReviews =
  | { status: 'loading' }
  | ({ status: 'error' } & Failure)
  | { status: 'ready'; items: ReviewItem[] };

export type ReviewsOverviewState =
  | { status: 'loading' }
  | ({ status: 'error' } & Failure)
  /** CP answered: no ratings yet (count 0, average null). Never shown for a failure. */
  | { status: 'empty' }
  | { status: 'ready'; summary: RatingSummary; latest: LatestReviews };

export interface UseReviewsOverviewOptions {
  /** The signed-in provider, when the app knows it. A change drops whatever the previous provider's requests answer. */
  providerId?: string | null;
  /** How many of the newest reviews to fetch. */
  latestCount?: number;
}

export type ReviewsOverview = ReviewsOverviewState & {
  /** Loads everything again ("Try again" on the page). */
  retry: () => void;
  /** Loads only the newest reviews again; the scores stay on screen. */
  retryLatest: () => void;
};

export function failureOf(e: unknown): Failure {
  if (!(e instanceof RatingError)) return { reason: 'other', retryable: true }; // a network failure
  if (e.status === 503 && e.code === 'TEMPORARILY_UNAVAILABLE') return { reason: 'unavailable', retryable: e.retryable };
  if (e.status === 502) return { reason: 'refused', retryable: e.retryable };
  return { reason: 'other', retryable: e.retryable };
}

type Outcome<T> = { ok: true; value: T } | { ok: false; failure: Failure };

/** The last answer for one kind of request, with the service, provider and attempt it belongs to. */
interface Answer<T> {
  service: RatingService;
  key: string;
  outcome: Outcome<T>;
}

/** Runs the request whenever the service or the key changes, and keeps only the answer of the current ones. */
function useKeyedRequest<T>(
  service: RatingService,
  key: string,
  request: (service: RatingService, signal: AbortSignal) => Promise<T>,
): Outcome<T> | null {
  const [answer, setAnswer] = useState<Answer<T> | null>(null);

  useEffect(() => {
    const ctrl = new AbortController();
    request(service, ctrl.signal).then(
      (value) => {
        if (!ctrl.signal.aborted) setAnswer({ service, key, outcome: { ok: true, value } });
      },
      (e: unknown) => {
        if (!ctrl.signal.aborted) setAnswer({ service, key, outcome: { ok: false, failure: failureOf(e) } });
      },
    );
    return () => ctrl.abort();
    // The key names everything else the request depends on; the request function itself is new on every render.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [service, key]);

  // An answer for an older provider or attempt is not shown: the current one is still loading.
  return answer?.service === service && answer.key === key ? answer.outcome : null;
}

export function useReviewsOverview({ providerId = null, latestCount = LATEST_COUNT }: UseReviewsOverviewOptions = {}): ReviewsOverview {
  const service = useRatingService();
  const [attempt, setAttempt] = useState(0);
  const [latestAttempt, setLatestAttempt] = useState(0);

  const base = `${providerId ?? ''}|${attempt}`;
  const summary = useKeyedRequest(service, base, (s, signal) => s.getSummary(signal));
  const latest = useKeyedRequest(service, `${base}|${latestCount}|${latestAttempt}`, (s, signal) =>
    s.listReviews({ limit: latestCount }, signal),
  );

  const retry = useCallback(() => setAttempt((n) => n + 1), []);
  const retryLatest = useCallback(() => setLatestAttempt((n) => n + 1), []);

  let state: ReviewsOverviewState;
  if (summary === null) {
    state = { status: 'loading' };
  } else if (!summary.ok) {
    state = { status: 'error', ...summary.failure };
  } else if (providerId !== null && summary.value.providerId !== providerId) {
    // Never show another provider's figures, whatever the cause.
    state = { status: 'error', reason: 'other', retryable: true };
  } else if (summary.value.overall.count === 0) {
    state = { status: 'empty' };
  } else {
    let latestState: LatestReviews;
    if (latest === null) latestState = { status: 'loading' };
    else if (latest.ok) latestState = { status: 'ready', items: latest.value.items.slice(0, latestCount) };
    else latestState = { status: 'error', ...latest.failure };
    state = { status: 'ready', summary: summary.value, latest: latestState };
  }
  return { ...state, retry, retryLatest };
}
