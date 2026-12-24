// Headless data hook for "All reviews" (SRS 2.7, M2-51c): every active review, newest first, a page at a time with
// CP's own cursor (CP-03 through rating-service). The review count in the header comes from the scores (CP-02); the
// list does not wait for it and still shows when the scores fail.
//
// Pages are added under the ones already shown ("Next page"). A row is never shown twice: rows are kept by reviewId,
// so retrying a page that failed half way, or CP repeating a review across pages, cannot duplicate it.
//
// Stale replies: every request belongs to one provider and one attempt. Changing the provider, pressing Try again on
// the first page or leaving the page aborts the requests in flight, and their answers are dropped.
import { useCallback, useEffect, useRef, useState } from 'react';
import { useRatingService } from '../services/RatingServiceContext';
import type { RatingService } from '../services/ratingService';
import type { ReviewItem } from '../types';
import { failureOf, type Failure } from './useReviewsOverview';

/** Reviews asked for per page. */
export const ALL_REVIEWS_PAGE_SIZE = 10;

/** The page after the first: loading it, the answer failed, or nothing pending. */
export type MoreReviews = { status: 'idle' } | { status: 'loading' } | ({ status: 'error' } & Failure);

export type AllReviewsState =
  | { status: 'loading' }
  | ({ status: 'error' } & Failure)
  /** CP answered: no reviews at all. Never shown for a failure. */
  | { status: 'empty' }
  | {
      status: 'ready';
      items: ReviewItem[];
      /** CP-02's review count, or null while it loads or when it failed. */
      total: number | null;
      /** CP sent a cursor for another page. */
      hasMore: boolean;
      more: MoreReviews;
      /** How many rows the latest page added, so the page can move focus to the first new one. */
      added: number;
      /** Pages loaded after the first. Goes up once per answered "Next page", even when it added no rows. */
      loads: number;
    };

export type AllReviews = AllReviewsState & {
  /** Loads the first page again ("Try again" when it failed). */
  retry: () => void;
  /** Loads the next page, or the same page again after it failed. Does nothing while a page is loading. */
  loadMore: () => void;
};

export interface UseAllReviewsOptions {
  /** The signed-in provider, when the app knows it. A change drops whatever the previous provider's requests answer. */
  providerId?: string | null;
  pageSize?: number;
}

interface ListState {
  first: ({ status: 'error' } & Failure) | { status: 'done' };
  items: ReviewItem[];
  nextCursor: string | null;
  more: MoreReviews;
  added: number;
  loads: number;
}

/** An answer, with the service and run (provider, page size, attempt) it belongs to. */
interface Tagged<T> {
  service: RatingService;
  key: string;
  value: T;
}

/** Adds a page under the rows already shown, skipping any review already there. */
function append(items: ReviewItem[], page: ReviewItem[]): ReviewItem[] {
  const shown = new Set(items.map((item) => item.reviewId));
  const fresh = page.filter((item) => !shown.has(item.reviewId) && shown.add(item.reviewId));
  return fresh.length === 0 ? items : [...items, ...fresh];
}

export function useAllReviews({ providerId = null, pageSize = ALL_REVIEWS_PAGE_SIZE }: UseAllReviewsOptions = {}): AllReviews {
  const service = useRatingService();
  const [attempt, setAttempt] = useState(0);
  const key = `${providerId ?? ''}|${pageSize}|${attempt}`;
  const [list, setList] = useState<Tagged<ListState> | null>(null);
  const [total, setTotal] = useState<Tagged<number> | null>(null);
  // The current run, for "Next page": its abort signal, CP's cursor and whether a page is on its way.
  const run = useRef<{ service: RatingService; key: string; ctrl: AbortController; cursor: string | null; busy: boolean } | null>(null);

  useEffect(() => {
    const ctrl = new AbortController();
    const current = { service, key, ctrl, cursor: null as string | null, busy: false };
    run.current = current;

    service.listReviews({ limit: pageSize }, ctrl.signal).then(
      (page) => {
        if (ctrl.signal.aborted) return;
        current.cursor = page.nextCursor;
        const value: ListState = { first: { status: 'done' }, items: append([], page.items), nextCursor: page.nextCursor, more: { status: 'idle' }, added: 0, loads: 0 };
        setList({ service, key, value });
      },
      (e: unknown) => {
        if (ctrl.signal.aborted) return;
        const value: ListState = { first: { status: 'error', ...failureOf(e) }, items: [], nextCursor: null, more: { status: 'idle' }, added: 0, loads: 0 };
        setList({ service, key, value });
      },
    );
    // Only for "212 reviews" in the header: a failure here leaves the count out and nothing else.
    service.getSummary(ctrl.signal).then(
      (summary) => {
        if (ctrl.signal.aborted) return;
        if (providerId === null || summary.providerId === providerId) setTotal({ service, key, value: summary.overall.count });
      },
      () => undefined,
    );
    return () => ctrl.abort();
    // The key names the provider, page size and attempt.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [service, key]);

  const retry = useCallback(() => setAttempt((n) => n + 1), []);

  const loadMore = useCallback(() => {
    const current = run.current;
    if (!current || current.cursor === null || current.busy || current.ctrl.signal.aborted) return;
    const { ctrl, cursor } = current;
    const mine = (tagged: Tagged<ListState> | null) => tagged?.service === current.service && tagged.key === current.key;
    current.busy = true;
    setList((s) => (s && mine(s) ? { ...s, value: { ...s.value, more: { status: 'loading' } } } : s));
    current.service.listReviews({ cursor, limit: pageSize }, ctrl.signal).then(
      (page) => {
        if (ctrl.signal.aborted) return;
        current.busy = false;
        current.cursor = page.nextCursor;
        setList((s) => {
          if (!s || !mine(s)) return s;
          const items = append(s.value.items, page.items);
          const added = items.length - s.value.items.length;
          return { ...s, value: { ...s.value, items, nextCursor: page.nextCursor, more: { status: 'idle' }, added, loads: s.value.loads + 1 } };
        });
      },
      (e: unknown) => {
        if (ctrl.signal.aborted) return;
        current.busy = false;
        // The cursor stays the same, so Try again asks for the same page.
        setList((s) => (s && mine(s) ? { ...s, value: { ...s.value, more: { status: 'error', ...failureOf(e) } } } : s));
      },
    );
  }, [pageSize]);

  // Answers for an older provider, page size or attempt are not shown: the current ones are still loading.
  const current = list?.service === service && list.key === key ? list.value : null;
  const count = total?.service === service && total.key === key ? total.value : null;

  let state: AllReviewsState;
  if (current === null) state = { status: 'loading' };
  else if (current.first.status === 'error') state = { status: 'error', reason: current.first.reason, retryable: current.first.retryable };
  else if (current.items.length === 0 && current.nextCursor === null) state = { status: 'empty' };
  else state = { status: 'ready', items: current.items, total: count, hasMore: current.nextCursor !== null, more: current.more, added: current.added, loads: current.loads };
  return { ...state, retry, loadMore };
}
