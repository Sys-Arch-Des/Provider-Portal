import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { RouterProvider, createMemoryRouter } from 'react-router';
import { describe, expect, it, vi } from 'vitest';
import { RoomServiceProvider, createMockRoomService, type BranchView, type RoomService } from '../features/rooms';
import { HttpError } from '../services/http/httpClient';
import { RoomNewPage } from './RoomNewPage';

function renderPage(overrides: Partial<RoomService> = {}, entry = '/rooms/new?property=riverside') {
  const service: RoomService = { ...createMockRoomService(0), ...overrides };
  const router = createMemoryRouter(
    [
      { path: '/rooms/new', element: <RoomNewPage /> },
      { path: '/rooms', element: <p>rooms page</p> },
    ],
    { initialEntries: [entry] },
  );
  render(
    <RoomServiceProvider service={service}>
      <RouterProvider router={router} />
    </RoomServiceProvider>,
  );
  return router;
}

async function fillIn(user: ReturnType<typeof userEvent.setup>, price = '1,200,000') {
  await user.type(screen.getByLabelText(/Room name/), 'Garden Double');
  await user.selectOptions(screen.getByRole('combobox', { name: /Bed/ }), 'Double bed');
  await user.type(screen.getByLabelText(/Sleeps/), '2');
  await user.type(screen.getByLabelText(/How many you have/), '4');
  const priceBox = screen.getByLabelText<HTMLInputElement>(/Price per night/);
  await vi.waitFor(() => expect(priceBox.disabled).toBe(false));
  await user.type(priceBox, price);
}

describe('RoomNewPage', () => {
  it('starts on the property it was opened from, saves the room and returns to that property', async () => {
    const user = userEvent.setup();
    const createRoom = vi.fn(createMockRoomService(0).createRoom);
    const router = renderPage({ createRoom });

    const property = await screen.findByRole<HTMLSelectElement>('combobox', { name: /Property/ });
    await vi.waitFor(() => expect(property.value).toBe('riverside'));
    await fillIn(user);
    expect(screen.getByText('₫1,200,000 before any promotion.')).toBeTruthy();
    await user.click(screen.getByRole('button', { name: 'Free Wi-Fi' }));
    await user.click(screen.getByRole('button', { name: 'Save room' }));

    expect(createRoom).toHaveBeenCalledWith('riverside', {
      name: 'Garden Double', description: undefined, roomType: 'DOUBLE_BED', maxGuests: 2, quantity: 4,
      pricePerNightMinor: 1_200_000, availableFrom: undefined, availableUntil: undefined, bookable: true,
      amenities: ['FREE_WIFI'],
    });
    expect(router.state.location.pathname).toBe('/rooms');
    expect(router.state.location.search).toBe('?property=riverside');
  });

  it('takes cents for a property priced in dollars', async () => {
    const user = userEvent.setup();
    const [first] = await createMockRoomService(0).listBranches();
    const ny: BranchView = { ...first, branchId: 'ny', name: 'Midtown', cityCode: 'new-york', cityName: 'New York', countryCode: 'US' };
    renderPage({ listBranches: async () => [ny] }, '/rooms/new');

    await fillIn(user, '85.50');
    expect(screen.getByText('$85.50 before any promotion.')).toBeTruthy();
  });

  it('says what is missing and sends nothing', async () => {
    const user = userEvent.setup();
    const createRoom = vi.fn();
    renderPage({ createRoom }, '/rooms/new');

    await screen.findByRole('option', { name: /Riverside/ });
    await user.click(screen.getByRole('button', { name: 'Save room' }));

    for (const text of ['Choose a property.', 'Enter a room name.', 'Choose a bed.', 'Enter at least 1 guest.', 'Enter at least 1 room.']) {
      expect(screen.getByText(text)).toBeTruthy();
    }
    expect(createRoom).not.toHaveBeenCalled();
  });

  it('rejects an end date before the start date', async () => {
    const user = userEvent.setup();
    const createRoom = vi.fn();
    renderPage({ createRoom });

    await fillIn(user);
    await user.type(screen.getByLabelText(/Open for booking from/), '2027-03-10');
    await user.type(screen.getByLabelText(/^Until/), '2027-03-01');
    await user.click(screen.getByRole('button', { name: 'Save room' }));

    expect(screen.getByText('The end date is before the start date.')).toBeTruthy();
    expect(createRoom).not.toHaveBeenCalled();
  });

  it('keeps the form and shows the error when saving fails', async () => {
    const user = userEvent.setup();
    const router = renderPage({ createRoom: () => Promise.reject(new HttpError(500, null)) });

    await fillIn(user);
    await user.click(screen.getByRole('button', { name: 'Save room' }));

    expect(await screen.findByText('The room could not be saved. Try again.')).toBeTruthy();
    expect(router.state.location.pathname).toBe('/rooms/new');
    expect(screen.getByLabelText<HTMLInputElement>(/Room name/).value).toBe('Garden Double');
  });

  it('offers Try again when the properties cannot be loaded', async () => {
    const user = userEvent.setup();
    const mock = createMockRoomService(0);
    const listBranches = vi.fn().mockRejectedValueOnce(new Error('503')).mockImplementation(() => mock.listBranches());
    renderPage({ listBranches });

    expect(await screen.findByText('Your properties could not be loaded.')).toBeTruthy();
    await user.click(screen.getByRole('button', { name: 'Try again' }));
    expect(await screen.findByRole('option', { name: /Riverside/ })).toBeTruthy();
  });

  it('turns Open for booking off', async () => {
    const user = userEvent.setup();
    renderPage();
    const toggle = screen.getByRole('switch', { name: 'Open for booking' });
    expect(toggle.getAttribute('aria-checked')).toBe('true');
    await user.click(toggle);
    expect(toggle.getAttribute('aria-checked')).toBe('false');
  });
});
