import { act, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { RouterProvider, createMemoryRouter } from 'react-router';
import { describe, expect, it } from 'vitest';
import {
  ProfileApiProvider,
  PropertyProfilePage,
  createMockProfileApi,
  type ProfileApi,
  type ProfileView,
} from '../features/profile';
import { AppLayout } from './AppLayout';

const base = createMockProfileApi(0);
const seed: ProfileView = {
  ...(await base.getProfile()),
  companyName: 'Sunrise Homestay',
  displayName: 'Sunrise Homestay',
  phoneNumber: '905123456',
  addressLine: '21 River Road',
  city: 'Da Nang',
};

/** Like the Account Service, the display name follows the company name. */
function accountApi(overrides: Partial<ProfileApi> = {}): ProfileApi {
  let profile = seed;
  return {
    ...base,
    getProfile: async () => profile,
    updateProfile: async (patch) => {
      profile = { ...profile, ...patch, version: profile.version + 1 };
      return (profile = { ...profile, displayName: profile.companyName });
    },
    ...overrides,
  };
}

function renderAt(path: string, api: ProfileApi) {
  const router = createMemoryRouter(
    [
      { path: 'outside', element: <p>Outside the portal</p> },
      {
        element: <AppLayout />,
        children: [
          { path: 'page', element: <p>Portal page</p> },
          { path: 'profile', element: <PropertyProfilePage /> },
        ],
      },
    ],
    { initialEntries: [path] },
  );
  render(
    <ProfileApiProvider api={api}>
      <RouterProvider router={router} />
    </ProfileApiProvider>,
  );
  return router;
}

const header = () => within(screen.getByRole('banner'));
const nameSlot = () => screen.getByRole('banner').querySelector('.ui-header__property');

describe('account name in the header', () => {
  it('shows the name of the signed-in account', async () => {
    renderAt('/page', accountApi());

    expect(await header().findByText('Sunrise Homestay')).toBeTruthy();
  });

  it('stays empty while the name loads', () => {
    renderAt('/page', accountApi({ getProfile: () => new Promise(() => {}) }));

    expect(nameSlot()?.textContent).toBe('');
  });

  it('stays empty when the name cannot be loaded, and the page still opens', async () => {
    renderAt('/page', accountApi({ getProfile: () => Promise.reject(new Error('offline')) }));

    expect(await screen.findByText('Portal page')).toBeTruthy();
    expect(nameSlot()?.textContent).toBe('');
  });

  it('shows the new name after the company name is saved', async () => {
    renderAt('/profile', accountApi());
    const companyName = await screen.findByLabelText(/Company name/);

    await userEvent.clear(companyName);
    await userEvent.type(companyName, 'Sunset Homestay');
    expect(header().getByText('Sunrise Homestay')).toBeTruthy();
    await userEvent.click(screen.getByRole('button', { name: 'Save changes' }));

    expect(await header().findByText('Sunset Homestay')).toBeTruthy();
  });

  it('does not show the previous account after leaving the portal and coming back', async () => {
    let answer: ReturnType<ProfileApi['getProfile']> = Promise.resolve(seed);
    const router = renderAt('/page', accountApi({ getProfile: () => answer }));
    await header().findByText('Sunrise Homestay');

    await act(() => router.navigate('/outside'));
    let resolveSecond: (profile: ProfileView) => void = () => {};
    answer = new Promise((resolve) => (resolveSecond = resolve));
    await act(() => router.navigate('/page'));
    expect(nameSlot()?.textContent).toBe('');

    resolveSecond({ ...seed, displayName: 'Lake House' });
    await waitFor(() => expect(nameSlot()?.textContent).toBe('Lake House'));
  });
});
