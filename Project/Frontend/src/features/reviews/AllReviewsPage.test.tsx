// Page test for 2.7 All reviews (M2-51c). It lives at the feature root, not in ui/, because it wires a page source
// and ui/ may not import services/ (eslint layer rules). The page source is injected: each test hands the page its own
// CP-03 pages, so paging, the end of the list and retries are checked without a backend.
import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter, Route, Routes } from 'react-router';
import { describe, expect, it, vi } from 'vitest';
import { RatingServiceProvider } from './services/RatingServiceContext';
import { RatingError, type RatingService } from './services/ratingService';
import { createMockRatingService, mockSummary, type MockRatingServiceOptions } from './services/ratingService.mock';
import type { ReviewItem, ReviewPage } from './types';
import { AllReviewsPage } from './ui/AllReviewsPage';
import { ReviewsOverviewPage } from './ui/ReviewsOverviewPage';

function renderPages(service: RatingService, start = '/reviews/all') {
  render(
    <MemoryRouter initialEntries={[start]}>
      <RatingServiceProvider service={service}>
        <Routes>
          <Route path="/reviews" element={<ReviewsOverviewPage />} />
          <Route path="/reviews/all" element={<AllReviewsPage />} />
        </Routes>
      </RatingServiceProvider>
    </MemoryRouter>,
  );
  return userEvent.setup();
}

const mock = (options: MockRatingServiceOptions = {}) => createMockRatingService({ latencyMs: 0, ...options });

const rows = () => within(screen.getByRole('list', { name: 'Reviews, newest first' })).getAllByRole('article');
const names = () => rows().map((row) => within(row).getByRole('heading').textContent);

const review = (id: string, name: string): ReviewItem => ({
  reviewId: id,
  customerName: name,
  overall: 4,
  comment: `${name}'s comment`,
  createdAt: '2027-01-01T12:00:00Z',
});

