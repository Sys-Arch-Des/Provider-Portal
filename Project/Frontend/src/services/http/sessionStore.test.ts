import { describe, expect, it, vi } from 'vitest';
import { SessionStore } from './sessionStore';

describe('SessionStore status', () => {
  it('tells apart a visitor who never signed in, an open session and one that ended by itself', () => {
    const store = new SessionStore();
    expect(store.getStatus()).toBe('signed-out');

    store.start('token');
    expect(store.getStatus()).toBe('active');

    store.expire(store.getSession()!, 'token');
    expect(store.getStatus()).toBe('expired');

    store.clear();
    expect(store.getStatus()).toBe('signed-out');
  });

  it('tells subscribers about each change until they unsubscribe', () => {
    const store = new SessionStore();
    const seen: string[] = [];
    const listener = vi.fn(() => { seen.push(store.getStatus()); });
    const unsubscribe = store.subscribe(listener);

    store.start('token');
    store.expire(store.getSession()!, 'token');
    unsubscribe();
    store.start('other');

    expect(seen).toEqual(['active', 'expired']);
  });
});
