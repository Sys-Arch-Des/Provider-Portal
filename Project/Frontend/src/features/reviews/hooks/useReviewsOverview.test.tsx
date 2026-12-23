import type { ReactNode } from 'react';
import { act, renderHook, waitFor } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { RatingServiceProvider } from '../services/RatingServiceContext';
import { RatingError, type RatingService } from '../services/ratingService';
import { MOCK_REVIEWS, createMockRatingService, emptySummary, mockSummary } from '../services/ratingService.mock';
import type { RatingSummary, ReviewPage } from '../types';
import { LATEST_COUNT, failureOf, useReviewsOverview, type UseReviewsOverviewOptions } from './useReviewsOverview';

const unavailable = () => new RatingError('TEMPORARILY_UNAVAILABLE', 'Ratings are temporarily unavailable', 503, true);
const refused = () => new RatingError('REVIEW_TOO_LARGE', 'Refused', 502, false);
const firstPage = (): ReviewPage => ({ items: MOCK_REVIEWS.slice(0, LATEST_COUNT), nextCursor: '2' });
const never = <T,>() => new Promise<T>(() => {});

function renderOverview(service: RatingService, initial: UseReviewsOverviewOptions = {}) {
  const wrapper = ({ children }: { children: ReactNode }) => <RatingServiceProvider service={service}>{children}</RatingServiceProvider>;
  return renderHook((options: UseReviewsOverviewOptions) => useReviewsOverview(options), { wrapper, initialProps: initial });
}

interface Held<T> {
  resolve: (value: T) => void;
  reject: (e: unknown) => void;
}

/** A fake service whose replies the test sends, one call at a time. */
function heldService() {
  const summaries: Held<RatingSummary>[] = [];
  const pages: Held<ReviewPage>[] = [];
  const service: RatingService = {
    getSummary: () => new Promise((resolve, reject) => summaries.push({ resolve, reject })),
    listReviews: () => new Promise((resolve, reject) => pages.push({ resolve, reject })),
  };
  return { service, summaries, pages };
}

function readyState(result: { current: ReturnType<typeof useReviewsOverview> }) {
  if (result.current.status !== 'ready') throw new Error(`not ready: ${result.current.status}`);
  return result.current;
}

