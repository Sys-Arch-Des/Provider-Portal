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
      { path: '/rooms/:roomId/edit', element: <p>edit page</p> },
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

const jpeg = (name: string) => new File(['jpeg'], name, { type: 'image/jpeg' });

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

  it('refuses a price above the limit of Room Service', async () => {
    const user = userEvent.setup();
    const createRoom = vi.fn();
    renderPage({ createRoom });

    await fillIn(user, '10000000001');
    await user.click(screen.getByRole('button', { name: 'Save room' }));

    expect(screen.getByText('Enter at most ₫10,000,000,000.')).toBeTruthy();
    expect(createRoom).not.toHaveBeenCalled();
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

  it('keeps picked photos until the room is saved, then uploads them to it in order', async () => {
    const user = userEvent.setup();
    const mock = createMockRoomService(0);
    const createRoom = vi.fn(mock.createRoom);
    const uploadRoomImage = vi.fn(mock.uploadRoomImage);
    const router = renderPage({ ...mock, createRoom, uploadRoomImage });

    await screen.findByRole('combobox', { name: /Property/ });
    await user.upload(screen.getByLabelText('Choose photos'), [jpeg('bed.jpg'), jpeg('lamp.jpg'), jpeg('desk.jpg')]);
    await user.click(screen.getByRole('button', { name: 'Remove photo 3' }));
    expect(screen.getAllByRole('button', { name: /^Remove photo/ })).toHaveLength(2);
    expect(uploadRoomImage).not.toHaveBeenCalled();

    await fillIn(user);
    await user.click(screen.getByRole('button', { name: 'Save room' }));

    await vi.waitFor(() => expect(router.state.location.pathname).toBe('/rooms'));
    const roomId = (await createRoom.mock.results[0].value).roomId;
    expect(uploadRoomImage.mock.calls.map(([id, file]) => [id, file.name])).toEqual([
      [roomId, 'bed.jpg'],
      [roomId, 'lamp.jpg'],
    ]);
    expect((await mock.getRoom(roomId)).images).toHaveLength(2);
  });

  it('opens Edit a room when a photo could not be uploaded, so the room is not saved twice', async () => {
    const user = userEvent.setup();
    const mock = createMockRoomService(0);
    const uploadRoomImage = vi.fn(mock.uploadRoomImage).mockRejectedValueOnce(new HttpError(503, null));
    const router = renderPage({ ...mock, uploadRoomImage });

    await screen.findByRole('combobox', { name: /Property/ });
    await user.upload(screen.getByLabelText('Choose photos'), [jpeg('bed.jpg'), jpeg('lamp.jpg')]);
    await fillIn(user);
    await user.click(screen.getByRole('button', { name: 'Save room' }));

    await vi.waitFor(() => expect(router.state.location.pathname).toMatch(/^\/rooms\/.+\/edit$/));
    expect(router.state.location.state).toEqual({
      notice: 'The room was added, but 1 of its 2 photos could not be uploaded. Add them again here.',
    });
    expect(uploadRoomImage).toHaveBeenCalledTimes(2);
  });
});
