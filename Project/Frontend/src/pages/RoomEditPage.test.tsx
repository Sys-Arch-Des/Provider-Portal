import { act, render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { RouterProvider, createMemoryRouter } from 'react-router';
import { describe, expect, it, vi } from 'vitest';
import { RoomServiceProvider, createMockRoomService, type RoomService } from '../features/rooms';
import { HttpError } from '../services/http/httpClient';
import { RoomEditPage } from './RoomEditPage';

const jpeg = (name: string) => new File(['jpeg'], name, { type: 'image/jpeg' });

function renderPage(overrides: Partial<RoomService> = {}, state?: unknown) {
  const router = createMemoryRouter(
    [
      { path: '/rooms/:roomId/edit', element: <RoomEditPage /> },
      { path: '/rooms', element: <p>rooms page</p> },
      { path: '/rooms/new', element: <input aria-label="New room name" /> },
    ],
    { initialEntries: [{ pathname: '/rooms/deluxe-double/edit', state }] },
  );
  render(
    <RoomServiceProvider service={{ ...createMockRoomService(0), ...overrides }}>
      <RouterProvider router={router} />
    </RoomServiceProvider>,
  );
  return router;
}

describe('RoomEditPage', () => {
  it('loads the room into the form', async () => {
    renderPage();
    expect(await screen.findByRole('heading', { level: 1, name: 'Deluxe Double' })).toBeTruthy();
    expect(screen.getByLabelText<HTMLInputElement>(/Room name/).value).toBe('Deluxe Double');
    expect(screen.getByRole<HTMLSelectElement>('combobox', { name: /Bed/ }).value).toBe('DOUBLE_BED');
  });

  it.each([
    ['a room that does not exist', new HttpError(404, { code: 'ROOM_NOT_FOUND', message: '', retryable: false })],
    ['an address that is not a room id', new HttpError(400, { code: 'VALIDATION_ERROR', message: '', retryable: false })],
    ['another provider’s room', new HttpError(403, { code: 'FORBIDDEN', message: '', retryable: false })],
  ])('says that the room was not found for %s, without Try again', async (_, error) => {
    renderPage({ getRoom: () => Promise.reject(error) });

    expect(await screen.findByRole('heading', { level: 1, name: 'Room not found' })).toBeTruthy();
    expect(screen.getByRole('link', { name: 'Go to Rooms' }).getAttribute('href')).toBe('/rooms');
    expect(screen.queryByRole('button', { name: 'Try again' })).toBeNull();
  });

  it('offers Try again when the room cannot be loaded', async () => {
    const user = userEvent.setup();
    const mock = createMockRoomService(0);
    const getRoom = vi.fn(mock.getRoom)
      .mockRejectedValueOnce(new HttpError(503, { code: 'TEMPORARILY_UNAVAILABLE', message: '', retryable: true }));
    renderPage({ getRoom });

    expect(await screen.findByText('This room could not be loaded.')).toBeTruthy();
    await user.click(screen.getByRole('button', { name: 'Try again' }));
    expect(await screen.findByRole('heading', { level: 1, name: 'Deluxe Double' })).toBeTruthy();
  });

  it('saves every field and returns to the rooms of the property', async () => {
    const user = userEvent.setup();
    const mock = createMockRoomService(0);
    const updateRoom = vi.fn(mock.updateRoom);
    const router = renderPage({ ...mock, updateRoom });
    const box = (name: RegExp) => screen.getByLabelText<HTMLInputElement>(name);
    const retype = async (name: RegExp, text: string) => {
      await user.clear(box(name));
      await user.type(box(name), text);
    };
    await screen.findByRole('heading', { level: 1, name: 'Deluxe Double' });

    await retype(/Room name/, 'Garden Twin');
    await user.selectOptions(screen.getByRole('combobox', { name: /Bed/ }), 'Two single beds');
    await retype(/Sleeps/, '3');
    await retype(/How many you have/, '4');
    await retype(/Price per night/, '990,000');
    await user.type(box(/Open for booking from/), '2027-02-01');
    await user.type(box(/Until/), '2027-06-30');
    await retype(/Description/, 'Faces the garden');
    await user.click(screen.getByRole('switch', { name: 'Open for booking' }));
    await user.click(screen.getByRole('button', { name: 'Kitchen' }));
    await user.click(screen.getByRole('button', { name: 'Free Wi-Fi' }));
    await user.click(screen.getByRole('button', { name: 'Save room' }));

    await screen.findByText('rooms page');
    expect(router.state.location.search).toBe('?property=riverside');
    expect(updateRoom).toHaveBeenCalledExactlyOnceWith('deluxe-double', 1, {
      name: 'Garden Twin', description: 'Faces the garden', roomType: 'SINGLE_TWIN_BED', maxGuests: 3, quantity: 4,
      pricePerNightMinor: 990_000, availableFrom: '2027-02-01', availableUntil: '2027-06-30', bookable: false,
      amenities: ['PRIVATE_BATHROOM', 'AIR_CONDITIONING', 'KITCHEN'],
    });
    expect(await mock.getRoom('deluxe-double')).toMatchObject({ name: 'Garden Twin', quantity: 4, version: 2 });
  });

  it('edits a price in the currency of the room', async () => {
    const user = userEvent.setup();
    const mock = createMockRoomService(0);
    const updateRoom = vi.fn(mock.updateRoom);
    const getRoom: RoomService['getRoom'] = async (id) => ({
      ...await mock.getRoom(id), pricePerNight: { amount: 8_550, currency: 'USD' },
    });
    renderPage({ ...mock, getRoom, updateRoom });

    const price = await screen.findByLabelText<HTMLInputElement>(/Price per night/);
    expect(price.value).toBe('85.50');
    await user.clear(price);
    await user.type(price, '90.25');
    expect(screen.getByText('$90.25 before any promotion.')).toBeTruthy();
    await user.click(screen.getByRole('button', { name: 'Save room' }));

    await screen.findByText('rooms page');
    expect(updateRoom.mock.calls[0][2].pricePerNightMinor).toBe(9_025);
  });

  it('shows the price limit in the currency of the room', async () => {
    const user = userEvent.setup();
    const mock = createMockRoomService(0);
    const updateRoom = vi.fn();
    const getRoom: RoomService['getRoom'] = async (id) => ({
      ...await mock.getRoom(id), pricePerNight: { amount: 8_550, currency: 'USD' },
    });
    renderPage({ ...mock, getRoom, updateRoom });

    const price = await screen.findByLabelText<HTMLInputElement>(/Price per night/);
    await user.clear(price);
    await user.type(price, '100,000,000.01{Enter}');

    expect(screen.getByText('Enter at most $100,000,000.')).toBeTruthy();
    expect(updateRoom).not.toHaveBeenCalled();
    await user.clear(price);
    await user.type(price, '100,000,000');
    expect(screen.queryByText('Enter at most $100,000,000.')).toBeNull();
  });

  it('shows a wrong value next to its field and does not save it', async () => {
    const user = userEvent.setup();
    const updateRoom = vi.fn();
    renderPage({ updateRoom });

    const quantity = await screen.findByLabelText<HTMLInputElement>(/How many you have/);
    await user.clear(quantity);
    await user.type(quantity, '0{Enter}');

    expect(quantity.getAttribute('aria-invalid')).toBe('true');
    expect(screen.getByText('Enter at least 1 room.')).toBeTruthy();
    expect(screen.getByRole<HTMLButtonElement>('button', { name: 'Save room' }).disabled).toBe(true);
    expect(updateRoom).not.toHaveBeenCalled();
  });

  it('shows what Room Service refuses next to its field and keeps the edit', async () => {
    const user = userEvent.setup();
    const updateRoom = vi.fn().mockRejectedValue(new HttpError(400, {
      code: 'VALIDATION_ERROR', message: 'quantity is not valid', retryable: false,
      fieldErrors: [{ field: 'quantity', message: 'is not valid' }],
    }));
    renderPage({ updateRoom });

    const quantity = await screen.findByLabelText<HTMLInputElement>(/How many you have/);
    await user.clear(quantity);
    await user.type(quantity, '99999999999');
    await user.click(screen.getByRole('button', { name: 'Save room' }));

    expect(await screen.findByText('Is not valid.')).toBeTruthy();
    expect(quantity.getAttribute('aria-invalid')).toBe('true');
    expect(quantity.value).toBe('99999999999');
  });

  it('does not overwrite an edit someone else saved, and loads theirs on request', async () => {
    const user = userEvent.setup();
    const mock = createMockRoomService(0);
    renderPage(mock);
    const name = await screen.findByLabelText<HTMLInputElement>(/Room name/);
    const { version, pricePerNight, availableFrom, availableUntil, ...room } = await mock.getRoom('deluxe-double');
    await mock.updateRoom('deluxe-double', version, {
      ...room, name: 'Their name', pricePerNightMinor: pricePerNight.amount,
      availableFrom: availableFrom ?? undefined, availableUntil: availableUntil ?? undefined,
    });

    await user.clear(name);
    await user.type(name, 'My name');
    await user.click(screen.getByRole('button', { name: 'Save room' }));

    expect(await screen.findByText(/Someone else changed this room/)).toBeTruthy();
    expect((await mock.getRoom('deluxe-double')).name).toBe('Their name');
    expect(name.value).toBe('My name');

    await user.click(screen.getByRole('button', { name: 'Load the latest version' }));
    expect(await screen.findByRole('heading', { level: 1, name: 'Their name' })).toBeTruthy();
    expect(screen.getByLabelText<HTMLInputElement>(/Room name/).value).toBe('Their name');
    expect(screen.queryByText(/Someone else changed this room/)).toBeNull();
  });

  it('saves after a photo was added, although the photo made a new version', async () => {
    const user = userEvent.setup();
    const mock = createMockRoomService(0);
    renderPage(mock);
    const name = await screen.findByLabelText<HTMLInputElement>(/Room name/);
    await user.upload(screen.getByLabelText('Choose photos'), jpeg('desk.jpg'));
    await vi.waitFor(() => expect(screen.getAllByRole('button', { name: /^Remove photo/ })).toHaveLength(3));

    await user.clear(name);
    await user.type(name, 'My name');
    await user.click(screen.getByRole('button', { name: 'Save room' }));

    await screen.findByText('rooms page');
    const saved = await mock.getRoom('deluxe-double');
    expect(saved).toMatchObject({ name: 'My name', version: 3 });
    expect(saved.images).toHaveLength(3);
  });

  it('a photo added after someone else’s edit does not hide that edit', async () => {
    const user = userEvent.setup();
    const mock = createMockRoomService(0);
    renderPage(mock);
    await screen.findByLabelText(/Room name/);
    const { version, pricePerNight, availableFrom, availableUntil, ...room } = await mock.getRoom('deluxe-double');
    await mock.updateRoom('deluxe-double', version, {
      ...room, quantity: 3, pricePerNightMinor: pricePerNight.amount,
      availableFrom: availableFrom ?? undefined, availableUntil: availableUntil ?? undefined,
    });
    await user.upload(screen.getByLabelText('Choose photos'), jpeg('desk.jpg'));
    await vi.waitFor(() => expect(screen.getAllByRole('button', { name: /^Remove photo/ })).toHaveLength(3));

    await user.click(screen.getByRole('button', { name: 'Save room' }));

    expect(await screen.findByText(/Someone else changed this room/)).toBeTruthy();
    expect((await mock.getRoom('deluxe-double')).quantity).toBe(3);
  });

  it.each([
    [new HttpError(403, null), 'This room is no longer yours or no longer exists.'],
    [new HttpError(503, null), 'The room can’t be saved right now. Try again in a moment.'],
    [new Error('network'), 'The room could not be saved. Try again.'],
  ])('says why saving failed (%s) and stays on the page', async (failure, message) => {
    const user = userEvent.setup();
    const router = renderPage({ updateRoom: vi.fn().mockRejectedValue(failure) });

    await user.click(await screen.findByRole('button', { name: 'Save room' }));

    expect((await screen.findByRole('alert')).textContent).toBe(message);
    expect(router.state.location.pathname).toBe('/rooms/deluxe-double/edit');
  });

  it('offers Try again when the room cannot be loaded', async () => {
    const user = userEvent.setup();
    const mock = createMockRoomService(0);
    const getRoom = vi.fn().mockRejectedValueOnce(new Error('503')).mockImplementation((id: string) => mock.getRoom(id));
    renderPage({ getRoom });

    expect(await screen.findByText('This room could not be loaded.')).toBeTruthy();
    await user.click(screen.getByRole('button', { name: 'Try again' }));
    expect(await screen.findByRole('heading', { level: 1, name: 'Deluxe Double' })).toBeTruthy();
  });

  it('asks before archiving, and Keep room changes nothing', async () => {
    const user = userEvent.setup();
    const archiveRoom = vi.fn();
    renderPage({ archiveRoom });
    await user.click(await screen.findByRole('button', { name: 'Archive room' }));

    const dialog = screen.getByRole('alertdialog', { name: 'Archive Deluxe Double?' });
    expect(within(dialog).getByText(/Guests won’t find it any more/)).toBeTruthy();
    await user.click(within(dialog).getByRole('button', { name: 'Keep room' }));

    expect(screen.queryByRole('alertdialog')).toBeNull();
    expect(archiveRoom).not.toHaveBeenCalled();
  });

  const archiveAndConfirm = async (user: ReturnType<typeof userEvent.setup>) => {
    await user.click(await screen.findByRole('button', { name: 'Archive room' }));
    await user.click(within(screen.getByRole('alertdialog')).getByRole('button', { name: 'Archive room' }));
  };

  it('archives the room once and returns to the rooms of the property', async () => {
    const user = userEvent.setup();
    let finish = () => {};
    const archiveRoom = vi.fn(() => new Promise<never>((resolve) => { finish = resolve as () => void; }));
    const router = renderPage({ archiveRoom });
    await archiveAndConfirm(user);

    expect(await screen.findByText(/Checking the room’s bookings/)).toBeTruthy();
    expect(screen.getByRole<HTMLButtonElement>('button', { name: 'Save room' }).disabled).toBe(true);
    await user.click(screen.getByRole('button', { name: 'Archive room' }));
    expect(screen.queryByRole('alertdialog')).toBeNull();
    finish();

    await screen.findByText('rooms page');
    expect(router.state.location.search).toBe('?property=riverside');
    expect(archiveRoom).toHaveBeenCalledExactlyOnceWith('deluxe-double');
  });

  it('a late archive answer does not take the provider away from the page they opened meanwhile', async () => {
    const user = userEvent.setup();
    let finish = () => {};
    const archiveRoom = vi.fn(() => new Promise<never>((resolve) => { finish = resolve as () => void; }));
    const router = renderPage({ archiveRoom });
    await archiveAndConfirm(user);
    await user.click(screen.getByRole('button', { name: 'Cancel' }));
    await screen.findByText('rooms page');
    await act(() => router.navigate('/rooms/new'));
    await user.type(screen.getByLabelText('New room name'), 'Garden Twin');

    await act(async () => finish());

    expect(router.state.location.pathname).toBe('/rooms/new');
    expect(screen.getByLabelText<HTMLInputElement>('New room name').value).toBe('Garden Twin');
  });

  it.each([
    [409, 'ROOM_HAS_BOOKINGS', /it has bookings that have not ended/],
    [409, 'ROOM_BEING_BOOKED', /a guest is booking it right now/],
    [409, 'VERSION_CONFLICT', /someone changed it at the same moment/],
    [503, 'TEMPORARILY_UNAVAILABLE', /its bookings can’t be checked right now/],
    [504, 'GATEWAY_TIMEOUT', /We don’t know if the room was archived/],
    [401, 'SESSION_NOT_RENEWED', /This room was not archived: your session could not be renewed/],
  ])('stays on the page and says why when archiving answers %i %s', async (status, code, text) => {
    const user = userEvent.setup();
    const archiveRoom = vi.fn().mockRejectedValue(new HttpError(status, { code, message: 'no', retryable: false }));
    const router = renderPage({ archiveRoom });
    await archiveAndConfirm(user);

    expect((await screen.findByRole('alert')).textContent).toMatch(text);
    expect(router.state.location.pathname).toBe('/rooms/deluxe-double/edit');
    expect(screen.getByRole<HTMLButtonElement>('button', { name: 'Save room' }).disabled).toBe(false);
  });

  it('uploads picked photos at once, after the ones the room has', async () => {
    const user = userEvent.setup();
    const mock = createMockRoomService(0);
    const uploadRoomImage = vi.fn(mock.uploadRoomImage);
    renderPage({ ...mock, uploadRoomImage });
    await screen.findByRole('heading', { level: 1, name: 'Deluxe Double' });

    await user.upload(screen.getByLabelText('Choose photos'), [jpeg('desk.jpg'), jpeg('view.jpg')]);

    await vi.waitFor(() => expect(screen.getAllByRole('button', { name: /^Remove photo/ })).toHaveLength(4));
    expect(uploadRoomImage.mock.calls.map(([roomId, file]) => [roomId, file.name])).toEqual([
      ['deluxe-double', 'desk.jpg'],
      ['deluxe-double', 'view.jpg'],
    ]);
    expect(screen.getByText(/Photos are saved as soon as you add or remove them/)).toBeTruthy();
  });

  it('removes a photo, and the next one becomes the cover', async () => {
    const user = userEvent.setup();
    const mock = createMockRoomService(0);
    const removeRoomImage = vi.fn(mock.removeRoomImage);
    renderPage({ ...mock, removeRoomImage });

    await user.click(await screen.findByRole('button', { name: 'Remove photo 1 (cover)' }));

    await vi.waitFor(() => expect(screen.getAllByRole('button', { name: /^Remove photo/ })).toHaveLength(1));
    expect(removeRoomImage).toHaveBeenCalledWith('deluxe-double', 'bed-0');
    expect(screen.getByRole('img', { name: 'Lamp' })).toBeTruthy();
  });

  it('refuses a file that is not a photo before uploading it', async () => {
    const user = userEvent.setup({ applyAccept: false });
    const uploadRoomImage = vi.fn();
    renderPage({ uploadRoomImage });
    await screen.findByRole('heading', { level: 1, name: 'Deluxe Double' });

    await user.upload(screen.getByLabelText('Choose photos'), new File(['x'], 'notes.txt', { type: 'text/plain' }));

    expect(screen.getByRole('alert').textContent).toBe('Use a JPEG, PNG or WebP image.');
    expect(uploadRoomImage).not.toHaveBeenCalled();
  });

  it('says why an upload failed and drops its tile', async () => {
    const user = userEvent.setup();
    renderPage({ uploadRoomImage: vi.fn().mockRejectedValue(new HttpError(503, null)) });
    await screen.findByRole('heading', { level: 1, name: 'Deluxe Double' });

    await user.upload(screen.getByLabelText('Choose photos'), jpeg('desk.jpg'));

    expect(await screen.findByText('Photos can’t be saved right now. Try again in a moment.')).toBeTruthy();
    expect(screen.getAllByRole('button', { name: /^Remove photo/ })).toHaveLength(2);
  });

  it('stops offering + Add at 10 photos', async () => {
    const user = userEvent.setup();
    renderPage();
    await screen.findByRole('heading', { level: 1, name: 'Deluxe Double' });

    await user.upload(screen.getByLabelText('Choose photos'), Array.from({ length: 9 }, (_, i) => jpeg(`p${i}.jpg`)));

    await vi.waitFor(() => expect(screen.getAllByRole('button', { name: /^Remove photo/ })).toHaveLength(10));
    expect(screen.queryByRole('button', { name: '+ Add' })).toBeNull();
    expect(screen.getByRole('alert').textContent).toBe('A room can have at most 10 photos.');
  });

  it('shows the message Add a room leaves when photos could not be uploaded', async () => {
    renderPage({}, { notice: 'The room was added, but its photos could not be uploaded. Add them again here.' });

    expect(await screen.findByText(/its photos could not be uploaded/)).toBeTruthy();
  });
});
