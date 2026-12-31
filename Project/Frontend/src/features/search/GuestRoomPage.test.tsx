import { act, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { RouterProvider, createMemoryRouter } from 'react-router';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { HttpError } from '../../services/http/httpClient';
import { RoomServiceProvider, createMockRoomService } from '../rooms';
import { GuestRoomPage, SearchServiceProvider, createMockSearchService, type SearchService } from '.';

const STAY = 'city=da-nang&checkIn=2027-01-18&checkOut=2027-01-21&adults=3&children=1&rooms=2';
const LOTUS = 'lotus-riverside-1';

function renderRoom(roomId: string, query = STAY, service: SearchService = createMockSearchService(0)) {
  const router = createMemoryRouter([{ path: '/guest-view/rooms/:roomId', element: <GuestRoomPage today="2026-12-24" /> }], {
    initialEntries: [`/guest-view/rooms/${roomId}?${query}`],
  });
  render(
    <RoomServiceProvider service={createMockRoomService(0)}>
      <SearchServiceProvider service={service}>
        <RouterProvider router={router} />
      </SearchServiceProvider>
    </RoomServiceProvider>,
  );
  return router;
}

describe('Room as guests see it', () => {
  afterEach(() => vi.unstubAllGlobals());

  it('shows the room for the searched dates and guests', async () => {
    const service = createMockSearchService(0);
    const getRoom = vi.spyOn(service, 'getRoom');
    renderRoom(LOTUS, STAY, service);

    expect(await screen.findByRole('heading', { name: 'Deluxe Double · Lotus Riverside Hotel' })).toBeTruthy();
    expect(getRoom.mock.calls[0][1]).toMatchObject({ checkIn: '2027-01-18', checkOut: '2027-01-21' });
    expect(screen.getByText(/Double bed · up to 2 guests · Hai Chau, Da Nang · 4\.6 from 212 reviews/)).toBeTruthy();
    expect(screen.getByText(/^River-facing room/)).toBeTruthy();
    expect(within(screen.getByRole('list', { name: 'Services' })).getAllByRole('listitem').map((l) => l.textContent)).toEqual([
      'Free Wi-Fi',
      'Private bathroom',
      'Air conditioning',
    ]);
    expect(screen.getAllByRole('img').map((i) => i.getAttribute('alt'))).toEqual([1, 2, 3].map((n) => `Deluxe Double, photo ${n} of 3`));
    for (const text of ['₫1,200,000', '18–21 Jan · 3 nights', '2 rooms · 3 adults, 1 child', '4 rooms left on these dates']) {
      expect(screen.getByText(text)).toBeTruthy();
    }
  });

  it('lets the keyboard reach the photos only on phones, where the row scrolls', async () => {
    let phone = false;
    let resized = () => {};
    const addEventListener = vi.fn((_: string, changed: () => void) => {
      resized = changed;
    });
    vi.stubGlobal('matchMedia', (query: string) => ({
      get matches() {
        return query === '(max-width: 767px)' && phone;
      },
      addEventListener,
      removeEventListener: () => {},
    }));
    renderRoom(LOTUS);

    const photos = await screen.findByRole('list', { name: 'Photos' });
    expect(photos.hasAttribute('tabindex')).toBe(false);
    // The page can show the photos a moment before it listens for a new size.
    await waitFor(() => expect(addEventListener).toHaveBeenCalled());
    phone = true;
    act(() => resized());
    expect(photos.tabIndex).toBe(0);
  });

  it('is a preview: nothing on it books', async () => {
    renderRoom(LOTUS);

    expect(await screen.findByText('Guests book this on RoomScanner')).toBeTruthy();
    expect(screen.getByText('Preview: this is how guests see the room')).toBeTruthy();
    expect(screen.queryByRole('button')).toBeNull();
  });

  it('works for a room without photos, words or reviews, and with no rooms left', async () => {
    const mock = createMockSearchService(0);
    renderRoom(LOTUS, STAY, {
      ...mock,
      getRoom: async (...args) => ({
        ...(await mock.getRoom(...args)), images: [], description: '', amenities: [], overallRating: null, ratingCount: 0, availableQuantity: 0,
      }),
    });

    expect(await screen.findByText('No photos yet')).toBeTruthy();
    expect(screen.getByText(/No reviews yet/)).toBeTruthy();
    expect(screen.getByText('No rooms left on these dates')).toBeTruthy();
    expect(screen.queryByRole('list')).toBeNull();
  });

  it('opens a room whose property has no published name or address yet', async () => {
    const mock = createMockSearchService(0);
    renderRoom(LOTUS, STAY, { ...mock, getRoom: async (...args) => ({ ...(await mock.getRoom(...args)), providerName: null, branchAddress: null }) });

    expect(await screen.findByRole('heading', { name: 'Deluxe Double' })).toBeTruthy();
    expect(document.querySelector('.gr-meta')?.textContent).toBe('Double bed · up to 2 guests · 4.6 from 212 reviews');
  });

  it('says when the room does not exist and leads to Guest view', async () => {
    renderRoom('no-such-room');

    expect(await screen.findByRole('heading', { name: 'We can’t find this room' })).toBeTruthy();
    expect(screen.getByRole('link', { name: 'Go to Guest view' }).getAttribute('href')).toBe(`/guest-view?${STAY}`);
    expect(screen.queryByRole('button', { name: 'Try again' })).toBeNull();
    expect(screen.queryByText(/^Preview/)).toBeNull();
  });

  it('tries again after a failure, and keeps focus on the page', async () => {
    const mock = createMockSearchService(0);
    renderRoom(LOTUS, STAY, { ...mock, getRoom: vi.fn(mock.getRoom).mockRejectedValueOnce(new Error('down')) });

    await userEvent.click(await screen.findByRole('button', { name: 'Try again' }));

    expect(await screen.findByRole('heading', { name: /^Deluxe Double/ })).toBeTruthy();
    expect(document.activeElement).not.toBe(document.body);
  });

  it.each([
    ['no search', ''],
    ['dates in the past', 'city=da-nang&checkIn=2026-12-01&checkOut=2026-12-03'],
  ])('asks for dates when the link has %s', async (_name, query) => {
    const service = createMockSearchService(0);
    const getRoom = vi.spyOn(service, 'getRoom');
    renderRoom(LOTUS, query, service);

    expect(await screen.findByRole('heading', { name: 'Choose dates first' })).toBeTruthy();
    expect(getRoom).not.toHaveBeenCalled();
    // The search is kept, so only its dates have to be chosen again.
    expect(screen.getByRole('link', { name: 'Go to Guest view' }).getAttribute('href')).toBe(query ? `/guest-view?${query}` : '/guest-view');
  });

  it('never says a room does not exist because the service is down', async () => {
    renderRoom(LOTUS, STAY, { ...createMockSearchService(0), getRoom: () => Promise.reject(new HttpError(503, null)) });

    expect(await screen.findByRole('heading', { name: 'We couldn’t load this room' })).toBeTruthy();
  });

  it('drops a slow answer for the room shown before', async () => {
    const mock = createMockSearchService(0);
    const answers: Record<string, () => Promise<void>> = {};
    const router = renderRoom(LOTUS, STAY, {
      ...mock,
      getRoom: (roomId, stay) =>
        new Promise((resolve) => {
          answers[roomId] = async () => resolve(await mock.getRoom(roomId, stay));
        }),
    });
    await waitFor(() => expect(answers[LOTUS]).toBeTruthy());
    await act(() => router.navigate(`/guest-view/rooms/lotus-riverside-2?${STAY}`));
    await act(() => answers['lotus-riverside-2']());
    const second = (await screen.findByRole('heading', { name: /Lotus Riverside Hotel/ })).textContent;

    await act(() => answers[LOTUS]());

    expect(second).not.toMatch(/^Deluxe Double/);
    expect(screen.getByRole('heading', { name: /Lotus Riverside Hotel/ }).textContent).toBe(second);
  });
});
