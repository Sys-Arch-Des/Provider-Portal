import type { ReactNode } from 'react';
import { act, renderHook, waitFor } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import { createBookingFilterStore } from '../../../stores/bookingFilterStore';
import type { BookingListItem } from '../types';
import { BookingServiceProvider } from '../services/BookingServiceContext';
import type { BookingService } from '../services/bookingService';
import { createMockBookingService } from '../services/bookingService.mock';
import { useBookings } from './useBookings';

const NOW = new Date('2027-01-08T09:00:00Z');

function renderBookings(service: BookingService = createMockBookingService(0, () => NOW)) {
  const store = createBookingFilterStore();
  const wrapper = ({ children }: { children: ReactNode }) => (
    <BookingServiceProvider service={service}>{children}</BookingServiceProvider>
  );
  return { store, ...renderHook(() => useBookings(store), { wrapper }) };
}

async function ready(result: ReturnType<typeof renderBookings>['result']) {
  await waitFor(() => expect(result.current.state.status).toBe('ready'));
  const { state } = result.current;
  if (state.status !== 'ready') throw new Error('not ready');
  return state;
}

describe('useBookings', () => {
  it('loads the bookings, counts the tabs and shows the open tab', async () => {
    const { result } = renderBookings();
    expect(result.current.state.status).toBe('loading');

    const state = await ready(result);
    expect(state.counts.new).toBe(6);
    expect(state.visible).toHaveLength(6);
    expect(state.properties).toHaveLength(3);
    expect(state.branchId).toBe('all');
  });

  it('follows the tab and the property in the store', async () => {
    const { result } = renderBookings();
    await ready(result);

    act(() => result.current.setTab('confirmed'));
    act(() => result.current.setBranch('b-riverside'));

    const state = await ready(result);
    expect(result.current.tab).toBe('confirmed');
    expect(state.visible.map((b) => b.customerName)).toEqual(['Bui Quang Huy']);
    expect(state.counts.new).toBe(3);
  });

  it('hides the property filter and shows all properties when two properties have no name', async () => {
    const mock = createMockBookingService(0, () => NOW);
    const unnamed: BookingService = {
      ...mock,
      listBookings: async () => (await mock.listBookings()).map((b) => ({ ...b, branchAddress: null })),
    };
    const { result, store } = renderBookings(unnamed);
    store.setBranch('b-riverside');

    const state = await ready(result);

    expect(state.properties).toEqual([]);
    expect(state.branchId).toBe('all');
    expect(state.counts.new).toBe(6);
  });

  it('falls back to all properties when the chosen one has no bookings in the data', async () => {
    const { result, store } = renderBookings();
    store.setBranch('b-closed-last-year');

    const state = await ready(result);

    expect(state.branchId).toBe('all');
    expect(state.counts.new).toBe(6);
  });

  it('reports an error, and loads again when asked', async () => {
    let calls = 0;
    const flaky: BookingService = {
      ...createMockBookingService(0),
      listBookings: (signal) => (++calls === 1 ? Promise.reject(new Error('down')) : createMockBookingService(0).listBookings(signal)),
    };
    const { result } = renderBookings(flaky);
    await waitFor(() => expect(result.current.state.status).toBe('error'));

    act(() => result.current.reload());
    expect(result.current.state.status).toBe('loading');

    await ready(result);
    expect(calls).toBe(2);
  });

  it('shows the newest load when an older one answers last', async () => {
    const pending: Array<(items: BookingListItem[]) => void> = [];
    const racing: BookingService = { ...createMockBookingService(0), listBookings: () => new Promise((resolve) => pending.push(resolve)) };
    const { result } = renderBookings(racing);
    const all = await createMockBookingService(0, () => NOW).listBookings();

    act(() => result.current.reload()); // a second load starts while the first is still out
    await waitFor(() => expect(pending).toHaveLength(2));
    await act(async () => pending[1](all)); // the second answers first
    const state = await ready(result);
    await act(async () => pending[0]([])); // the first answers last, with nothing

    expect(state.counts.new).toBe(6);
    expect(result.current.state.status === 'ready' && result.current.state.counts.new).toBe(6);
  });

  it('does not show an answer that arrives after the page is left', async () => {
    let finish: (items: BookingListItem[]) => void = () => {};
    const slow: BookingService = { ...createMockBookingService(0), listBookings: () => new Promise((resolve) => (finish = resolve)) };
    const { result, unmount } = renderBookings(slow);

    unmount();
    finish([]);

    expect(result.current.state.status).toBe('loading');
  });

  it('applies an answered status, and an older list read before it does not undo it', async () => {
    const mock = createMockBookingService(0, () => NOW);
    const before = await mock.listBookings();
    const { result } = renderBookings({ ...mock, listBookings: async () => before });
    await ready(result);

    act(() => result.current.apply({ bookingId: 'bk-1', bookingStatus: 'APPROVED', reservationVersion: 2 }));
    expect((await ready(result)).counts).toMatchObject({ new: 5, confirmed: 4 });

    await act(async () => void (await result.current.refresh()));
    expect((await ready(result)).counts).toMatchObject({ new: 5, confirmed: 4 });
  });

  it('keeps the bookings on the page when a refresh fails', async () => {
    const mock = createMockBookingService(0, () => NOW);
    let calls = 0;
    const { result } = renderBookings({ ...mock, listBookings: () => (++calls === 1 ? mock.listBookings() : Promise.reject(new Error('down'))) });
    await ready(result);

    let answer: BookingListItem[] | null = [];
    await act(async () => void (answer = await result.current.refresh()));

    expect(answer).toBeNull();
    expect((await ready(result)).counts.new).toBe(6);
  });

  it('ignores an answered status that is older than the one on the page', async () => {
    const { result } = renderBookings();
    await ready(result);

    act(() => result.current.apply({ bookingId: 'bk-1', bookingStatus: 'CANCELLED_BY_CUSTOMER', reservationVersion: 3 }));
    act(() => result.current.apply({ bookingId: 'bk-1', bookingStatus: 'APPROVED', reservationVersion: 2 }));

    expect((await ready(result)).counts).toMatchObject({ confirmed: 3, cancelled: 3 });
  });

  it('with two refreshes, shows the older answer when the newer one fails, and never the older one after the newer', async () => {
    const mock = createMockBookingService(0, () => NOW);
    const all = await mock.listBookings();
    const waiting: { resolve: (items: BookingListItem[]) => void; reject: (e: Error) => void }[] = [];
    let first = true;
    const listBookings = () => {
      if (first) {
        first = false;
        return Promise.resolve(all);
      }
      return new Promise<BookingListItem[]>((resolve, reject) => waiting.push({ resolve, reject }));
    };
    const { result } = renderBookings({ ...mock, listBookings });
    await ready(result);
    const refreshTwice = () => act(async () => void [result.current.refresh(), result.current.refresh()]);

    await refreshTwice();
    await act(async () => waiting[1].reject(new Error('down')));
    await act(async () => waiting[0].resolve(all.slice(1)));
    expect((await ready(result)).counts.new).toBe(5);

    await refreshTwice();
    await act(async () => waiting[3].resolve(all.slice(2)));
    await act(async () => waiting[2].resolve(all));
    expect((await ready(result)).counts.new).toBe(4);
  });
});
