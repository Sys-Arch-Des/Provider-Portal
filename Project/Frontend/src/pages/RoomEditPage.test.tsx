import { render, screen, within } from '@testing-library/react';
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
    renderPage();
    await user.click(await screen.findByRole('button', { name: 'Archive room' }));

    const dialog = screen.getByRole('alertdialog', { name: 'Archive Deluxe Double?' });
    expect(within(dialog).getByText(/Guests won’t find it any more/)).toBeTruthy();
    await user.click(within(dialog).getByRole('button', { name: 'Keep room' }));

    expect(screen.queryByRole('alertdialog')).toBeNull();
    expect(screen.queryByText(/waiting for Booking Service/)).toBeNull();
  });

  it('says archiving is waiting for Booking Service after Archive room is confirmed', async () => {
    const user = userEvent.setup();
    const router = renderPage();
    await user.click(await screen.findByRole('button', { name: 'Archive room' }));
    await user.click(within(screen.getByRole('alertdialog')).getByRole('button', { name: 'Archive room' }));

    expect(await screen.findByText(/archiving is waiting for Booking Service/)).toBeTruthy();
    expect(router.state.location.pathname).toBe('/rooms/deluxe-double/edit');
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
