import { render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { RouterProvider, createMemoryRouter } from 'react-router';
import { describe, expect, it, vi } from 'vitest';
import { RoomServiceProvider, createMockRoomService, type RoomService } from '../features/rooms';
import { RoomEditPage } from './RoomEditPage';

function renderPage(overrides: Partial<RoomService> = {}) {
  const router = createMemoryRouter(
    [
      { path: '/rooms/:roomId/edit', element: <RoomEditPage /> },
      { path: '/rooms', element: <p>rooms page</p> },
    ],
    { initialEntries: ['/rooms/deluxe-double/edit'] },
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
});