describe('useReviewsOverview', () => {
  it('starts loading, then shows CP’s figures unchanged and the newest reviews', async () => {
    const service = createMockRatingService({ latencyMs: 0 });
    const listReviews = vi.spyOn(service, 'listReviews');
    const { result } = renderOverview(service);
    expect(result.current.status).toBe('loading');

    await waitFor(() => expect(readyState(result).latest.status).toBe('ready'));
    const { summary, latest } = readyState(result);
    expect(summary).toEqual(mockSummary());
    expect(latest.status === 'ready' && latest.items.map((r) => r.reviewId)).toEqual(['rev-mai', 'rev-duc']);
    expect(listReviews).toHaveBeenCalledWith({ limit: LATEST_COUNT }, expect.any(AbortSignal));
  });

  it('shows the scores as soon as they arrive, with the newest reviews still loading', async () => {
    const { service, summaries, pages } = heldService();
    const { result } = renderOverview(service);
    await waitFor(() => expect(summaries).toHaveLength(1));

    await act(async () => summaries[0].resolve(mockSummary()));
    expect(readyState(result).latest).toEqual({ status: 'loading' });

    await act(async () => pages[0].resolve(firstPage()));
    expect(readyState(result).latest).toEqual({ status: 'ready', items: firstPage().items });
  });

  it('keeps the scores when only the review list fails, and marks the list as failed', async () => {
    const service: RatingService = {
      getSummary: () => Promise.resolve(mockSummary()),
      listReviews: () => Promise.reject(refused()), // CP refuses the list (REVIEW_TOO_LARGE, not retryable)
    };
    const { result } = renderOverview(service);
    await waitFor(() => expect(readyState(result).latest.status).toBe('error'));
    expect(readyState(result).summary).toEqual(mockSummary());
    expect(readyState(result).latest).toEqual({ status: 'error', reason: 'refused', retryable: false });
  });

  it('loads only the review list again on retryLatest; the scores stay on screen', async () => {
    let failList = true;
    const base = createMockRatingService({ latencyMs: 0 });
    const getSummary = vi.fn(base.getSummary);
    const service: RatingService = {
      getSummary,
      listReviews: (page, signal) => (failList ? Promise.reject(unavailable()) : base.listReviews(page, signal)),
    };
    const { result } = renderOverview(service);
    await waitFor(() => expect(readyState(result).latest.status).toBe('error'));

    failList = false;
    act(() => result.current.retryLatest());
    expect(readyState(result).latest.status).toBe('loading');
    await waitFor(() => expect(readyState(result).latest.status).toBe('ready'));
    expect(getSummary).toHaveBeenCalledTimes(1);
  });

  it('shows empty from the scores alone, without waiting for the review list', async () => {
    const service: RatingService = { getSummary: () => Promise.resolve(emptySummary()), listReviews: never };
    const { result } = renderOverview(service);
    await waitFor(() => expect(result.current.status).toBe('empty'));
  });

  it('shows empty when CP has no ratings yet', async () => {
    const { result } = renderOverview(createMockRatingService({ latencyMs: 0, empty: true }));
    await waitFor(() => expect(result.current.status).toBe('empty'));
  });

  it('shows the error state when the scores cannot be loaded, never "no reviews"', async () => {
    const { result } = renderOverview(createMockRatingService({ latencyMs: 0, fail: 'unavailable' }));
    await waitFor(() => expect(result.current).toMatchObject({ status: 'error', reason: 'unavailable', retryable: true }));
  });

  it('says the Customer Portal refused when CP refuses the scores', async () => {
    const { result } = renderOverview(createMockRatingService({ latencyMs: 0, fail: 'refused' }));
    await waitFor(() => expect(result.current).toMatchObject({ status: 'error', reason: 'refused', retryable: false }));
  });

  it('tries again: loading first, then the page once CP answers', async () => {
    let fail = true;
    const base = createMockRatingService({ latencyMs: 0 });
    const service: RatingService = {
      getSummary: (signal) => (fail ? Promise.reject(unavailable()) : base.getSummary(signal)),
      listReviews: base.listReviews,
    };
    const { result } = renderOverview(service);
    await waitFor(() => expect(result.current.status).toBe('error'));

    fail = false;
    act(() => result.current.retry());
    expect(result.current.status).toBe('loading');
    await waitFor(() => expect(readyState(result).latest.status).toBe('ready'));
  });

  it('keeps showing the error after a retry that fails again', async () => {
    const getSummary = vi.fn(() => Promise.reject(refused()));
    const { result } = renderOverview({ getSummary, listReviews: () => Promise.resolve({ items: [], nextCursor: null }) });
    await waitFor(() => expect(result.current.status).toBe('error'));
    act(() => result.current.retry());
    await waitFor(() => expect(getSummary).toHaveBeenCalledTimes(2));
    await waitFor(() => expect(result.current).toMatchObject({ status: 'error', reason: 'refused', retryable: false }));
  });
});

describe('failureOf', () => {
  it('tells the Customer Portal’s timeout and refusal apart from everything else', () => {
    expect(failureOf(unavailable())).toEqual({ reason: 'unavailable', retryable: true });
    expect(failureOf(refused())).toEqual({ reason: 'refused', retryable: false });
    // The Gateway's own 503 when rating-service is down has the same status and code: it cannot be told apart.
    expect(failureOf(new RatingError('TEMPORARILY_UNAVAILABLE', 'Service temporarily unavailable', 503, true))).toEqual({
      reason: 'unavailable',
      retryable: true,
    });
    // rating-service without the Gateway's provider header, a bad request, a server error
    expect(failureOf(new RatingError('UNAUTHORIZED', 'No provider', 401, false))).toEqual({ reason: 'other', retryable: false });
    expect(failureOf(new RatingError('VALIDATION_ERROR', 'Bad limit', 400, false))).toEqual({ reason: 'other', retryable: false });
    expect(failureOf(new RatingError('INTERNAL_ERROR', 'Boom', 500, true))).toEqual({ reason: 'other', retryable: true });
    expect(failureOf(new TypeError('Failed to fetch'))).toEqual({ reason: 'other', retryable: true });
  });
});

