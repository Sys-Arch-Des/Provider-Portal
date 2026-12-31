import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { RouterProvider, createMemoryRouter } from 'react-router';
import { describe, expect, it, vi } from 'vitest';
import { RoomServiceProvider, createMockRoomService } from '../rooms';
import { GuestRoomPage, GuestViewSearchPage, SearchServiceProvider, createMockSearchService, type SearchService } from '.';
import type { ProviderPage } from './types';

const TODAY = '2026-12-24';
const STAY = 'city=da-nang&checkIn=2027-01-18&checkOut=2027-01-21&adults=3&children=1&rooms=2';

function renderPage(query = '', service: SearchService = createMockSearchService(0)) {
  const routes = [
    { path: '/guest-view', element: <GuestViewSearchPage today={TODAY} /> },
    { path: '/guest-view/rooms/:roomId', element: <GuestRoomPage today={TODAY} /> },
  ];
  const router = createMemoryRouter(routes, { initialEntries: [`/guest-view${query && `?${query}`}`] });
  render(
    <RoomServiceProvider service={createMockRoomService(0)}>
      <SearchServiceProvider service={service}>
        <RouterProvider router={router} />
      </SearchServiceProvider>
    </RoomServiceProvider>,
  );
  return router;
}

const results = () => screen.findAllByRole('button', { name: /rooms? left/ });
const names = async () => (await results()).map((r) => r.querySelector('.gv-result__name')?.textContent);

