// Page test for 2.7 Reviews. It lives at the feature root, not in ui/, because it wires a mock service and ui/ may
// not import services/ (eslint layer rules).
import { render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router';
import { describe, expect, it } from 'vitest';
import { RatingServiceProvider } from './services/RatingServiceContext';
import { RatingError, type RatingService } from './services/ratingService';
import { createMockRatingService, mockSummary, type MockRatingServiceOptions } from './services/ratingService.mock';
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

    const ticks = screen.getByRole('region', { name: 'What guests ticked about service' });
    expect(within(ticks).getByText('Guests who gave 4–5 stars')).toBeTruthy();
    expect(within(ticks).getAllByRole('listitem').map((row) => row.textContent)).toEqual([
      '“Staff sorted things out quickly” · 64%',
      '“Check-in was easy” · 41%',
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
    expect(room.textContent).toContain('“Noisy at night” · 33.3%');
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
    expect(alert.textContent).toContain('We asked again automatically 3 times');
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
});
