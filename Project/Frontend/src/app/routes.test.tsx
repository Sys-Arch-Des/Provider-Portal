import { act, render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { RouterProvider, createMemoryRouter } from 'react-router';
import { beforeEach, describe, expect, it } from 'vitest';
import { sessionStore } from '../services/http/sessionStore';
import { AppProviders } from './AppProviders';
import { routes } from './routes';

beforeEach(() => sessionStore.start('test-session'));

function renderAt(path: string) {
  const router = createMemoryRouter(routes, { initialEntries: [path] });
  render(
    <AppProviders>
      <RouterProvider router={router} />
    </AppProviders>,
  );
  return router;
}

const mainNav = () => screen.getByRole('navigation', { name: 'Main' });
const tabBar = () => screen.getByRole('navigation', { name: 'Sections' });

describe('app routes', () => {
  it('opens Bookings from / inside the shared layout', async () => {
    const router = renderAt('/');

    expect(await screen.findByRole('heading', { level: 1, name: 'Bookings' })).toBeTruthy();
    expect(router.state.location.pathname).toBe('/bookings');
    expect(within(mainNav()).getByRole('link', { name: 'Bookings' }).getAttribute('aria-current')).toBe('page');
  });

  it('navigates without a reload and moves the active state', async () => {
    const router = renderAt('/bookings');

    await userEvent.click(within(mainNav()).getByRole('link', { name: 'Rooms' }));

    expect(await screen.findByRole('heading', { level: 1, name: 'Rooms' })).toBeTruthy();
    expect(router.state.location.pathname).toBe('/rooms');
    expect(within(mainNav()).getByRole('link', { name: 'Rooms' }).getAttribute('aria-current')).toBe('page');
    expect(within(mainNav()).getByRole('link', { name: 'Bookings' }).getAttribute('aria-current')).toBeNull();
    expect(within(tabBar()).getByRole('link', { name: 'Rooms' }).getAttribute('aria-current')).toBe('page');
  });

  it('highlights More in the tab bar for pages listed under More', () => {
    renderAt('/profile');

    expect(within(tabBar()).getByRole('link', { name: 'More' }).getAttribute('aria-current')).toBe('page');
    expect(within(mainNav()).getByRole('link', { name: 'Profile' }).getAttribute('aria-current')).toBe('page');
  });

  it('opens Password and sign-in and keeps Profile and More highlighted', async () => {
    renderAt('/profile/password');

    expect(await screen.findByRole('heading', { level: 1, name: 'Password and sign-in' })).toBeTruthy();
    expect(within(mainNav()).getByRole('link', { name: 'Profile' }).getAttribute('aria-current')).toBe('page');
    expect(within(tabBar()).getByRole('link', { name: 'More' }).getAttribute('aria-current')).toBe('page');
  });

  it.each([
    ['/rooms/new', 'Add a room'],
    ['/rooms/properties/new', 'Add a property'],
    // The edit page loads the room from the mock service and shows its name.
    ['/rooms/deluxe-double/edit', 'Deluxe Double'],
  ])('opens %s and keeps Rooms highlighted', async (path, title) => {
    renderAt(path);

    expect(await screen.findByRole('heading', { level: 1, name: title }, { timeout: 3000 })).toBeTruthy();
    expect(within(mainNav()).getByRole('link', { name: 'Rooms' }).getAttribute('aria-current')).toBe('page');
  });

  it('opens Guest view from the old search address and keeps the search', async () => {
    const router = renderAt('/search?category=HOTEL');

    expect(await screen.findByRole('heading', { level: 1, name: 'Guest view' })).toBeTruthy();
    expect(router.state.location.pathname + router.state.location.search).toBe('/guest-view?category=HOTEL');
    expect(within(mainNav()).getByRole('link', { name: 'Guest view' }).getAttribute('aria-current')).toBe('page');
    expect(within(mainNav()).queryByRole('link', { name: 'Search' })).toBeNull();
    expect(within(tabBar()).getByRole('link', { name: 'Search' }).getAttribute('aria-current')).toBe('page');
  });

  it.each([
    ['/bookings/bk-8', 'Ngo Thi Lan'],
    ['/guest-view/rooms/lotus-riverside-1', 'Room as guests see it'],
  ])('opens %s from a link only while signed in', async (path, title) => {
    sessionStore.clear();
    const router = renderAt(path);

    expect(router.state.location.pathname).toBe('/sign-in');
    expect(router.state.location.state).toEqual({ from: path });

    act(() => sessionStore.start('test-session'));
    await act(() => router.navigate(path));

    expect(await screen.findByRole('heading', { level: 1, name: title }, { timeout: 3000 })).toBeTruthy();
    expect(mainNav()).toBeTruthy();
  });

  it('shows Not found for unknown paths, still inside the layout', async () => {
    renderAt('/no-such-page');

    expect(await screen.findByRole('heading', { level: 1, name: 'Page not found' })).toBeTruthy();
    expect(mainNav()).toBeTruthy();
  });
});
