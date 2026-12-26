import type { ReactNode } from 'react';
import { act, renderHook, waitFor } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import { RatingServiceProvider } from '../services/RatingServiceContext';
import type { RatingService } from '../services/ratingService';
import { mockSummary } from '../services/ratingService.mock';
import type { RatingSummary, ReviewItem, ReviewPage } from '../types';
import { useAllReviews, type UseAllReviewsOptions } from './useAllReviews';

interface Held<T> {
  resolve: (value: T) => void;
  signal?: AbortSignal;
}

/** A fake service whose replies the test sends, one call at a time. */
function heldService() {
  const summaries: Held<RatingSummary>[] = [];
  const pages: Held<ReviewPage>[] = [];
  const service: RatingService = {
    getSummary: (signal) => new Promise((resolve) => summaries.push({ resolve, signal })),
    listReviews: (_query, signal) => new Promise((resolve) => pages.push({ resolve, signal })),
  };
  return { service, summaries, pages };
}

function renderAll(service: RatingService, initial: UseAllReviewsOptions = {}) {
  const wrapper = ({ children }: { children: ReactNode }) => <RatingServiceProvider service={service}>{children}</RatingServiceProvider>;
  return renderHook((options: UseAllReviewsOptions) => useAllReviews(options), { wrapper, initialProps: initial });
}

const review = (id: string): ReviewItem => ({ reviewId: id, customerName: id, overall: 5, comment: null, createdAt: '2027-01-01T12:00:00Z' });

describe('useAllReviews', () => {
  it('drops a slow first page from before Try again', async () => {
    const { service, pages } = heldService();
    const { result } = renderAll(service);
    expect(result.current.status).toBe('loading');

    act(() => result.current.retry());
    await waitFor(() => expect(pages).toHaveLength(2));
    expect(pages[0].signal?.aborted).toBe(true);

    // The old answer arrives after the new request went out: it is not shown.
    act(() => pages[0].resolve({ items: [review('old')], nextCursor: null }));
    expect(result.current.status).toBe('loading');

    act(() => pages[1].resolve({ items: [review('new')], nextCursor: null }));
    await waitFor(() => expect(result.current.status).toBe('ready'));
    if (result.current.status !== 'ready') throw new Error('not ready');
    expect(result.current.items.map((r) => r.reviewId)).toEqual(['new']);
  });

  it('never shows another provider’s review count, and starts over when the provider changes', async () => {
    const { service, summaries, pages } = heldService();
    const { result, rerender } = renderAll(service, { providerId: 'p1' });

    act(() => summaries[0].resolve(mockSummary('someone-else')));
    act(() => pages[0].resolve({ items: [review('a')], nextCursor: 'c1' }));
    await waitFor(() => expect(result.current.status).toBe('ready'));
    if (result.current.status !== 'ready') throw new Error('not ready');
    expect(result.current.total).toBeNull();

    rerender({ providerId: 'p2' });
    expect(result.current.status).toBe('loading');
    expect(pages[0].signal?.aborted).toBe(true);
  });

  it('drops a late next page from the previous provider', async () => {
    const { service, pages } = heldService();
    const { result, rerender } = renderAll(service, { providerId: 'p1' });
    act(() => pages[0].resolve({ items: [review('a1')], nextCursor: 'c1' }));
    await waitFor(() => expect(result.current.status).toBe('ready'));

    act(() => result.current.loadMore());
    expect(pages).toHaveLength(2);
    const lateForA = pages[1];

    rerender({ providerId: 'p2' });
    expect(lateForA.signal?.aborted).toBe(true);
    act(() => pages[2].resolve({ items: [review('b1')], nextCursor: null }));
    await waitFor(() => expect(result.current.status).toBe('ready'));

    // Provider A's second page answers after B is shown: it is not added to B's list.
    await act(async () => lateForA.resolve({ items: [review('a2')], nextCursor: null }));
    if (result.current.status !== 'ready') throw new Error('not ready');
    expect(result.current.items.map((r) => r.reviewId)).toEqual(['b1']);
  });

  it('asks for the next page once when loadMore is called twice before it answers', async () => {
    const { service, pages } = heldService();
    const { result } = renderAll(service);
    act(() => pages[0].resolve({ items: [review('a')], nextCursor: 'c1' }));
    await waitFor(() => expect(result.current.status).toBe('ready'));

    act(() => {
      result.current.loadMore();
      result.current.loadMore();
    });
    expect(pages).toHaveLength(2);

    act(() => pages[1].resolve({ items: [review('b')], nextCursor: null }));
    await waitFor(() => {
      if (result.current.status !== 'ready') throw new Error('not ready');
      expect(result.current.items.map((r) => r.reviewId)).toEqual(['a', 'b']);
    });
  });

  it('aborts its requests when the page closes', () => {
    const { service, summaries, pages } = heldService();
    const { unmount } = renderAll(service);
    unmount();
    expect(pages[0].signal?.aborted).toBe(true);
    expect(summaries[0].signal?.aborted).toBe(true);
  });
});
