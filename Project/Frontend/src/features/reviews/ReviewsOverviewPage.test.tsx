// Page test for 2.7 Reviews. It lives at the feature root, not in ui/, because it wires a mock service and ui/ may
// not import services/ (eslint layer rules).
import { render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router';
import { describe, expect, it } from 'vitest';
import { RatingServiceProvider } from './services/RatingServiceContext';
import { RatingError, type RatingService } from './services/ratingService';
import { createMockRatingService, fullSummary, mockSummary, type MockRatingServiceOptions } from './services/ratingService.mock';
import type { PresetOption, ReviewPage } from './types';
import { ReviewsOverviewPage } from './ui/ReviewsOverviewPage';

function renderPage(options: MockRatingServiceOptions = {}, overrides: Partial<RatingService> = {}) {
  const service = { ...createMockRatingService({ latencyMs: 0, ...options }), ...overrides };
  render(
    <MemoryRouter>
      <RatingServiceProvider service={service}>
        <ReviewsOverviewPage />
      </RatingServiceProvider>
    </MemoryRouter>,
  );
  return userEvent.setup();
}

describe('ReviewsOverviewPage', () => {
  it('shows a loading line first', () => {
    renderPage({ latencyMs: 1000 });
    expect(screen.getByRole('heading', { level: 1, name: 'Reviews' })).toBeTruthy();
    expect(screen.getByRole('status').textContent).toBe('Loading your scores…');
  });

  it('shows the overall score, topic scores, preset feedback and latest reviews, as in the design', async () => {
    renderPage();
    expect(await screen.findByText('4.6')).toBeTruthy();
    expect(screen.getByText('out of 5 · 212 reviews')).toBeTruthy();

    const topics = within(screen.getByRole('list', { name: 'Scores by topic' })).getAllByRole('listitem');
    expect(topics.map((row) => row.textContent)).toEqual([
      'Service4.7 out of 5',
      'Friendliness4.8 out of 5',
      'Room4.4 out of 5',
    ]);
    // Bars are the score as a share of 5 stars: 4.7 -> 94 %.
    expect(topics.map((row) => (row.querySelector('.rv-bar__fill') as HTMLElement).style.width)).toEqual(['94%', '96%', '88%']);

    const ticks = screen.getByRole('region', { name: 'What guests ticked about service' });
    expect(within(ticks).getByRole('heading', { level: 3, name: 'Guests who gave 4–5 stars' })).toBeTruthy();
    // CP's share and CP's count on every answer.
    expect(within(ticks).getAllByRole('listitem').map((row) => row.textContent)).toEqual([
      '“Staff sorted things out quickly” · 64% · 124 guests',
      '“Check-in was easy” · 41% · 80 guests',
    ]);

    const latest = screen.getByRole('region', { name: 'Latest reviews' });
    const cards = within(latest).getAllByRole('article');
    expect(cards).toHaveLength(2);
    expect(within(cards[0]).getByRole('heading', { name: 'Mai' })).toBeTruthy();
    expect(cards[0].textContent).toContain('5 / 5');
    expect(cards[0].textContent).toContain('Reviewed 16 Jan 2027');
    expect(cards[0].textContent).toContain('the front desk let us check in two hours early');
    expect(within(cards[1]).getByRole('heading', { name: 'Duc' })).toBeTruthy();
  });

  it('shows CP’s figures as they came, without working any out', async () => {
    const summary = mockSummary();
    summary.overall = { average: 4.25, count: 1212 };
    summary.subcategories.ROOM = {
      average: 3.75,
      count: 12,
      presetOptions: [{ optionId: 'ROOM_NOISY', label: 'Noisy at night', starGroup: '1-2', count: 1, percentage: 33.3 }],
    };
    summary.subcategories.FRIENDLINESS = { average: null, count: 0, presetOptions: [] };
    renderPage({}, { getSummary: () => Promise.resolve(summary) });

    expect(await screen.findByText('4.25')).toBeTruthy();
    expect(screen.getByText('out of 5 · 1,212 reviews')).toBeTruthy();
    const topics = within(screen.getByRole('list', { name: 'Scores by topic' })).getAllByRole('listitem');
    expect(topics[1].textContent).toBe('Friendliness– out of 5');
    expect(topics[2].textContent).toBe('Room3.75 out of 5');

    const room = screen.getByRole('region', { name: 'What guests ticked about room' });
    expect(within(room).getByText('Guests who gave 1–2 stars')).toBeTruthy();
    expect(room.textContent).toContain('“Noisy at night” · 33.3% · 1 guest');
    // No star distribution: CP-02 does not send one, and the page does not make one up.
    expect(screen.queryByText('5 stars')).toBeNull();
  });

  it('shows "No reviews yet" when CP has no ratings, with a link to the bookings', async () => {
    renderPage({ empty: true });
    expect(await screen.findByRole('heading', { name: 'No reviews yet' })).toBeTruthy();
    expect(screen.getByText(/Guests can review you from the first day of a confirmed stay/)).toBeTruthy();
    expect(screen.getByRole('link', { name: 'See confirmed bookings' }).getAttribute('href')).toBe('/bookings');
    expect(screen.queryByRole('list', { name: 'Scores by topic' })).toBeNull();
  });

  it('shows "We couldn’t get your scores" when CP does not answer, and loads the page on Try again', async () => {
    let fail = true;
    const base = createMockRatingService({ latencyMs: 0 });
    const user = renderPage({}, {
      getSummary: (signal) =>
        fail ? Promise.reject(new RatingError('TEMPORARILY_UNAVAILABLE', 'down', 503, true)) : base.getSummary(signal),
    });

    const alert = await screen.findByRole('alert');
    expect(within(alert).getByRole('heading', { name: 'We couldn’t get your scores' })).toBeTruthy();
    // Worded so it is true for rating-service's 503 and for the Gateway's own 503 (same status and code).
    expect(alert.textContent).toContain('the Customer Portal or our ratings service isn’t answering right now');
    expect(alert.textContent).not.toContain('asked again');
    expect(screen.queryByText('No reviews yet')).toBeNull();

    fail = false;
    await user.click(within(alert).getByRole('button', { name: 'Try again' }));
    expect(await screen.findByText('4.6')).toBeTruthy();
    expect(screen.queryByRole('alert')).toBeNull();
  });

  it('says CP turned the request down when it refused, and still offers Try again', async () => {
    renderPage({ fail: 'refused' });
    const alert = await screen.findByRole('alert');
    expect(alert.textContent).toContain('The Customer Portal turned the request down.');
    expect(within(alert).getByRole('button', { name: 'Try again' })).toBeTruthy();
  });

  it('does not blame the Customer Portal for other failures', async () => {
    renderPage({}, { getSummary: () => Promise.reject(new RatingError('UNAUTHORIZED', 'No provider', 401, false)) });
    const alert = await screen.findByRole('alert');
    expect(alert.textContent).toContain('Something went wrong on our side. Try again.');
    expect(alert.textContent).not.toContain('Customer Portal');
  });

  it('shows one block per topic with every star group CP sent, and no 0% rows for a group where nobody ticked anything', async () => {
    renderPage({}, { getSummary: () => Promise.resolve(fullSummary()) });
    await screen.findByText('4.6');

    for (const topic of ['service', 'friendliness', 'room']) {
      const block = screen.getByRole('region', { name: `What guests ticked about ${topic}` });
      expect(within(block).getAllByRole('heading', { level: 3 }).map((h) => h.textContent)).toEqual([
        'Guests who gave 4–5 stars',
        'Guests who gave 3 stars',
        'Guests who gave 1–2 stars',
      ]);
    }
    const friendliness = screen.getByRole('region', { name: 'What guests ticked about friendliness' });
    expect(within(friendliness).getByText('No guests ticked these answers yet.')).toBeTruthy();
    expect(friendliness.textContent).not.toContain('· 0%');
    expect(friendliness.textContent).not.toContain('Staff were unfriendly');
    const room = screen.getByRole('region', { name: 'What guests ticked about room' });
    expect(room.textContent).toContain('“Noisy at night” · 41.7% · 5 guests');
  });

  it('does not claim nobody gave those stars when a rated topic has no ticked answers', async () => {
    // One guest gives Service 2 stars and ticks nothing (SRS 2.7 allows zero answers).
    const summary = mockSummary();
    summary.overall = { average: 2, count: 1 };
    summary.subcategories.SERVICE = {
      average: 2,
      count: 1,
      presetOptions: [
        { optionId: 'SERVICE_IGNORED', label: 'Requests were ignored', starGroup: '1-2', count: 0, percentage: 0 },
        { optionId: 'SERVICE_RUDE', label: 'Staff were rude', starGroup: '1-2', count: 0, percentage: 0 },
      ],
    };
    renderPage({}, { getSummary: () => Promise.resolve(summary) });

    const service = await screen.findByRole('region', { name: 'What guests ticked about service' });
    expect(within(service).getByRole('heading', { level: 3, name: 'Guests who gave 1–2 stars' })).toBeTruthy();
    expect(within(service).getByText('No guests ticked these answers yet.')).toBeTruthy();
    expect(service.textContent).not.toMatch(/No guests gave/);
    expect(service.textContent).not.toContain('· 0%');
  });

  it('still shows the answers when CP sends one without a star group', async () => {
    const summary = mockSummary();
    const loose = { optionId: 'SERVICE_LOOSE', label: 'Late check-out was free', count: 3, percentage: 2 } as unknown as PresetOption;
    summary.subcategories.SERVICE.presetOptions = [...summary.subcategories.SERVICE.presetOptions, loose];
    renderPage({}, { getSummary: () => Promise.resolve(summary) });

    const ticks = await screen.findByRole('region', { name: 'What guests ticked about service' });
    expect(within(ticks).getByRole('heading', { level: 3, name: 'All guests' })).toBeTruthy();
    expect(ticks.textContent).toContain('“Late check-out was free” · 2% · 3 guests');
  });

  it('keeps the scores when only the latest reviews fail, and loads them on Try again', async () => {
    let failList = true;
    const base = createMockRatingService({ latencyMs: 0 });
    const user = renderPage({}, {
      listReviews: (page, signal) =>
        failList ? Promise.reject(new RatingError('REVIEW_TOO_LARGE', 'Refused', 502, false)) : base.listReviews(page, signal),
    });

    expect(await screen.findByText('4.6')).toBeTruthy();
    const latest = screen.getByRole('region', { name: 'Latest reviews' });
    const alert = await within(latest).findByRole('alert');
    expect(alert.textContent).toContain('We couldn’t load the latest reviews. The Customer Portal turned the request down.');
    expect(screen.getByRole('list', { name: 'Scores by topic' })).toBeTruthy();

    failList = false;
    await user.click(within(alert).getByRole('button', { name: 'Try again' }));
    expect(await within(latest).findByRole('heading', { name: 'Mai' })).toBeTruthy();
    expect(within(latest).queryByRole('alert')).toBeNull();
  });

  it('shows the scores while the latest reviews are still loading', async () => {
    renderPage({}, { listReviews: () => new Promise<ReviewPage>(() => {}) });
    expect(await screen.findByText('4.6')).toBeTruthy();
    const latest = screen.getByRole('region', { name: 'Latest reviews' });
    expect(within(latest).getByRole('status').textContent).toBe('Loading the latest reviews…');
  });
});
