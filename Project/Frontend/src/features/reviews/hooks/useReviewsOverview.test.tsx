import type { ReactNode } from 'react';
import { act, renderHook, waitFor } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { RatingServiceProvider } from '../services/RatingServiceContext';
import { RatingError, type RatingService } from '../services/ratingService';
import { MOCK_REVIEWS, createMockRatingService, emptySummary, mockSummary } from '../services/ratingService.mock';
import type { RatingSummary, ReviewPage } from '../types';
import { LATEST_COUNT, useReviewsOverview, type UseReviewsOverviewOptions } from './useReviewsOverview';

const unavailable = () => new RatingError('TEMPORARILY_UNAVAILABLE', 'Ratings are temporarily unavailable', 503, true);
const refused = () => new RatingError('PROVIDER_NOT_FOUND', 'Refused', 502, false);

function renderOverview(service: RatingService, initial: UseReviewsOverviewOptions = {}) {
  const wrapper = ({ children }: { children: ReactNode }) => <RatingServiceProvider service={service}>{children}</RatingServiceProvider>;
  return renderHook((options: UseReviewsOverviewOptions) => useReviewsOverview(options), { wrapper, initialProps: initial });
}

/** A fake service whose replies the test sends, one call at a time. */
function heldService() {
  const summaries: { resolve: (s: RatingSummary) => void; reject: (e: unknown) => void }[] = [];
  const service: RatingService = {
    getSummary: () => new Promise((resolve, reject) => summaries.push({ resolve, reject })),
    listReviews: (): Promise<ReviewPage> => Promise.resolve({ items: MOCK_REVIEWS.slice(0, LATEST_COUNT), nextCursor: '2' }),
  };
  return { service, summaries };
}

describe('useReviewsOverview', () => {
  it('starts loading, then shows CP’s figures unchanged and the newest reviews', async () => {
    const service = createMockRatingService({ latencyMs: 0 });
    const listReviews = vi.spyOn(service, 'listReviews');
    const { result } = renderOverview(service);
    expect(result.current.status).toBe('loading');

    await waitFor(() => expect(result.current.status).toBe('ready'));
    if (result.current.status !== 'ready') throw new Error('not ready');
    expect(result.current.summary).toEqual(mockSummary());
    expect(result.current.latest.map((r) => r.reviewId)).toEqual(['rev-mai', 'rev-duc']);
    expect(listReviews).toHaveBeenCalledWith({ limit: LATEST_COUNT }, expect.any(AbortSignal));
  });

  it('shows empty when CP has no ratings yet', async () => {
    const { result } = renderOverview(createMockRatingService({ latencyMs: 0, empty: true }));
    await waitFor(() => expect(result.current.status).toBe('empty'));
  });

  it('shows empty from the summary alone, even if the review page fails', async () => {
    const service: RatingService = {
      getSummary: () => Promise.resolve(emptySummary()),
      listReviews: () => Promise.reject(unavailable()),
    };
    const { result } = renderOverview(service);
    await waitFor(() => expect(result.current.status).toBe('empty'));
  });

  it('shows a retryable error when CP does not answer, never "no reviews"', async () => {
    const { result } = renderOverview(createMockRatingService({ latencyMs: 0, fail: 'unavailable' }));
    await waitFor(() => expect(result.current).toMatchObject({ status: 'error', retryable: true }));
  });

  it('shows a non-retryable error when CP refuses the request', async () => {
    const { result } = renderOverview(createMockRatingService({ latencyMs: 0, fail: 'refused' }));
    await waitFor(() => expect(result.current).toMatchObject({ status: 'error', retryable: false }));
  });

  it('shows an error when the scores load but the newest reviews do not', async () => {
    const service: RatingService = {
      getSummary: () => Promise.resolve(mockSummary()),
      listReviews: () => Promise.reject(unavailable()),
    };
    const { result } = renderOverview(service);
    await waitFor(() => expect(result.current).toMatchObject({ status: 'error', retryable: true }));
  });

  it('counts a network failure as retryable', async () => {
    const service: RatingService = {
      getSummary: () => Promise.reject(new TypeError('Failed to fetch')),
      listReviews: () => Promise.reject(new TypeError('Failed to fetch')),
    };
    const { result } = renderOverview(service);
    await waitFor(() => expect(result.current).toMatchObject({ status: 'error', retryable: true }));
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
    await waitFor(() => expect(result.current.status).toBe('ready'));
  });

  it('keeps showing the error after a retry that fails again', async () => {
    const getSummary = vi.fn(() => Promise.reject(refused()));
    const { result } = renderOverview({ getSummary, listReviews: () => Promise.resolve({ items: [], nextCursor: null }) });
    await waitFor(() => expect(result.current.status).toBe('error'));
    act(() => result.current.retry());
    await waitFor(() => expect(getSummary).toHaveBeenCalledTimes(2));
    await waitFor(() => expect(result.current).toMatchObject({ status: 'error', retryable: false }));
  });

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
    await waitFor(() => expect(result.current.status).toBe('ready'));
    if (result.current.status !== 'ready') throw new Error('not ready');
    expect(result.current.summary.providerId).toBe('provider-b');
    expect(result.current.summary.overall).toEqual({ average: 3.9, count: 8 });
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
      getSummary: (signal) => (signal && signals.push(signal), new Promise<RatingSummary>(() => {})),
      listReviews: () => new Promise<ReviewPage>(() => {}),
    };
    const { rerender } = renderOverview(service, { providerId: 'provider-a' });
    await waitFor(() => expect(signals).toHaveLength(1));
    rerender({ providerId: 'provider-b' });
    await waitFor(() => expect(signals).toHaveLength(2));
    expect(signals[0].aborted).toBe(true);
    expect(signals[1].aborted).toBe(false);
  });

  it('never shows figures that belong to another provider', async () => {
    const service = createMockRatingService({ latencyMs: 0 }); // answers for "lotus-riverside"
    const { result } = renderOverview(service, { providerId: 'provider-b' });
    await waitFor(() => expect(result.current).toMatchObject({ status: 'error', retryable: true }));
  });
});
