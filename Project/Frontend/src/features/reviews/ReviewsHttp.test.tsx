// Both 2.7 screens over the HTTP service (M2-51d): the real HttpClient and createHttpRatingService, with a fake fetch
// in place of the Gateway. The other page tests inject the mock service; these check what actually goes over the wire
// (routes, cursor, sign-in token) and how the Gateway's answers and errors reach the screens.
// It lives at the feature root, not in ui/, because it wires services (eslint layer rules).
import { render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter, Route, Routes } from 'react-router';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { HttpClient } from '../../services/http/httpClient';
import { RatingServiceProvider } from './services/RatingServiceContext';
import { createHttpRatingService } from './services/ratingService';
import { MOCK_REVIEWS, emptySummary, mockSummary, olderMockReviews } from './services/ratingService.mock';
import type { ReviewItem } from './types';
import { AllReviewsPage } from './ui/AllReviewsPage';
import { ReviewsOverviewPage } from './ui/ReviewsOverviewPage';

type Reply = { status: number; body: unknown };

const ok = (body: unknown): Reply => ({ status: 200, body });
const unavailable: Reply = {
  status: 503,
  body: { error: { code: 'TEMPORARILY_UNAVAILABLE', message: 'Ratings are temporarily unavailable', retryable: true } },
};
const refused: Reply = {
  status: 502,
  body: { error: { code: 'PROVIDER_NOT_FOUND', message: 'The Customer Portal refused the request', retryable: false } },
};

/**
 * A fake Gateway. Each route answers with the replies queued for it, in order, and keeps answering with the last one.
 * Every request is recorded with its method, URL and Authorization header.
 */
function fakeGateway(routes: Record<'summary' | 'reviews', Reply[]>) {
  const calls: Array<{ method: string; url: string; auth: string | undefined }> = [];
  const left = { summary: [...routes.summary], reviews: [...routes.reviews] };
  const fetchMock = vi.fn((url: string, init?: RequestInit) => {
    const headers = (init?.headers ?? {}) as Record<string, string>;
    calls.push({ method: init?.method ?? 'GET', url, auth: headers.Authorization });
    const route = url.startsWith('/api/v1/ratings/summary') ? 'summary' : url.startsWith('/api/v1/ratings/reviews') ? 'reviews' : null;
    if (!route) return Promise.resolve(new Response('{}', { status: 404 }));
    const reply = left[route].length > 1 ? left[route].shift()! : left[route][0];
    return Promise.resolve(new Response(JSON.stringify(reply.body), { status: reply.status, headers: { 'Content-Type': 'application/json' } }));
  });
  vi.stubGlobal('fetch', fetchMock);
  return { calls, urls: () => calls.map((c) => c.url) };
}

function renderPages(start: '/reviews' | '/reviews/all') {
  const http = new HttpClient({ baseUrl: '', getAccessToken: async () => 'token-of-the-provider' });
  render(
    <MemoryRouter initialEntries={[start]}>
      <RatingServiceProvider service={createHttpRatingService(http)}>
        <Routes>
          <Route path="/reviews" element={<ReviewsOverviewPage />} />
          <Route path="/reviews/all" element={<AllReviewsPage />} />
        </Routes>
      </RatingServiceProvider>
    </MemoryRouter>,
  );
  return userEvent.setup();
}

/** CP-03 pages with opaque cursors, as CP would send them. */
const page = (items: ReviewItem[], nextCursor: string | null) => ok({ items, nextCursor });
const REVIEWS = [...MOCK_REVIEWS, ...olderMockReviews(21)];
const CURSOR_2 = 'eyJhZnRlciI6InJldi0xMCJ9/+=';
const CURSOR_3 = 'eyJhZnRlciI6InJldi0yMCJ9/+=';

const rows = () => within(screen.getByRole('list', { name: 'Reviews, newest first' })).getAllByRole('article');
const reviewIds = () => rows().map((row) => row.getAttribute('aria-label'));

afterEach(() => vi.unstubAllGlobals());

