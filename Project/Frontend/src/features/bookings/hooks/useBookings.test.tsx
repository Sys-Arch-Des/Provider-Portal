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
    const racing: BookingService = { listBookings: () => new Promise((resolve) => pending.push(resolve)) };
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
    const slow: BookingService = { listBookings: () => new Promise((resolve) => (finish = resolve)) };
    const { result, unmount } = renderBookings(slow);

    unmount();
    finish([]);

    expect(result.current.state.status).toBe('loading');
  });
});
