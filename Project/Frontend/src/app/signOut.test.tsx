// The "Sign out" button on the Profile page (PP-LOGIN-M03), with the real app and a mocked backend.
import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { RouterProvider, createMemoryRouter } from 'react-router';
import { afterEach, describe, expect, it, vi } from 'vitest';

const PROFILE = {
  accountId: 'a', version: 3, authType: 'LOCAL', ssoProvider: null, email: 'frontdesk@example.com',
  companyName: 'River Hotel', phoneCountryCode: '+84', phoneNumber: '912345678', countryOfResidence: 'VN',
  addressLine: '21 River Road', city: 'Hanoi', category: 'HOTEL', displayName: 'River Hotel', logo: null,
  editableFields: ['companyName', 'phone', 'countryOfResidence', 'addressLine', 'city', 'category'],
};
const LOGOUT = '/api/v1/auth/logout';
const signedOut = () => new Response(null, { status: 204 });
const failed = (status: number, retryable: boolean) => Response.json(
  { error: { code: 'FAILED', message: 'From the server.', retryable, fieldErrors: [] } }, { status });

afterEach(() => {
  vi.unstubAllEnvs();
  vi.unstubAllGlobals();
  vi.resetModules();
});

/** Signs in and opens the Profile page. `logout` answers the sign-out call. */
async function openProfile(logout: () => Response | Promise<Response>) {
  vi.stubEnv('VITE_USE_MOCK_API', 'false');
  vi.resetModules();
  const fetch = vi.fn<typeof globalThis.fetch>(async (url) => {
    const path = String(url);
    if (path === '/api/v1/auth/login') return Response.json({ accessToken: 'access-1', refreshToken: 'refresh-1' });
    if (path === LOGOUT) return logout();
    if (path === '/api/v1/providers/me/profile') return Response.json(PROFILE);
    if (path.endsWith('/countries')) return Response.json([{ code: 'VN', name: 'Vietnam', dialCode: '+84' }]);
    // The guest preview card. Without an answer it shows an alert of its own.
    if (path === '/api/v1/ratings/summary') return Response.json({ overall: { average: null, count: 0 } });
    if (path === '/api/v1/branches') return Response.json([]);
    return Response.json(null);
  });
  vi.stubGlobal('fetch', fetch);
  const { AppProviders } = await import('./AppProviders');
  const { routes } = await import('./routes');
  const router = createMemoryRouter(routes, { initialEntries: ['/profile'] });
  render(<AppProviders><RouterProvider router={router} /></AppProviders>);
  await signIn();
  await screen.findByRole('heading', { level: 1, name: 'Property profile' });
  return { router, logouts: () => fetch.mock.calls.filter(([url]) => url === LOGOUT) };
}

async function signIn() {
  await userEvent.type(screen.getByLabelText('Email or phone'), 'frontdesk@example.com');
  await userEvent.type(screen.getByLabelText('Password'), 'Room2026!');
  await userEvent.click(screen.getByRole('button', { name: 'Sign in' }));
}

const signOutButton = () => screen.getByRole('button', { name: 'Sign out' });
const signInHeading = () => screen.findByRole('heading', { name: 'Sign in to your property' });

describe('Sign out', () => {
  it('ends the session on the server and opens sign-in', async () => {
    const { router, logouts } = await openProfile(signedOut);

    await userEvent.click(signOutButton());

    await signInHeading();
    expect(logouts().map(([, init]) => [init?.method, JSON.parse(String(init?.body))]))
      .toEqual([['POST', { refreshToken: 'refresh-1' }]]);
    expect(router.state.location.pathname).toBe('/sign-in');
    expect(screen.queryByText(/Your session has ended/)).toBeNull();
    await router.navigate('/bookings');
    await vi.waitFor(() => expect(router.state.location.pathname).toBe('/sign-in'));
  });

  it('starts the next sign-in at the portal home, not at the page that was open', async () => {
    const { router } = await openProfile(signedOut);
    await userEvent.click(signOutButton());
    await signInHeading();

    await signIn();

    await vi.waitFor(() => expect(router.state.location.pathname).toBe('/bookings'));
  });

  it('opens sign-in when the server has already ended the session', async () => {
    const { router } = await openProfile(() => failed(401, false));

    await userEvent.click(signOutButton());

    await signInHeading();
    expect(router.state.location.pathname).toBe('/sign-in');
  });

  it.each([
    ['the server is unavailable', () => failed(503, true)],
    ['no answer arrives', () => { throw new TypeError('Failed to fetch'); }],
  ])('stays on the page and says so when %s, and works on the next try', async (_name, fail) => {
    const logout = vi.fn<() => Response>().mockImplementationOnce(fail).mockImplementation(signedOut);
    const { router, logouts } = await openProfile(logout);
    await userEvent.type(screen.getByLabelText('City'), ' West');

    await userEvent.click(signOutButton());

    expect((await screen.findByRole('alert')).textContent).toBe(
      'We could not finish signing you out. Try again. If it keeps failing, close this tab to end the session here.');
    expect(router.state.location.pathname).toBe('/profile');
    expect(screen.getByLabelText<HTMLInputElement>('City').value).toBe('Hanoi West');

    await userEvent.click(signOutButton());
    await signInHeading();
    expect(logouts()).toHaveLength(2);
  });

  it('clears the message while it tries again', async () => {
    const logout = vi.fn<() => Response | Promise<Response>>()
      .mockImplementationOnce(() => failed(503, true))
      .mockReturnValue(new Promise(() => {}));
    await openProfile(logout);

    await userEvent.click(signOutButton());
    await screen.findByRole('alert');
    await userEvent.click(signOutButton());

    expect(screen.queryByRole('alert')).toBeNull();
  });

  it('sends one request while signing out, and keeps focus on the button', async () => {
    let finish!: (response: Response) => void;
    const { logouts } = await openProfile(() => new Promise((resolve) => { finish = resolve; }));

    await userEvent.click(signOutButton());
    const busy = screen.getByRole('button', { name: 'Signing out…' });
    expect(busy.getAttribute('aria-disabled')).toBe('true');
    expect(document.activeElement).toBe(busy);
    await userEvent.click(busy);

    expect(logouts()).toHaveLength(1);
    finish(signedOut());
    await signInHeading();
  });
});
