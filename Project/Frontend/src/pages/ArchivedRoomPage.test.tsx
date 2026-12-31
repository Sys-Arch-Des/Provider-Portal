import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { RouterProvider, createMemoryRouter } from 'react-router';
import { describe, expect, it, vi } from 'vitest';
import { RoomServiceProvider, createMockRoomService, type RoomService } from '../features/rooms';
import { HttpError } from '../services/http/httpClient';
import { ArchivedRoomPage } from './ArchivedRoomPage';

function renderPage(overrides: Partial<RoomService> = {}) {
  const router = createMemoryRouter(
    [{ path: '/rooms/archived/:roomId', element: <ArchivedRoomPage /> }],
    { initialEntries: ['/rooms/archived/attic-twin'] },
  );
  render(
    <RoomServiceProvider service={{ ...createMockRoomService(0), ...overrides }}>
      <RouterProvider router={router} />
    </RoomServiceProvider>,
  );
}

describe('ArchivedRoomPage', () => {
  it('shows the room as it was when archived, read-only', async () => {
    renderPage();

    expect(await screen.findByRole('heading', { level: 1, name: 'Attic Twin' })).toBeTruthy();
    expect(screen.getByText('Archived 2 Nov 2026 · Closed for renovation')).toBeTruthy();
    expect(screen.getByText('Two single beds')).toBeTruthy();
    expect(screen.getByText('3 rooms')).toBeTruthy();
    expect(screen.getByText('₫850,000')).toBeTruthy();
    expect(screen.getByText('1 Jan 2026 – 31 Oct 2026')).toBeTruthy();
    expect(screen.getByText('Two single beds under the roof, with a skylight.')).toBeTruthy();
    expect(screen.getByRole('img', { name: 'Attic' })).toBeTruthy();
    expect(screen.getByText('Free Wi-Fi')).toBeTruthy();
    expect(screen.queryByText('Kitchen')).toBeNull();
    // Nothing to change or restore.
    expect(screen.queryByRole('button')).toBeNull();
    expect(screen.queryByRole('textbox')).toBeNull();
    expect(screen.getByRole('link', { name: '‹ Rooms' }).getAttribute('href')).toBe('/rooms?property=riverside');
  });

  it.each([
    ['a room that does not exist', () => createMockRoomService(0).getArchivedRoom('no-such-room')],
    ['another provider’s room',
      () => Promise.reject(new HttpError(403, { code: 'FORBIDDEN', message: '', retryable: false }))],
  ])('says that the room was not found for %s, without Try again', async (_, getArchivedRoom) => {
    renderPage({ getArchivedRoom });

    expect(await screen.findByRole('heading', { level: 1, name: 'Room not found' })).toBeTruthy();
    expect(screen.getByRole('link', { name: 'Go to Rooms' }).getAttribute('href')).toBe('/rooms');
    expect(screen.queryByRole('button', { name: 'Try again' })).toBeNull();
  });

  it('offers Try again when the room cannot be loaded', async () => {
    const user = userEvent.setup();
    const mock = createMockRoomService(0);
    const getArchivedRoom = vi.fn().mockRejectedValueOnce(new Error('503'))
      .mockImplementation((id: string) => mock.getArchivedRoom(id));
    renderPage({ getArchivedRoom });

    expect(await screen.findByText('This archived room could not be loaded.')).toBeTruthy();
    await user.click(screen.getByRole('button', { name: 'Try again' }));
    expect(await screen.findByRole('heading', { level: 1, name: 'Attic Twin' })).toBeTruthy();
  });
});
