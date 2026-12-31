import { act, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { RouterProvider, createMemoryRouter } from 'react-router';
import { describe, expect, it, vi } from 'vitest';
import { createMockAccountService } from '../features/account';
import { withService } from '../features/account/testing';
import { ProfileApiProvider, createMockProfileApi, type ProfileApi } from '../features/profile';
import { RoomServiceProvider, createMockRoomService, type RoomService } from '../features/rooms';
import { ProfilePage } from './ProfilePage';
import { RoomsPage } from './RoomsPage';

function renderPage(overrides: Partial<RoomService> = {}, profileApi: ProfileApi = createMockProfileApi(0)) {
  const router = createMemoryRouter(
    [
      { path: '/rooms', element: <RoomsPage /> },
      { path: '/profile', element: <ProfilePage /> },
      { path: '*', element: <p>other page</p> },
    ],
    { initialEntries: ['/rooms'] },
  );
  render(
    <ProfileApiProvider api={profileApi}>
      <RoomServiceProvider service={{ ...createMockRoomService(0), ...overrides }}>
        <RouterProvider router={router} />
      </RoomServiceProvider>
    </ProfileApiProvider>,
    { wrapper: withService(createMockAccountService()) }, // "Sign out" on the profile needs a session
  );
  return router;
}

describe('RoomsPage', () => {
  it('opens the edit page of the clicked room, and Back returns to the same property', async () => {
    const user = userEvent.setup();
    const router = renderPage();

    await user.click(await screen.findByRole('tab', { name: /^Old Town.*Hoi An 12$/ }));
    await user.click(screen.getByRole('link', { name: /Courtyard Twin.*sleeps 2/ }));
    expect(router.state.location.pathname).toBe('/rooms/courtyard-twin/edit');

    await router.navigate(-1);
    const tab = await screen.findByRole('tab', { name: /^Old Town.*Hoi An 12$/ });
    expect(tab.getAttribute('aria-selected')).toBe('true');
  });

  it('shows the facilities of the room being pointed at, read-only', async () => {
    const user = userEvent.setup();
    renderPage();

    const first = await screen.findByRole('complementary', { name: 'Deluxe Double summary' });
    expect(within(first).getByText('Kitchen').textContent).toBe('Kitchen (off)');
    // Only "+ Add" links to the edit page; the facilities are not links.
    expect(within(first).getAllByRole('link').map((l) => l.textContent)).toEqual(['+ Add']);

    await user.hover(screen.getByRole('link', { name: /River View Double.*sleeps 2/ }));
    const second = screen.getByRole('complementary', { name: 'River View Double summary' });
    expect(within(second).getByText('Kitchen').textContent).toBe('Kitchen (on)');
  });

  it('does not invent booked nights when there are none to show', async () => {
    renderPage({ getOccupancy: async () => null });

    expect(await screen.findAllByText('Not available right now')).toHaveLength(3);
    expect(screen.queryByText('New request')).toBeNull();
  });

  it('sums up tonight in words for phones', async () => {
    renderPage();

    expect((await screen.findByRole('link', { name: /Deluxe Double.*sleeps/ })).textContent).toContain('10 rooms · 4 booked tonight');
    expect(screen.getByRole('link', { name: /River View Double.*sleeps/ }).textContent).toContain('6 rooms · 1 new request');
    expect(screen.getByRole('link', { name: /Garden Twin.*sleeps/ }).textContent).toContain('8 rooms · all free');
  });

  it('lists the archived rooms of the open property, read-only', async () => {
    const user = userEvent.setup();
    renderPage();

    const archive = await screen.findByRole('region', { name: 'Archived rooms' });
    expect(within(archive).getByText('Attic Twin')).toBeTruthy();
    // The only way in is the read-only details page, never the edit page.
    const links = within(archive).getAllByRole('link');
    expect(links.map((l) => [l.textContent, l.getAttribute('href')])).toEqual([['View details', '/rooms/archived/attic-twin']]);

    await user.click(screen.getByRole('tab', { name: /Old Town/ }));
    expect(screen.getByText('No archived rooms in this property.')).toBeTruthy();
  });

  it('keeps the archive visible when every room is archived, and says when it is unavailable', async () => {
    renderPage({ listRooms: async () => [], listArchivedRooms: async () => null });

    expect(await screen.findByText('This property has no rooms yet.')).toBeTruthy();
    expect(screen.getByText('Archived rooms are not available right now.')).toBeTruthy();
  });

  it('says so when the properties cannot be loaded, and shows the rooms after Try again', async () => {
    const user = userEvent.setup();
    const mock = createMockRoomService(0);
    let down = true;
    renderPage({ listBranches: () => (down ? Promise.reject(new Error('503')) : mock.listBranches()) });

    expect((await screen.findByRole('alert')).textContent).toBe('We could not load your rooms.');
    expect(screen.queryByRole('tab')).toBeNull();

    down = false;
    await user.click(screen.getByRole('button', { name: 'Try again' }));
    expect(await screen.findByRole('link', { name: /Deluxe Double.*sleeps/ })).toBeTruthy();
    expect(screen.queryByRole('alert')).toBeNull();
  });

  it('keeps the other properties when one fails, and loads it again on Try again', async () => {
    const user = userEvent.setup();
    const mock = createMockRoomService(0);
    let down = true;
    renderPage({ listRooms: (id) => (down && id === 'old-town' ? Promise.reject(new Error('503')) : mock.listRooms(id)) });

    expect(await screen.findByRole('link', { name: /Deluxe Double.*sleeps/ })).toBeTruthy();
    await user.click(screen.getByRole('tab', { name: /Old Town/ }));
    expect((await screen.findByRole('alert')).textContent).toBe('We could not load the rooms of this property.');

    await user.click(screen.getByRole('tab', { name: /Riverside/ }));
    expect(screen.getByRole('link', { name: /Deluxe Double.*sleeps/ })).toBeTruthy();
    expect(screen.queryByRole('alert')).toBeNull();

    down = false;
    await user.click(screen.getByRole('tab', { name: /Old Town/ }));
    await user.click(screen.getByRole('button', { name: 'Try again' }));
    expect(await screen.findByRole('link', { name: /Courtyard Twin.*sleeps 2/ })).toBeTruthy();
  });

  it('says so when the provider has no properties', async () => {
    renderPage({ listBranches: async () => [] });
    expect(await screen.findByText(/You have no properties yet/)).toBeTruthy();
  });

  it('opens the details of an archived room', async () => {
    const user = userEvent.setup();
    const router = renderPage();

    await user.click(await screen.findByRole('link', { name: 'View details of Attic Twin' }));
    expect(router.state.location.pathname).toBe('/rooms/archived/attic-twin');
  });

  // Search hides the rooms of a provider without a type of property (#290).
  it('asks a provider without a type of property to choose one on the profile, until one is saved', async () => {
    const user = userEvent.setup();
    const api = createMockProfileApi(0, {
      category: null, companyName: 'Sunrise Company', phoneNumber: '905123456', addressLine: '1 Bach Dang', city: 'Da Nang',
    });
    const getProfile = vi.spyOn(api, 'getProfile');
    const router = renderPage({}, api);

    const reminder = await screen.findByText(/so that guests can find you/);
    expect(reminder.textContent).toBe('Choose your type of property on the profile, so that guests can find you.');

    await user.click(within(reminder).getByRole('link', { name: 'Choose your type of property' }));
    expect(router.state.location.pathname).toBe('/profile');

    await user.click(await screen.findByRole('radio', { name: 'Hotel' }));
    await user.click(screen.getByRole('button', { name: 'Save changes' }));
    await waitFor(() => expect(screen.getByRole('button', { name: 'Save changes' })).toHaveProperty('disabled', true));

    getProfile.mockClear();
    await router.navigate('/rooms');
    expect(await screen.findByRole('link', { name: /Deluxe Double.*sleeps/ })).toBeTruthy();
    // There is no reminder while the profile loads either, so wait for the answer first.
    expect(getProfile).toHaveBeenCalled();
    await act(async () => { await getProfile.mock.results.at(-1)?.value; });
    expect(screen.queryByText(/so that guests can find you/)).toBeNull();
  });

  it.each([
    ['has a type of property', () => createMockProfileApi(0)],
    ['cannot load the profile', () => ({ ...createMockProfileApi(0), getProfile: () => Promise.reject(new Error('503')) })],
  ])('shows the rooms without the reminder when the provider %s', async (_case, api) => {
    renderPage({}, api());

    expect(await screen.findByRole('link', { name: /Deluxe Double.*sleeps/ })).toBeTruthy();
    expect(screen.queryByText(/so that guests can find you/)).toBeNull();
  });
});