describe('AllReviewsPage', () => {
  it('opens from "See all" on Reviews and goes back with "‹ Reviews"', async () => {
    const user = renderPages(mock(), '/reviews');

    await user.click(await screen.findByRole('link', { name: 'See all 212 reviews' }));
    expect(screen.getByRole('heading', { level: 1, name: 'All reviews' })).toBeTruthy();
    expect(await screen.findByText('212 reviews · newest first')).toBeTruthy();

    await user.click(screen.getByRole('link', { name: '‹ Reviews' }));
    expect(await screen.findByRole('heading', { level: 1, name: 'Reviews' })).toBeTruthy();
  });

  it('shows the first page of CP’s reviews, newest first, with name, date, comment and stars', async () => {
    renderPages(mock());

    await screen.findByText('Showing 1–10 of 212');
    expect(rows()).toHaveLength(10);
    const first = rows()[0];
    expect(within(first).getByRole('heading', { name: 'Mai' })).toBeTruthy();
    // CP may send the same name for many guests, so the label says which review it is.
    expect(first.getAttribute('aria-label')).toBe('Review by Mai, 5 out of 5, reviewed 16 Jan 2027');
    expect(first.textContent).toContain('Reviewed 16 Jan 2027');
    expect(first.textContent).toContain('the front desk let us check in two hours early');
    expect(first.textContent).toContain('5 / 5');
    expect(names().slice(0, 3)).toEqual(['Mai', 'Duc', 'Linh']);
  });

  it('keeps the filters the design shows, but only "All" is on: CP-03 cannot filter yet', async () => {
    renderPages(mock());
    await screen.findByText('Showing 1–10 of 212');

    const filters = screen.getByRole('group', { name: 'Filter reviews' });
    expect(within(filters).getByText('All').closest('.ui-chip')?.className).toContain('ui-chip--on');
    for (const label of ['5 stars', '3 stars or less', 'Mentions the room']) {
      expect((within(filters).getByRole('button', { name: label }) as HTMLButtonElement).disabled).toBe(true);
    }
  });

  it('adds the next page under the first with CP’s cursor and moves focus to the first new review', async () => {
    const service = mock();
    const listReviews = vi.spyOn(service, 'listReviews');
    const user = renderPages(service);
    await screen.findByText('Showing 1–10 of 212');

    await user.click(screen.getByRole('button', { name: 'Next page' }));
    await screen.findByText('Showing 1–20 of 212');
    expect(rows()).toHaveLength(20);
    expect(listReviews.mock.calls.map(([query]) => query)).toEqual([{ limit: 10 }, { cursor: '10', limit: 10 }]);
    expect(document.activeElement).toBe(rows()[10]);
  });

  it('stops at the end of the list: no "Next page" once CP sends no cursor', async () => {
    const user = renderPages(mock({ olderReviews: 9 })); // 12 reviews: a page of 10, then 2
    await screen.findByText('Showing 1–10 of 212');

    await user.click(screen.getByRole('button', { name: 'Next page' }));
    expect(await screen.findByText('Showing all 12 reviews')).toBeTruthy();
    expect(rows()).toHaveLength(12);
    expect(screen.queryByRole('button', { name: 'Next page' })).toBeNull();
  });

  it('shows one page without "Next page" when every review fits on it', async () => {
    renderPages(mock({ olderReviews: 0 }));
    expect(await screen.findByText('Showing all 3 reviews')).toBeTruthy();
    expect(names()).toEqual(['Mai', 'Duc', 'Linh']);
    expect(screen.queryByRole('button', { name: 'Next page' })).toBeNull();
  });

  it('keeps the rows when the next page fails, and Try again asks for the same page without duplicating rows', async () => {
    const pages: Array<ReviewPage | Error> = [
      { items: [review('a', 'An'), review('b', 'Binh')], nextCursor: 'c1' },
      new RatingError('TEMPORARILY_UNAVAILABLE', 'Ratings are temporarily unavailable', 503, true),
      // CP repeats Binh on the next page: it must still show once.
      { items: [review('b', 'Binh'), review('c', 'Chi')], nextCursor: null },
    ];
    const listReviews = vi.fn<RatingService['listReviews']>(() => {
      const next = pages.shift()!;
      return next instanceof Error ? Promise.reject(next) : Promise.resolve(next);
    });
    const user = renderPages({ ...mock(), listReviews });
    await screen.findByText('Showing 1–2 of 212');

    await user.click(screen.getByRole('button', { name: 'Next page' }));
    const alert = await screen.findByRole('alert');
    expect(alert.textContent).toBe('We couldn’t load more reviews. They didn’t arrive in time.');
    expect(names()).toEqual(['An', 'Binh']);
    // The same button, now "Try again", keeps focus.
    const again = screen.getByRole('button', { name: 'Try again' });
    expect(document.activeElement).toBe(again);

    await user.click(again);
    await screen.findByText('Showing all 3 reviews');
    expect(names()).toEqual(['An', 'Binh', 'Chi']);
    expect(listReviews.mock.calls.map(([query]) => query)).toEqual([
      { limit: 10 },
      { cursor: 'c1', limit: 10 },
      { cursor: 'c1', limit: 10 },
    ]);
  });

  it('asks for a page only once when "Next page" is pressed twice quickly', async () => {
    let answer: (page: ReviewPage) => void = () => undefined;
    const service = mock();
    const first = await service.listReviews({ limit: 10 });
    const listReviews = vi
      .fn<RatingService['listReviews']>()
      .mockResolvedValueOnce(first)
      .mockReturnValueOnce(new Promise<ReviewPage>((resolve) => (answer = resolve)));
    const user = renderPages({ ...service, listReviews });
    const next = await screen.findByRole('button', { name: 'Next page' });

    await user.dblClick(next);
    expect(listReviews).toHaveBeenCalledTimes(2);
    // The button stays where it was, so focus stays on it while the page loads.
    expect(next.textContent).toBe('Loading…');
    expect(next.getAttribute('aria-disabled')).toBe('true');
    expect(document.activeElement).toBe(next);
    expect(screen.getByRole('status').textContent).toBe('Loading more reviews…');
    answer({ items: [review('z', 'Zed')], nextCursor: null });
    await screen.findByText('Showing all 11 reviews');
    expect(screen.getByRole('status').textContent).toBe('1 more review loaded.');
  });

  it('shows the error and loads again with Try again when the first page fails', async () => {
    const base = mock();
    const listReviews = vi
      .fn<RatingService['listReviews']>()
      .mockRejectedValueOnce(new RatingError('PROVIDER_NOT_FOUND', 'The Customer Portal refused the request', 502, false))
      .mockImplementation(base.listReviews);
    const user = renderPages({ ...base, listReviews });

    const alert = await screen.findByRole('alert');
    expect(within(alert).getByRole('heading', { name: 'We couldn’t get your reviews' })).toBeTruthy();
    expect(alert.textContent).toContain('The Customer Portal turned the request down.');

    await user.click(within(alert).getByRole('button', { name: 'Try again' }));
    expect(await screen.findByText('Showing 1–10 of 212')).toBeTruthy();
  });

  it('says there are no reviews yet, with a way back, when CP has none', async () => {
    renderPages(mock({ empty: true }));
    expect(await screen.findByRole('heading', { name: 'No reviews yet' })).toBeTruthy();
    expect(screen.getByRole('link', { name: 'Back to Reviews' }).getAttribute('href')).toBe('/reviews');
  });

  it('still shows the list when the scores fail, without the review count', async () => {
    renderPages({
      ...mock(),
      getSummary: () => Promise.reject(new RatingError('TEMPORARILY_UNAVAILABLE', 'unavailable', 503, true)),
    });
    expect(await screen.findByText('Showing 1–10')).toBeTruthy();
    expect(screen.getByText('Newest first')).toBeTruthy();
    expect(rows()).toHaveLength(10);
  });

  it('shows the count from CP’s scores, as CP sent it', async () => {
    const summary = mockSummary();
    summary.overall.count = 1212;
    renderPages({ ...mock(), getSummary: () => Promise.resolve(summary) });
    expect(await screen.findByText('1,212 reviews · newest first')).toBeTruthy();
    await waitFor(() => expect(screen.getByText('Showing 1–10 of 1,212')).toBeTruthy());
  });

  it('leaves the total out once it no longer covers the rows shown (CP-02 may be cached while the list is not)', async () => {
    const summary = mockSummary();
    summary.overall.count = 8;
    const user = renderPages({ ...mock({ olderReviews: 9 }), getSummary: () => Promise.resolve(summary) });
    expect(await screen.findByText('Showing 1–10')).toBeTruthy();
    expect(screen.getByText('8 reviews · newest first')).toBeTruthy();

    await user.click(screen.getByRole('button', { name: 'Next page' }));
    expect(await screen.findByText('Showing all 12 reviews')).toBeTruthy();
  });

  it('keeps focus on "Next page" and says so when a page adds no new reviews', async () => {
    const pages: ReviewPage[] = [
      { items: [review('a', 'An'), review('b', 'Binh')], nextCursor: 'c1' },
      { items: [review('b', 'Binh')], nextCursor: 'c2' },
      { items: [review('a', 'An')], nextCursor: null },
    ];
    const listReviews = vi.fn<RatingService['listReviews']>(() => Promise.resolve(pages.shift()!));
    const user = renderPages({ ...mock(), listReviews });
    const next = await screen.findByRole('button', { name: 'Next page' });

    await user.click(next);
    await waitFor(() => expect(screen.getByRole('status').textContent).toBe('That page had no new reviews.'));
    expect(names()).toEqual(['An', 'Binh']);
    expect(document.activeElement).toBe(next);

    // The last page adds nothing either: the button goes, and focus moves to the count instead of the page body.
    await user.click(next);
    const count = await screen.findByText('Showing all 2 reviews');
    expect(document.activeElement).toBe(count);
  });

  it('opens with a loading line', () => {
    renderPages(mock({ latencyMs: 1000 }));
    expect(screen.getByRole('status').textContent).toBe('Loading your reviews…');
  });
});