describe('Guest view search', () => {
  it('searches only when Search is pressed, and puts the search in the URL', async () => {
    const service = createMockSearchService(0);
    const search = vi.spyOn(service, 'searchProviders');
    const router = renderPage('', service);

    await userEvent.selectOptions(await screen.findByLabelText('Where'), 'da-nang');
    await userEvent.click(screen.getByRole('button', { name: /^Guests/ }));
    await userEvent.click(screen.getByRole('button', { name: 'More adults' }));
    await userEvent.click(screen.getByRole('button', { name: 'More rooms' }));
    expect(search).not.toHaveBeenCalled();

    await userEvent.click(screen.getByRole('button', { name: 'Search' }));

    expect(await screen.findByRole('heading', { name: 'First 10 properties in Da Nang' })).toBeTruthy();
    expect(search.mock.calls[0][0]).toMatchObject({ country: 'VN', city: 'da-nang', checkIn: '2026-12-31', checkOut: '2027-01-01', adults: 3, children: 0, rooms: 2 });
    expect(new URLSearchParams(router.state.location.search).get('adults')).toBe('3');
    expect(document.activeElement).toBe(screen.getByRole('button', { name: 'Search' }));
  });

  it('shows the free rooms of the first property, then of the one that is chosen', async () => {
    renderPage(STAY);

    expect(await screen.findByRole('region', { name: 'Rooms at Han River Homestay' })).toBeTruthy();
    await userEvent.click((await results()).find((r) => r.textContent?.includes('Lotus Riverside Hotel'))!);

    const rooms = screen.getByRole('region', { name: 'Rooms at Lotus Riverside Hotel' });
    expect(await within(rooms).findByText('River View Double')).toBeTruthy();
    expect(within(rooms).getByText('₫1,650,000')).toBeTruthy();
    expect(within(rooms).getByRole('heading', { name: 'Lotus Riverside Hotel · 18–21 Jan' })).toBeTruthy();
    expect(screen.queryByRole('region', { name: 'Rooms at Han River Homestay' })).toBeNull();
  });

  it('filters at once: any value in a group, and every group', async () => {
    const router = renderPage(STAY);
    await results();

    await userEvent.click(screen.getByRole('button', { name: 'Homestay' }));
    await userEvent.click(screen.getByRole('button', { name: 'Kitchen' }));
    await userEvent.click(screen.getByRole('button', { name: 'Pets allowed' }));

    await waitFor(async () => expect(await names()).toEqual(['Han River Homestay', 'My Khe Riverside Stay']));
    expect(screen.getByRole('heading', { name: '2 properties in Da Nang' })).toBeTruthy();

    await act(() => router.navigate(-1));
    await waitFor(async () => expect(await names()).toEqual(['Han River Homestay']));
  });

  it('filters with the values in the form, also when Search was not pressed after a change', async () => {
    const service = createMockSearchService(0);
    const search = vi.spyOn(service, 'searchProviders');
    const router = renderPage(STAY, service);
    await results();

    await userEvent.click(screen.getByRole('button', { name: /^Guests/ }));
    await userEvent.click(screen.getByRole('button', { name: 'Fewer adults' }));
    expect(search).toHaveBeenCalledTimes(1);
    await userEvent.click(screen.getByRole('button', { name: 'Homestay' }));

    await waitFor(() => expect(search).toHaveBeenCalledTimes(2));
    expect(search.mock.calls[1][0]).toMatchObject({ city: 'da-nang', adults: 2, children: 1, rooms: 2, categories: ['HOMESTAY'] });
    expect(new URLSearchParams(router.state.location.search).get('adults')).toBe('2');

    await act(() => router.navigate(-1));
    expect(screen.getByRole('button', { name: /^Guests/ }).textContent).toContain('4 guests');
  });

  it('filters the last search while a value in the form is wrong, and keeps the error', async () => {
    const service = createMockSearchService(0);
    const search = vi.spyOn(service, 'searchProviders');
    renderPage(STAY, service);
    await results();

    await userEvent.click(screen.getByRole('button', { name: /^Dates/ }));
    fireEvent.change(screen.getByLabelText('Check-out'), { target: { value: '2027-01-10' } });
    await userEvent.click(screen.getByRole('button', { name: 'Homestay' }));

    await waitFor(() => expect(search).toHaveBeenCalledTimes(2));
    expect(search.mock.calls[1][0]).toMatchObject({ checkIn: '2027-01-18', checkOut: '2027-01-21', categories: ['HOMESTAY'] });
    expect(screen.getByText('Check-out must be after check-in.')).toBeTruthy();
  });

  it('does not search when a filter is chosen before the first search', async () => {
    const service = createMockSearchService(0);
    const search = vi.spyOn(service, 'searchProviders');
    renderPage('', service);

    await userEvent.selectOptions(await screen.findByLabelText('Where'), 'da-nang');
    await userEvent.click(screen.getByRole('button', { name: 'Homestay' }));
    expect(search).not.toHaveBeenCalled();

    await userEvent.click(screen.getByRole('button', { name: 'Search' }));
    await results();
    expect(search.mock.calls[0][0]).toMatchObject({ city: 'da-nang', categories: ['HOMESTAY'] });
  });

  it('adds pages without duplicates, moves focus to the first new one and ends', async () => {
    const mock = createMockSearchService(0);
    // The last row of a page comes again on the next one, as when a rating changes between two requests.
    const seen: ProviderPage['items'] = [];
    renderPage(STAY, {
      ...mock,
      async searchProviders(...args) {
        const page = await mock.searchProviders(...args);
        const items = [...seen.slice(-1), ...page.items];
        seen.push(...page.items);
        return { ...page, items };
      },
    });
    expect(await results()).toHaveLength(10);

    await userEvent.click(screen.getByRole('button', { name: 'Show more' }));
    await waitFor(async () => expect(await results()).toHaveLength(20));
    expect(document.activeElement).toBe((await results())[10]);

    await userEvent.click(screen.getByRole('button', { name: 'Show more' }));
    expect(await screen.findByRole('heading', { name: '23 properties in Da Nang' })).toBeTruthy();
    expect(screen.queryByRole('button', { name: 'Show more' })).toBeNull();
    expect(new Set(await names()).size).toBe(23);
  });

  it('keeps the results when the next page fails, and tries the same page again', async () => {
    const mock = createMockSearchService(0);
    let fail = true;
    renderPage(STAY, {
      ...mock,
      searchProviders: (criteria, cursor) => (cursor && fail ? Promise.reject(new Error('down')) : mock.searchProviders(criteria, cursor)),
    });
    await results();

    await userEvent.click(screen.getByRole('button', { name: 'Show more' }));
    expect((await screen.findByRole('alert')).textContent).toContain('couldn’t load more');
    expect(await results()).toHaveLength(10);

    fail = false;
    await userEvent.click(screen.getByRole('button', { name: 'Try again' }));
    await waitFor(async () => expect(await results()).toHaveLength(20));
  });

  it('says when nothing matches and clears the filters', async () => {
    renderPage(`${STAY}&category=MOTEL_HOSTEL&amenity=KITCHEN`);

    expect(await screen.findByRole('heading', { name: 'No places match these dates' })).toBeTruthy();
    expect(screen.getByText(/No property in Da Nang has a free room for 3 adults and 1 child on 18–21 Jan in 2 rooms with these filters/)).toBeTruthy();

    await userEvent.click(screen.getByRole('button', { name: 'Clear filters' }));
    expect(await results()).toHaveLength(10);
    expect(document.activeElement).not.toBe(document.body);
  });

  it('clears the filters with the values in the form', async () => {
    const router = renderPage(`${STAY}&category=MOTEL_HOSTEL&amenity=KITCHEN`);
    await screen.findByRole('heading', { name: 'No places match these dates' });

    await userEvent.type(screen.getByLabelText('Name or keyword'), 'lotus');
    await userEvent.click(screen.getByRole('button', { name: 'Clear filters' }));

    await waitFor(async () => expect(await names()).toEqual(['Lotus Riverside Hotel']));
    expect(new URLSearchParams(router.state.location.search).get('q')).toBe('lotus');
  });

  it('never shows a failed search as an empty one, and tries again', async () => {
    const mock = createMockSearchService(0);
    const searchProviders = vi.fn(mock.searchProviders).mockRejectedValueOnce(new Error('timeout'));
    renderPage(STAY, { ...mock, searchProviders });

    expect(await screen.findByRole('heading', { name: 'Search isn’t answering right now' })).toBeTruthy();
    expect(screen.queryByText('No places match these dates')).toBeNull();

    await userEvent.click(screen.getByRole('button', { name: 'Try again' }));
    expect(await results()).toHaveLength(10);
  });

  it.each([
    ['a past check-in', 'checkIn=2026-12-23&checkOut=2026-12-26', 'Check-in can’t be in the past.'],
    ['more than 30 nights', 'checkIn=2027-01-01&checkOut=2027-02-01', 'A stay can be 30 nights at most.'],
  ])('does not search %s', async (_name, dates, message) => {
    const service = createMockSearchService(0);
    const search = vi.spyOn(service, 'searchProviders');
    renderPage(`city=da-nang&${dates}&adults=2`, service);

    expect((await screen.findByRole('alert')).textContent).toBe(message);
    await userEvent.click(screen.getByRole('button', { name: 'Search' }));
    expect(search).not.toHaveBeenCalled();
  });

  it('drops a slow answer for an older search', async () => {
    const mock = createMockSearchService(0);
    let answerFirst: (page: ProviderPage) => void = () => undefined;
    const searchProviders = vi.fn(mock.searchProviders).mockImplementationOnce(() => new Promise((resolve) => (answerFirst = resolve)));
    renderPage(STAY, { ...mock, searchProviders });

    await userEvent.click(await screen.findByRole('button', { name: 'Homestay' }));
    await userEvent.click(screen.getByRole('button', { name: 'Kitchen' }));
    await waitFor(async () => expect(await names()).toEqual(['Han River Homestay']));

    await act(async () => answerFirst({ items: [], nextCursor: null }));
    expect(await names()).toEqual(['Han River Homestay']);
  });

  it('searches by part of a name, in any case and with or without accents, and by other words', async () => {
    const router = renderPage(STAY);
    await results();
    const box = screen.getByLabelText('Name or keyword');

    await userEvent.type(box, ' RÍVERside {Enter}');
    await waitFor(async () => expect(await names()).toEqual(['Lotus Riverside Hotel', 'My Khe Riverside Stay']));
    expect(new URLSearchParams(router.state.location.search).get('q')).toBe('RÍVERside');

    await userEvent.clear(box);
    await userEvent.type(box, 'homestay kitchen{Enter}');
    await waitFor(async () => expect(await names()).toEqual(['Han River Homestay']));

    await userEvent.clear(box);
    await userEvent.type(box, 'castle{Enter}');
    expect(await screen.findByText(/^No property matching “castle” in Da Nang has a free room .* Try another name or fewer guests\.$/)).toBeTruthy();

    await userEvent.clear(box);
    await userEvent.click(screen.getByRole('button', { name: 'Search' }));
    expect(await results()).toHaveLength(10);
    expect(new URLSearchParams(router.state.location.search).has('q')).toBe(false);
  });

  it('shows the stay of the URL again after Back', async () => {
    const router = renderPage(STAY);
    await results();
    await userEvent.selectOptions(screen.getByLabelText('Where'), 'hanoi');
    await userEvent.click(screen.getByRole('button', { name: 'Search' }));
    await waitFor(() => expect(router.state.location.search).toContain('hanoi'));

    await act(() => router.navigate(-1));

    expect(await screen.findByRole('heading', { name: 'First 10 properties in Da Nang' })).toBeTruthy();
    expect((screen.getByLabelText('Where') as HTMLSelectElement).value).toBe('da-nang');
  });

  it('starts at page 1 when a search is left and opened again before the other one answers', async () => {
    const mock = createMockSearchService(0);
    let hold = false;
    renderPage(STAY, { ...mock, searchProviders: (...args) => (hold ? new Promise(() => undefined) : mock.searchProviders(...args)) });
    await results();
    await userEvent.click(screen.getByRole('button', { name: 'Show more' }));
    await waitFor(async () => expect(await results()).toHaveLength(20));

    hold = true;
    await userEvent.click(screen.getByRole('button', { name: 'Hotel' }));
    await userEvent.click(screen.getByRole('button', { name: 'Hotel' }));

    expect(screen.getByText('Searching…')).toBeTruthy();
    expect(screen.queryByRole('button', { name: 'Show more' })).toBeNull();
  });

  it('loads the next page by scrolling, and keeps focus when the button goes away with the last page', async () => {
    let reachEnd: (() => void) | undefined;
    vi.stubGlobal(
      'IntersectionObserver',
      class {
        constructor(report: (entries: { isIntersecting: boolean }[]) => void) {
          reachEnd = () => report([{ isIntersecting: true }]);
        }
        observe() {}
        disconnect() {
          reachEnd = undefined;
        }
      },
    );
    // The page starts watching its end a moment after the rows appear. A scroll before that would be lost.
    const scrollToEnd = async () => {
      await waitFor(() => expect(reachEnd).toBeDefined());
      act(() => reachEnd?.());
    };
    try {
      renderPage(STAY);
      expect(await results()).toHaveLength(10);

      await scrollToEnd();
      await waitFor(async () => expect(await results()).toHaveLength(20));
      expect(document.activeElement).toBe(document.body);

      screen.getByRole('button', { name: 'Show more' }).focus();
      await scrollToEnd();
      await waitFor(async () => expect(await results()).toHaveLength(23));
      expect(screen.queryByRole('button', { name: 'Show more' })).toBeNull();
      expect(document.activeElement).toBe((await results())[20]);
    } finally {
      vi.unstubAllGlobals();
    }
  });

  it('tries the rooms of a property again', async () => {
    const mock = createMockSearchService(0);
    const listRooms = vi.fn(mock.listRooms).mockRejectedValueOnce(new Error('down'));
    renderPage(STAY, { ...mock, listRooms });
    const panel = await screen.findByRole('region', { name: 'Rooms at Han River Homestay' });

    await userEvent.click(await within(panel).findByRole('button', { name: 'Try again' }));

    await waitFor(() => expect(within(panel).getAllByRole('listitem').length).toBeGreaterThan(0));
    expect(document.activeElement).toBe(panel);
  });

  it('opens a room, and goes back to the same results with the same property open', async () => {
    renderPage(`${STAY}&category=HOTEL&category=HOMESTAY`);
    await userEvent.click((await results()).find((r) => r.textContent?.includes('Lotus Riverside Hotel'))!);

    await userEvent.click(await screen.findByRole('link', { name: /^River View Double/ }));
    expect(await screen.findByRole('heading', { name: 'River View Double · Lotus Riverside Hotel' })).toBeTruthy();

    await userEvent.click(screen.getByRole('link', { name: /Results in Da Nang/ }));
    expect(await screen.findByRole('region', { name: 'Rooms at Lotus Riverside Hotel' })).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Hotel' }).getAttribute('aria-pressed')).toBe('true');
    expect((screen.getByLabelText('Where') as HTMLSelectElement).value).toBe('da-nang');
  });

  it('brings the open property into view once, when coming back', async () => {
    const scrolled = vi.fn();
    Element.prototype.scrollIntoView = function (this: Element) {
      scrolled(this.querySelector('.gv-result__name')?.textContent);
    };
    try {
      const first = createMockSearchService(0);
      const lotus = (await first.searchProviders({ country: 'VN', city: 'da-nang', q: '', checkIn: '2027-01-18', checkOut: '2027-01-21', adults: 3, children: 1, rooms: 2, categories: [], amenities: [] })).items.find((p) => p.name === 'Lotus Riverside Hotel')!;
      renderPage(`${STAY}&property=${lotus.providerId}`);
      await results();
      expect(scrolled.mock.calls).toEqual([['Lotus Riverside Hotel']]);

      await userEvent.click(screen.getByRole('button', { name: 'Hotel' }));
      await waitFor(async () => expect(await names()).not.toContain('Han River Homestay'));
      expect(scrolled).toHaveBeenCalledTimes(1);
    } finally {
      delete (Element.prototype as Partial<Element>).scrollIntoView;
    }
  });

  it('keeps the chosen property open when a filter still includes it', async () => {
    const router = renderPage(STAY);
    await userEvent.click((await results()).find((r) => r.textContent?.includes('An Thuong Hotel'))!);
    expect(router.state.historyAction).toBe('REPLACE'); // choosing is not a step for Back

    await userEvent.click(screen.getByRole('button', { name: 'Hotel' }));

    await waitFor(async () => expect(await names()).not.toContain('Han River Homestay'));
    expect(screen.getByRole('region', { name: 'Rooms at An Thuong Hotel' })).toBeTruthy();
  });

  it('does not switch to a property of a later page by itself, only when it is chosen', async () => {
    const mock = createMockSearchService(0);
    const ids: Record<string, string> = {};
    const service: SearchService = {
      ...mock,
      async searchProviders(...args) {
        const page = await mock.searchProviders(...args);
        page.items.forEach((p) => (ids[p.name] = p.providerId));
        return page;
      },
    };
    const router = renderPage(STAY, service);
    await results();
    await userEvent.click(screen.getByRole('button', { name: 'Show more' }));
    await waitFor(async () => expect(await results()).toHaveLength(20));
    const late = (await names())[12]!;
    // Leave, then come back with that property in the URL.
    await act(() => router.navigate('/guest-view/rooms/none'));
    await act(() => router.navigate(`/guest-view?${STAY}&property=${ids[late]}`));
    expect(await results()).toHaveLength(10);

    await userEvent.click(screen.getByRole('button', { name: 'Show more' }));
    await waitFor(async () => expect(await results()).toHaveLength(20));
    expect(screen.getByRole('region', { name: 'Rooms at Han River Homestay' })).toBeTruthy();

    await userEvent.click((await results())[12]);
    expect(screen.getByRole('region', { name: `Rooms at ${late}` })).toBeTruthy();
  });

  it('shows a property once when one page lists it twice', async () => {
    const mock = createMockSearchService(0);
    renderPage(STAY, {
      ...mock,
      async searchProviders(...args) {
        const page = await mock.searchProviders(...args);
        return { ...page, items: [page.items[0], ...page.items] };
      },
    });

    expect(await results()).toHaveLength(10);
  });

  it('asks once for a page when "Show more" is pressed twice', async () => {
    const mock = createMockSearchService(0);
    const cursors: (string | undefined)[] = [];
    renderPage(STAY, {
      ...mock,
      searchProviders: (criteria, cursor) => {
        cursors.push(cursor);
        return mock.searchProviders(criteria, cursor);
      },
    });
    await results();
    const more = screen.getByRole('button', { name: 'Show more' });

    // Both in one batch, before the button can change.
    act(() => {
      more.click();
      more.click();
    });

    await waitFor(async () => expect(await results()).toHaveLength(20));
    expect(cursors).toEqual([undefined, '10']);
  });

  it('drops a next page that answers after the search changed', async () => {
    const mock = createMockSearchService(0);
    let answerPage: () => void = () => undefined;
    renderPage(STAY, {
      ...mock, // this service ignores the abort signal
      searchProviders: async (criteria, cursor) => {
        if (cursor) await new Promise<void>((resolve) => (answerPage = resolve));
        return mock.searchProviders(criteria, cursor);
      },
    });
    await results();
    await userEvent.click(screen.getByRole('button', { name: 'Show more' }));
    await userEvent.click(screen.getByRole('button', { name: 'Kitchen' }));
    await waitFor(async () => expect(await names()).toEqual(['Han River Homestay']));

    await act(async () => {
      answerPage();
      await new Promise((resolve) => setTimeout(resolve, 20));
    });

    expect(await names()).toEqual(['Han River Homestay']);
  });

  it('opens and closes a panel with the keyboard', async () => {
    renderPage();
    const dates = await screen.findByRole('button', { name: /^Dates/ });

    dates.focus();
    await userEvent.keyboard('{Enter}');
    expect(screen.getByLabelText('Check-in')).toBeTruthy();
    await userEvent.keyboard('{Tab}{Escape}');

    expect(screen.queryByLabelText('Check-in')).toBeNull();
    expect(document.activeElement).toBe(dates);
  });
});
