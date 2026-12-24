import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { RouterProvider, createMemoryRouter } from 'react-router';
import { describe, expect, it, vi } from 'vitest';
import { RoomServiceProvider, createMockRoomService, type RoomService } from '../features/rooms';
import { HttpError } from '../services/http/httpClient';
import { PropertyNewPage } from './PropertyNewPage';

function renderPage(overrides: Partial<RoomService> = {}) {
  const service: RoomService = { ...createMockRoomService(0), ...overrides };
  const router = createMemoryRouter(
    [
      { path: '/rooms/properties/new', element: <PropertyNewPage /> },
      { path: '/rooms', element: <p>rooms page</p> },
    ],
    { initialEntries: ['/rooms/properties/new'] },
  );
  render(
    <RoomServiceProvider service={service}>
      <RouterProvider router={router} />
    </RoomServiceProvider>,
  );
  return { router, service };
}

async function fillIn(user: ReturnType<typeof userEvent.setup>) {
  await user.type(screen.getByLabelText(/Property name/), 'Lotus Riverside, Old Town');
  await user.type(screen.getByLabelText(/Street/), 'Tran Phu Street');
  await user.type(screen.getByLabelText(/District/), 'Minh An');
  await user.selectOptions(await screen.findByRole('combobox', { name: /City/ }), 'Da Nang');
}

describe('PropertyNewPage', () => {
  it('saves the property and opens its tab on Rooms', async () => {
    const user = userEvent.setup();
    const createBranch = vi.fn(createMockRoomService(0).createBranch);
    const { router } = renderPage({ createBranch });

    await fillIn(user);
    expect(screen.getByLabelText<HTMLInputElement>(/Country/).value).toBe('Vietnam');
    await user.click(screen.getByRole('button', { name: 'Save property' }));

    expect(createBranch).toHaveBeenCalledWith({
      name: 'Lotus Riverside, Old Town', addressLine: 'Tran Phu Street', district: 'Minh An', cityCode: 'da-nang',
    });
    expect(router.state.location.pathname).toBe('/rooms');
    expect(router.state.location.search).toMatch(/^\?property=branch-/);
  });

  it('says what is missing and sends nothing', async () => {
    const user = userEvent.setup();
    const createBranch = vi.fn();
    renderPage({ createBranch });

    await screen.findByRole('option', { name: 'Da Nang' });
    await user.click(screen.getByRole('button', { name: 'Save property' }));

    expect(screen.getByText('Enter the property name.')).toBeTruthy();
    expect(screen.getByText('Enter the street.')).toBeTruthy();
    expect(screen.getByText('Choose a city.')).toBeTruthy();
    expect(createBranch).not.toHaveBeenCalled();
  });

  it('keeps the form and shows the error when saving fails', async () => {
    const user = userEvent.setup();
    const { router } = renderPage({ createBranch: () => Promise.reject(new HttpError(422, null)) });

    await fillIn(user);
    await user.click(screen.getByRole('button', { name: 'Save property' }));

    expect(await screen.findByText('This city is not one RoomScanner lists. Choose another city.')).toBeTruthy();
    expect(router.state.location.pathname).toBe('/rooms/properties/new');
    expect(screen.getByLabelText<HTMLInputElement>(/Property name/).value).toBe('Lotus Riverside, Old Town');
  });

  it('offers Try again when the cities cannot be loaded', async () => {
    const user = userEvent.setup();
    const mock = createMockRoomService(0);
    const listCities = vi.fn().mockRejectedValueOnce(new Error('503')).mockImplementation(() => mock.listCities());
    renderPage({ listCities });

    expect(await screen.findByText('The cities could not be loaded.')).toBeTruthy();
    await user.click(screen.getByRole('button', { name: 'Try again' }));
    expect(await screen.findByRole('option', { name: 'Da Nang' })).toBeTruthy();
  });

  it('Cancel goes back to Rooms', async () => {
    const user = userEvent.setup();
    const { router } = renderPage();
    await user.click(screen.getByRole('button', { name: 'Cancel' }));
    expect(router.state.location.pathname).toBe('/rooms');
  });
});
