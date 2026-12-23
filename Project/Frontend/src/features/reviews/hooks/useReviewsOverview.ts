// Headless data hook for the Reviews page (SRS 2.7, M2-39b): the provider's scores (CP-02) and newest reviews (CP-03),
// through the RatingService. It shows CP's figures as they came and never works a figure out from the reviews.
//
// Stale replies: every load belongs to one provider and one attempt. Changing the provider (or pressing Try again)
// aborts the requests in flight, and a reply is only shown while its provider and attempt are still the current
// ones, so a slow answer for the previous provider can never replace the active provider's page.
import { useCallback, useEffect, useState } from 'react';
import { useRatingService } from '../services/RatingServiceContext';
import { RatingError, type RatingService } from '../services/ratingService';
import type { RatingSummary, ReviewItem } from '../types';

/** Newest reviews shown on the overview (Figma "2.7 Reviews"); the full list is "All reviews" (M2-51c). */
export const LATEST_COUNT = 2;

export type ReviewsOverviewState =
  | { status: 'loading' }
  /** retryable: CP did not answer in time (503), so trying again may work. false: CP refused the request (502). */
  | { status: 'error'; retryable: boolean }
  /** CP answered: no ratings yet (count 0, average null). Never shown for a failure. */
  | { status: 'empty' }
  | { status: 'ready'; summary: RatingSummary; latest: ReviewItem[] };

export interface UseReviewsOverviewOptions {
  /** The signed-in provider, when the app knows it. A change drops whatever the previous provider's requests answer. */
  providerId?: string | null;
  /** How many of the newest reviews to fetch. */
  latestCount?: number;
}

export type ReviewsOverview = ReviewsOverviewState & {
  /** Loads everything again ("Try again"). */
  retry: () => void;
};

function retryable(e: unknown): boolean {
  return e instanceof RatingError ? e.retryable : true; // a network failure: worth another try
}

async function load(
  service: RatingService,
  providerId: string | null,
  latestCount: number,
  signal: AbortSignal,
): Promise<ReviewsOverviewState> {
  const [summary, page] = await Promise.allSettled([
    service.getSummary(signal),
    service.listReviews({ limit: latestCount }, signal),
  ]);
  if (summary.status === 'rejected') throw summary.reason;
  // Never show another provider's figures, whatever the cause.
  if (providerId !== null && summary.value.providerId !== providerId) {
    throw new RatingError('WRONG_PROVIDER', 'The scores belong to another provider', null, true);
  }
  if (summary.value.overall.count === 0) return { status: 'empty' };
  if (page.status === 'rejected') throw page.reason;
  return { status: 'ready', summary: summary.value, latest: page.value.items.slice(0, latestCount) };
}

const keyOf = (providerId: string | null, attempt: number) => `${providerId ?? ''}#${attempt}`;

export function useReviewsOverview({ providerId = null, latestCount = LATEST_COUNT }: UseReviewsOverviewOptions = {}): ReviewsOverview {
  const service = useRatingService();
  const [attempt, setAttempt] = useState(0);
  // The last answer, with the provider and attempt it belongs to.
  const [loaded, setLoaded] = useState<{ key: string; state: ReviewsOverviewState } | null>(null);
  const key = keyOf(providerId, attempt);

  useEffect(() => {
    const ctrl = new AbortController();
    const requestKey = keyOf(providerId, attempt);
    load(service, providerId, latestCount, ctrl.signal).then(
      (state) => {
        if (!ctrl.signal.aborted) setLoaded({ key: requestKey, state });
      },
      (e: unknown) => {
        if (!ctrl.signal.aborted) setLoaded({ key: requestKey, state: { status: 'error', retryable: retryable(e) } });
      },
    );
    return () => ctrl.abort();
  }, [service, providerId, attempt, latestCount]);

  const retry = useCallback(() => setAttempt((n) => n + 1), []);

  // An answer for an older provider or attempt is not shown: the current one is still loading.
  const state: ReviewsOverviewState = loaded?.key === key ? loaded.state : { status: 'loading' };
  return { ...state, retry };
}