describe('useReviewsOverview and the active provider', () => {
  it('never lets a slow reply for the previous provider replace the active provider', async () => {
    const { service, summaries } = heldService();
    const { result, rerender } = renderOverview(service, { providerId: 'provider-a' });
    await waitFor(() => expect(summaries).toHaveLength(1));

    rerender({ providerId: 'provider-b' });
    expect(result.current.status).toBe('loading');
    await waitFor(() => expect(summaries).toHaveLength(2));

    // Provider A's answer arrives after the switch: dropped, B is still loading.
    await act(async () => summaries[0].resolve(mockSummary('provider-a')));
    expect(result.current.status).toBe('loading');

    await act(async () => summaries[1].resolve({ ...mockSummary('provider-b'), overall: { average: 3.9, count: 8 } }));
    expect(readyState(result).summary.providerId).toBe('provider-b');
    expect(readyState(result).summary.overall).toEqual({ average: 3.9, count: 8 });
  });

  it('keeps B’s page when A’s late answers arrive after B is already shown', async () => {
    const { service, summaries, pages } = heldService();
    const { result, rerender } = renderOverview(service, { providerId: 'provider-a' });
    await waitFor(() => expect(summaries).toHaveLength(1));
    rerender({ providerId: 'provider-b' });
    await waitFor(() => expect(summaries).toHaveLength(2));

    await act(async () => {
      summaries[1].resolve(mockSummary('provider-b'));
      pages[1].resolve({ items: [MOCK_REVIEWS[2]], nextCursor: null });
    });
    expect(readyState(result).latest).toEqual({ status: 'ready', items: [MOCK_REVIEWS[2]] });

    // A's replies come in last, as a success and as a failure: B's page stays as it is.
    await act(async () => {
      summaries[0].resolve(mockSummary('provider-a'));
      pages[0].reject(unavailable());
    });
    expect(readyState(result).summary.providerId).toBe('provider-b');
    expect(readyState(result).latest).toEqual({ status: 'ready', items: [MOCK_REVIEWS[2]] });
  });

  it('drops the previous provider’s failure too, so B never shows A’s error', async () => {
    const { service, summaries } = heldService();
    const { result, rerender } = renderOverview(service, { providerId: 'provider-a' });
    await waitFor(() => expect(summaries).toHaveLength(1));
    rerender({ providerId: 'provider-b' });
    await waitFor(() => expect(summaries).toHaveLength(2));

    await act(async () => summaries[0].reject(unavailable()));
    expect(result.current.status).toBe('loading');
  });

  it('aborts the previous provider’s requests when the provider changes', async () => {
    const signals: AbortSignal[] = [];
    const service: RatingService = {
      getSummary: (signal) => (signal && signals.push(signal), never<RatingSummary>()),
      listReviews: (_page, signal) => (signal && signals.push(signal), never<ReviewPage>()),
    };
    const { rerender } = renderOverview(service, { providerId: 'provider-a' });
    await waitFor(() => expect(signals).toHaveLength(2));
    rerender({ providerId: 'provider-b' });
    await waitFor(() => expect(signals).toHaveLength(4));
    expect(signals.slice(0, 2).every((s) => s.aborted)).toBe(true);
    expect(signals.slice(2).some((s) => s.aborted)).toBe(false);
  });

  it('never shows figures that belong to another provider', async () => {
    const service = createMockRatingService({ latencyMs: 0 }); // answers for "lotus-riverside"
    const { result } = renderOverview(service, { providerId: 'provider-b' });
    await waitFor(() => expect(result.current).toMatchObject({ status: 'error', reason: 'other', retryable: true }));
  });
});
