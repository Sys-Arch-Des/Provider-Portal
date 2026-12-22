import { render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { RouterProvider, createMemoryRouter } from 'react-router';
import { describe, expect, it, vi } from 'vitest';
import { ToastProvider } from '../components/common/Toast';
import { ProfileApiProvider, createMockProfileApi, type ProfileApi, type ProfileView } from '../features/profile';
import { PasswordSignInPage } from './PasswordSignInPage';

/** The mock profile, with a saved phone and any other changes the test needs. */
function apiWith(changes: Partial<ProfileView> = {}, overrides: Partial<ProfileApi> = {}): ProfileApi {
  const base = createMockProfileApi(0);
  return {
    ...base,
    getProfile: async (signal) => ({ ...(await base.getProfile(signal)), phoneNumber: '905123456', ...changes }),
    ...overrides,
  };
}

function renderPage(api: ProfileApi = apiWith()) {
  const router = createMemoryRouter(
    [
      { path: '/profile/password', element: <PasswordSignInPage /> },
      { path: '/profile', element: <p>profile page</p> },
    ],
    { initialEntries: ['/profile/password'] },
  );
  render(
    <ProfileApiProvider api={api}>
      <ToastProvider>
        <RouterProvider router={router} />
      </ToastProvider>
    </ProfileApiProvider>,
  );
  return router;
}

describe('PasswordSignInPage', () => {
  it('shows the Password and Google rows from the profile', async () => {
    renderPage();

    expect(screen.getByRole('heading', { level: 1, name: 'Password and sign-in' })).toBeTruthy();
    const password = await screen.findByText(/Sign in with front@lotusriverside\.example/);
    expect(password.textContent).toBe('Sign in with front@lotusriverside.example or +84 905 123 456.');
    expect(screen.getByRole('button', { name: 'Change password' })).toBeTruthy();
    expect(screen.getByText('Not connected. Connect it to sign in without a password.')).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Connect Google' })).toBeTruthy();
  });

  it('has no devices section and uses no sign-in or session endpoint (review option A)', async () => {
    const getProfile = vi.fn(apiWith().getProfile);
    renderPage(apiWith({}, { getProfile }));

    await screen.findByRole('button', { name: 'Change password' });
    expect(screen.queryByText('Where you’re signed in')).toBeNull();
    expect(screen.queryByRole('button', { name: /Sign out/ })).toBeNull();
    expect(getProfile).toHaveBeenCalledTimes(1);
  });

  it('leaves out "or phone" when no phone is saved', async () => {
    renderPage(apiWith({ phoneNumber: '' }));
    const password = await screen.findByText(/Sign in with/);
    expect(password.textContent).toBe('Sign in with front@lotusriverside.example.');
  });

  it('marks this page in the side nav, and both links lead back to the profile', async () => {
    const user = userEvent.setup();
    const router = renderPage();

    const nav = screen.getByRole('navigation', { name: 'Profile' });
    expect(within(nav).getByRole('link', { name: 'Password and sign-in' }).getAttribute('aria-current')).toBe('page');
    expect(within(nav).getByRole('link', { name: 'Property profile' }).getAttribute('aria-current')).toBeNull();

    const backLinks = screen.getAllByRole('link', { name: /Property profile/ });
    expect(backLinks).toHaveLength(2);
    await user.click(backLinks[0]);
    expect(router.state.location.pathname).toBe('/profile');
  });

  it('says "not available yet" for the flows that have no screen', async () => {
    const user = userEvent.setup();
    renderPage();

    await user.click(await screen.findByRole('button', { name: 'Change password' }));
    expect(await screen.findByText('Changing the password is not available yet.')).toBeTruthy();
    await user.click(screen.getByRole('button', { name: 'Connect Google' }));
    expect(await screen.findByText('Connecting Google is not available yet.')).toBeTruthy();
  });

  it('does not offer a password to Google SSO accounts and says why', async () => {
    renderPage(apiWith({ authType: 'SSO', ssoProvider: 'GOOGLE' }));

    expect(await screen.findByText('You sign in with Google, so this account has no password to change.')).toBeTruthy();
    expect(screen.queryByRole('button', { name: 'Change password' })).toBeNull();
    expect(screen.queryByRole('button', { name: 'Connect Google' })).toBeNull();
    expect(screen.getByText('Connected. You sign in with Google.')).toBeTruthy();
  });

  it('shows Google as not connected, with no button, for other SSO accounts', async () => {
    renderPage(apiWith({ authType: 'SSO', ssoProvider: 'MICROSOFT' }));

    expect(await screen.findByText('You sign in with Microsoft, so this account has no password to change.')).toBeTruthy();
    expect(screen.getByText('Not connected.')).toBeTruthy();
    expect(screen.queryByRole('button', { name: 'Connect Google' })).toBeNull();
  });

  it('shows an error with Try again when the profile cannot be loaded', async () => {
    const user = userEvent.setup();
    let fail = true;
    const ok = apiWith();
    renderPage(apiWith({}, { getProfile: (signal) => (fail ? Promise.reject(new TypeError('Failed to fetch')) : ok.getProfile(signal)) }));

    expect((await screen.findByRole('alert')).textContent).toBe('We could not load your sign-in settings.');
    fail = false;
    await user.click(screen.getByRole('button', { name: 'Try again' }));
    expect(await screen.findByRole('button', { name: 'Change password' })).toBeTruthy();
  });
});