describe('Reviews over HTTP', () => {
  it('reads the scores and the latest reviews from the Gateway, signed in, and shows CP’s figures', async () => {
    const gateway = fakeGateway({ summary: [ok(mockSummary())], reviews: [page(MOCK_REVIEWS, CURSOR_2)] });
    renderPages('/reviews');

    expect(await screen.findByText('4.6')).toBeTruthy();
    expect(screen.getByText('out of 5 · 212 reviews')).toBeTruthy();
    expect(await screen.findByRole('link', { name: 'See all 212 reviews' })).toBeTruthy();
    expect(await screen.findByRole('heading', { name: MOCK_REVIEWS[0].customerName })).toBeTruthy();

    expect(gateway.urls().sort()).toEqual(['/api/v1/ratings/reviews?limit=2', '/api/v1/ratings/summary']);
    expect(gateway.calls.every((c) => c.method === 'GET' && c.auth === 'Bearer token-of-the-provider')).toBe(true);
  });

  it('shows zero ratings as "No reviews yet", with no error', async () => {
    fakeGateway({ summary: [ok(emptySummary())], reviews: [page([], null)] });
    renderPages('/reviews');
    expect(await screen.findByRole('heading', { name: 'No reviews yet' })).toBeTruthy();
    expect(screen.queryByRole('alert')).toBeNull();
  });

  it('shows a 503 from the Gateway as "We couldn’t get your scores", never as zero ratings, and Try again asks again', async () => {
    const gateway = fakeGateway({ summary: [unavailable, ok(mockSummary())], reviews: [page(MOCK_REVIEWS, CURSOR_2)] });
    const user = renderPages('/reviews');

    const alert = await screen.findByRole('alert');
    expect(within(alert).getByRole('heading', { name: 'We couldn’t get your scores' })).toBeTruthy();
    expect(alert.textContent).toContain('Your scores didn’t arrive in time');
    expect(screen.queryByText('No reviews yet')).toBeNull();
    expect(screen.queryByText(/^0(\.0)?$/)).toBeNull();

    await user.click(within(alert).getByRole('button', { name: 'Try again' }));
    expect(await screen.findByText('4.6')).toBeTruthy();
    expect(gateway.urls().filter((u) => u === '/api/v1/ratings/summary')).toHaveLength(2);
  });

  it('says CP turned the request down when the Gateway passes on CP’s 502', async () => {
    fakeGateway({ summary: [refused], reviews: [page([], null)] });
    renderPages('/reviews');
    const alert = await screen.findByRole('alert');
    expect(alert.textContent).toContain('The Customer Portal turned the request down.');
    expect(screen.queryByText('No reviews yet')).toBeNull();
  });

  it('pages through All reviews with CP’s cursor sent back unchanged, and stops when CP sends none', async () => {
    const gateway = fakeGateway({
      summary: [ok(mockSummary())],
      reviews: [page(REVIEWS.slice(0, 10), CURSOR_2), page(REVIEWS.slice(10, 20), CURSOR_3), page(REVIEWS.slice(20), null)],
    });
    const user = renderPages('/reviews/all');

    await screen.findByText('Showing 1–10 of 212');
    await user.click(screen.getByRole('button', { name: 'Next page' }));
    await screen.findByText('Showing 1–20 of 212');
    await user.click(screen.getByRole('button', { name: 'Next page' }));
    expect(await screen.findByText('Showing all 24 reviews')).toBeTruthy();
    expect(screen.queryByRole('button', { name: 'Next page' })).toBeNull();

    expect(gateway.urls().filter((u) => u.startsWith('/api/v1/ratings/reviews'))).toEqual([
      '/api/v1/ratings/reviews?limit=10',
      `/api/v1/ratings/reviews?cursor=${encodeURIComponent(CURSOR_2)}&limit=10`,
      `/api/v1/ratings/reviews?cursor=${encodeURIComponent(CURSOR_3)}&limit=10`,
    ]);
    expect(gateway.calls.every((c) => c.method === 'GET' && c.auth === 'Bearer token-of-the-provider')).toBe(true);
  });

  it('keeps the loaded reviews when the next page gets a 503, and Try again asks for the same cursor', async () => {
    const gateway = fakeGateway({
      summary: [ok(mockSummary())],
      reviews: [page(REVIEWS.slice(0, 10), CURSOR_2), unavailable, page(REVIEWS.slice(10, 20), CURSOR_3)],
    });
    const user = renderPages('/reviews/all');

    await screen.findByText('Showing 1–10 of 212');
    const firstPage = reviewIds();
    await user.click(screen.getByRole('button', { name: 'Next page' }));

    expect((await screen.findByRole('alert')).textContent).toBe('We couldn’t load more reviews. They didn’t arrive in time.');
    expect(reviewIds()).toEqual(firstPage);

    await user.click(screen.getByRole('button', { name: 'Try again' }));
    await screen.findByText('Showing 1–20 of 212');
    expect(new Set(reviewIds()).size).toBe(20);
    expect(gateway.urls().filter((u) => u.includes('cursor='))).toEqual([
      `/api/v1/ratings/reviews?cursor=${encodeURIComponent(CURSOR_2)}&limit=10`,
      `/api/v1/ratings/reviews?cursor=${encodeURIComponent(CURSOR_2)}&limit=10`,
    ]);
  });

  it('shows a failed first page of All reviews as an error, not as "No reviews yet"', async () => {
    fakeGateway({ summary: [ok(mockSummary())], reviews: [unavailable] });
    renderPages('/reviews/all');
    expect(await screen.findByRole('heading', { name: 'We couldn’t get your reviews' })).toBeTruthy();
    expect(screen.queryByRole('heading', { name: 'No reviews yet' })).toBeNull();
  });
});
