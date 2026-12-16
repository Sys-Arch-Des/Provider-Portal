import { describe, expect, it, vi } from 'vitest';
import { createBookingFilterStore } from './bookingFilterStore';

describe('bookingFilterStore', () => {
  it('starts on New requests in all properties', () => {
    expect(createBookingFilterStore().get()).toEqual({ tab: 'new', branchId: 'all' });
  });

  it('keeps the tab and the property apart, and tells listeners when one changes', () => {
    const store = createBookingFilterStore();
    const listener = vi.fn();
    store.subscribe(listener);

    store.setTab('confirmed');
    store.setBranch('b-old-town');

    expect(store.get()).toEqual({ tab: 'confirmed', branchId: 'b-old-town' });
    expect(listener).toHaveBeenCalledTimes(2);
  });

  it('does not tell listeners when the value is the same, and stops after unsubscribe', () => {
    const store = createBookingFilterStore();
    const listener = vi.fn();
    const unsubscribe = store.subscribe(listener);

    store.setTab('new');
    expect(listener).not.toHaveBeenCalled();

    unsubscribe();
    store.setTab('cancelled');
    expect(listener).not.toHaveBeenCalled();
  });

  it('gives a new state object only when something changed, so React does not render for nothing', () => {
    const store = createBookingFilterStore();
    const before = store.get();

    store.setBranch('all');
    expect(store.get()).toBe(before);

    store.setBranch('b-riverside');
    expect(store.get()).not.toBe(before);
  });
});
