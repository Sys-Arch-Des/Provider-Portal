import { render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { RouterProvider, createMemoryRouter } from 'react-router';
import { describe, expect, it } from 'vitest';
import { ToastProvider } from '../components/common/Toast';
import { ProfileApiProvider, createMockProfileApi, type ProfileApi } from '../features/profile';
import { PasswordSignInPage } from './PasswordSignInPage';

function renderPage(overrides: Partial<ProfileApi> = {}) {
  const router = createMemoryRouter(
    [
      { path: '/profile/password', element: <PasswordSignInPage /> },
      { path: '/profile', element: <p>profile page</p> },
    ],
    { initialEntries: ['/profile/password'] },
  );
  render(
    <ProfileApiProvider api={{ ...createMockProfileApi(0), ...overrides }}>
      <ToastProvider>
        <RouterProvider router={router} />
      </ToastProvider>
    </ProfileApiProvider>,
  );
  return router;
}

describe('PasswordSignInPage', () => {
  it('shows the password, Google and the signed-in devices from Figma', async () => {
    renderPage();

    expect(screen.getByRole('heading', { level: 1, name: 'Password and sign-in' })).toBeTruthy();
    const password = await screen.findByText(/Changed on 3 Oct 2026\./);
    expect(password.textContent).toBe(
      'Changed on 3 Oct 2026. Sign in with front@lotusriverside.example or +84 905 123 456.',
    );
    expect(screen.getByRole('button', { name: 'Change password' })).toBeTruthy();
    expect(screen.getByText('Not connected. Connect it to sign in without a password.')).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Connect Google' })).toBeTruthy();

    expect(screen.getByText('MacBook · Chrome')).toBeTruthy();
    expect(screen.getByText('Signed in now')).toBeTruthy();
    expect(screen.getByText('Hoi An · 2 hours ago')).toBeTruthy();
    expect(screen.getByText('Da Nang · yesterday')).toBeTruthy();
    // The current device has no sign-out button.
    expect(screen.queryByRole('button', { name: 'Sign out MacBook · Chrome' })).toBeNull();
    expect(screen.getByText(/You stay signed in for 7 days on each device/)).toBeTruthy();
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

  it('signs out one device straight away', async () => {
    const user = userEvent.setup();
    renderPage();

    await user.click(await screen.findByRole('button', { name: 'Sign out Front desk PC · Edge' }));

    expect(await screen.findByText('Front desk PC · Edge is signed out.')).toBeTruthy();
    expect(screen.queryByText('Front desk PC · Edge')).toBeNull();
  });

  it('asks before signing out everywhere, then keeps only this device', async () => {
    const user = userEvent.setup();
    renderPage();

    await user.click(await screen.findByRole('button', { name: 'Sign out everywhere' }));
    const dialog = screen.getByRole('alertdialog', { name: 'Sign out everywhere?' });
    await user.click(within(dialog).getByRole('button', { name: 'Sign out everywhere' }));

    expect(await screen.findByText('Every other device is signed out.')).toBeTruthy();
    expect(screen.getByText('MacBook · Chrome')).toBeTruthy();
    expect(screen.queryByText('iPhone · Safari')).toBeNull();
    expect(screen.queryByRole('button', { name: 'Sign out everywhere' })).toBeNull();
  });

  it('does not offer a password to SSO accounts and says why', async () => {
    const base = createMockProfileApi(0);
    renderPage({
      getSignInSettings: async () => ({
        ...(await base.getSignInSettings()),
        authType: 'SSO',
        ssoProvider: 'GOOGLE',
        passwordChangedAt: null,
        googleConnected: true,
      }),
    });

    expect(await screen.findByText('You sign in with Google, so this account has no password to change.')).toBeTruthy();
    expect(screen.queryByRole('button', { name: 'Change password' })).toBeNull();
    expect(screen.queryByRole('button', { name: 'Connect Google' })).toBeNull();
    expect(screen.getByText('Connected. You sign in with Google.')).toBeTruthy();
  });

  it('shows an error with Try again when the settings cannot be loaded', async () => {
    const user = userEvent.setup();
    let fail = true;
    const base = createMockProfileApi(0);
    renderPage({
      getSignInSettings: (signal) => (fail ? Promise.reject(new TypeError('Failed to fetch')) : base.getSignInSettings(signal)),
    });

    expect((await screen.findByRole('alert')).textContent).toBe('We could not load your sign-in settings.');
    fail = false;
    await user.click(screen.getByRole('button', { name: 'Try again' }));
    expect(await screen.findByText('MacBook · Chrome')).toBeTruthy();
  });
});
