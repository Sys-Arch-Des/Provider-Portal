import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { RouterProvider, createMemoryRouter } from 'react-router';
import { afterEach, describe, expect, it, vi } from 'vitest';

afterEach(() => {
  vi.unstubAllEnvs();
  vi.unstubAllGlobals();
  vi.resetModules();
});

/** env.ts reads the setting once, so load the app again after changing it. */
async function openActivationLink(useMockApi: 'true' | 'false') {
  vi.stubEnv('VITE_USE_MOCK_API', useMockApi);
  vi.resetModules();
  const fetch = vi.fn<typeof globalThis.fetch>(async () => new Response('{"status":"ACTIVE"}', { status: 200 }));
  vi.stubGlobal('fetch', fetch);
  const { AppProviders } = await import('./AppProviders');
  const { routes } = await import('./routes');
  const router = createMemoryRouter(routes, { initialEntries: ['/activate?accountId=a&version=1&token=t'] });
  render(
    <AppProviders>
      <RouterProvider router={router} />
    </AppProviders>,
  );
  await userEvent.click(screen.getByRole('button', { name: 'Turn on account' }));
  return fetch;
}

describe('account service choice', () => {
  it('calls the backend when VITE_USE_MOCK_API is false', async () => {
    const fetch = await openActivationLink('false');

    await screen.findByRole('heading', { name: 'Your account is on' });
    expect(fetch.mock.calls.map(([url]) => url)).toEqual(['/api/account/activate']);
  });

  it('stays in the browser when VITE_USE_MOCK_API is true', async () => {
    const fetch = await openActivationLink('true');

    await screen.findByRole('heading', { name: 'This link is not valid' });
    expect(fetch).not.toHaveBeenCalled();
  });
});

describe('sign-in against a mocked backend', () => {
  const pair = (n: number) => Response.json({
    tokenType: 'Bearer', accessToken: `access-${n}`, accessExpiresAt: '2026-12-23T10:15:00Z',
    refreshToken: `refresh-${n}`, refreshExpiresAt: '2026-12-30T10:00:00Z',
  });
  const rejected = (code: string, message: string) =>
    Response.json({ error: { code, message, retryable: false, fieldErrors: [] } }, { status: 401 });

  /** Portal requests need the token that `accepted` names; the refresh endpoint answers with `refresh`. */
  async function openPortal(
    page: string,
    accepted: () => string,
    refresh: () => Response,
    data: (path: string, init?: RequestInit) => unknown = () => [],
  ) {
    vi.stubEnv('VITE_USE_MOCK_API', 'false');
    vi.resetModules();
    const fetch = vi.fn<typeof globalThis.fetch>(async (url, init) => {
      const path = String(url);
      if (path === '/api/v1/auth/login') {
        return String(init?.body).includes('Room2026!') ? pair(1) : rejected('SIGN_IN_REJECTED', 'Check your details.');
      }
      if (path === '/api/v1/auth/refresh') return refresh();
      const authorized = new Headers(init?.headers).get('Authorization') === `Bearer ${accepted()}`;
      return authorized ? Response.json(data(path, init)) : rejected('INVALID_SESSION', 'Sign in again.');
    });
    vi.stubGlobal('fetch', fetch);
    const { AppProviders } = await import('./AppProviders');
    const { routes } = await import('./routes');
    const router = createMemoryRouter(routes, { initialEntries: [page] });
    render(<AppProviders><RouterProvider router={router} /></AppProviders>);
    const calls = (path: string) => fetch.mock.calls.filter(([url]) => url === path);
    return { fetch, router, calls };
  }

  const openPromotions = (validAccess: string, refresh: () => Response) =>
    openPortal('/promotions', () => validAccess, refresh);

  async function signIn(password: string) {
    await userEvent.type(screen.getByLabelText('Email or phone'), 'frontdesk@example.com');
    await userEvent.clear(screen.getByLabelText('Password'));
    await userEvent.type(screen.getByLabelText('Password'), password);
    await userEvent.click(screen.getByRole('button', { name: 'Sign in' }));
  }

  it('asks for sign-in before any portal request, and refuses a wrong password', async () => {
    const { fetch, router } = await openPromotions('access-1', () => pair(2));

    expect(router.state.location.pathname).toBe('/sign-in');
    expect(fetch).not.toHaveBeenCalled();
    await signIn('wrong');

    expect((await screen.findByRole('alert')).textContent).toBe('Check your details.');
    expect(router.state.location.pathname).toBe('/sign-in');
  });

  it('renews an expired access token once for all requests and stays on the page', async () => {
    const { fetch, router, calls } = await openPromotions('access-2', () => pair(2));

    await signIn('Room2026!');
    await screen.findByRole('heading', { level: 1, name: 'Promotions' });

    await vi.waitFor(() => expect(
      fetch.mock.calls.some(([, init]) => new Headers(init?.headers).get('Authorization') === 'Bearer access-2'),
    ).toBe(true));
    expect(calls('/api/v1/auth/refresh')).toHaveLength(1);
    expect(JSON.parse(String(calls('/api/v1/auth/refresh')[0][1]?.body))).toEqual({ refreshToken: 'refresh-1' });
    expect(router.state.location.pathname).toBe('/promotions');
  });

  it.each([
    ['the refresh is rejected', () => rejected('INVALID_SESSION', 'Sign in again.')],
    ['the renewed token is rejected too', () => pair(2)],
  ])('returns to sign-in with a reason, and remembers the page, when %s', async (_name, refresh) => {
    const { router, calls } = await openPromotions('never', refresh);

    await signIn('Room2026!');

    expect((await screen.findByRole('status')).textContent).toBe('Your session has ended. Sign in again to continue.');
    expect(router.state.location.pathname).toBe('/sign-in');
    expect(calls('/api/v1/auth/refresh')).toHaveLength(1);
    expect(router.state.location.state).toEqual({ from: '/promotions' });

    await signIn('wrong');
    expect((await screen.findByRole('alert')).textContent).toBe('Check your details.');
    expect(screen.queryByRole('status')).toBeNull();
  });

  it('keeps an unsaved form open while the session cannot be renewed, then saves it', async () => {
    const profile = {
      accountId: 'a', version: 3, authType: 'LOCAL', ssoProvider: null, email: 'frontdesk@example.com',
      companyName: 'River Hotel', phoneCountryCode: '+84', phoneNumber: '912345678', countryOfResidence: 'VN',
      addressLine: '21 River Road', city: 'Hanoi', category: 'HOTEL', displayName: 'River Hotel', logo: null,
      editableFields: ['companyName', 'phone', 'countryOfResidence', 'addressLine', 'city', 'category'],
    };
    const profilePath = '/api/v1/providers/me/profile';
    let accepted = 'access-1';
    const refresh = vi.fn<() => Response>()
      .mockImplementationOnce(() => Response.json({
        // The Gateway's own words when a service does not answer in time. Here they would be wrong: only the refresh was sent.
        error: { code: 'GATEWAY_TIMEOUT', message: 'Your change may have been saved.', retryable: false, fieldErrors: [] },
      }, { status: 504 }))
      .mockImplementationOnce(() => { throw new TypeError('Failed to fetch'); })
      .mockImplementation(() => pair(2));
    const { router, calls } = await openPortal('/profile', () => accepted, refresh, (path, init) => {
      if (path === profilePath) return { ...profile, ...JSON.parse(String(init?.body ?? '{}')) };
      if (path.endsWith('/countries')) return [{ code: 'VN', name: 'Vietnam', dialCode: '+84' }];
      // The guest preview card. Without an answer it shows an alert of its own.
      if (path === '/api/v1/ratings/summary') return { overall: { average: null, count: 0 } };
      if (path === '/api/v1/branches') return [];
      return null;
    });
    await signIn('Room2026!');
    const company = await screen.findByLabelText<HTMLInputElement>(/^Company name/);
    await userEvent.clear(company);
    await userEvent.type(company, 'Lake Hotel');
    accepted = 'access-2'; // The access token expires while the provider types.

    await userEvent.click(screen.getByRole('button', { name: 'Save changes' }));
    expect((await screen.findByRole('alert')).textContent).toContain('nothing was sent');
    expect(router.state.location.pathname).toBe('/profile');
    expect(company.isConnected).toBe(true);
    expect(company.value).toBe('Lake Hotel');

    await userEvent.click(screen.getByRole('button', { name: 'Try again' }));
    expect((await screen.findByRole('alert')).textContent).toContain('nothing was sent');
    expect(company.value).toBe('Lake Hotel');
    expect(refresh).toHaveBeenCalledTimes(2);

    await userEvent.click(screen.getByRole('button', { name: 'Try again' }));
    await screen.findByText('Changes saved.');
    expect(company.value).toBe('Lake Hotel');
    expect(calls('/api/v1/auth/refresh').map(([, init]) => JSON.parse(String(init?.body)).refreshToken))
      .toEqual(['refresh-1', 'refresh-1', 'refresh-1']);
    const saves = calls(profilePath).filter(([, init]) => init?.method === 'PATCH');
    expect(new Set(saves.map(([, init]) => new Headers(init?.headers).get('Idempotency-Key'))).size).toBe(1);
  });

  it('returns to sign-in when a refresh whose answer was lost is refused the second time', async () => {
    const refresh = vi.fn<() => Response>()
      .mockImplementationOnce(() => { throw new TypeError('Failed to fetch'); })
      .mockImplementation(() => rejected('INVALID_SESSION', 'Sign in again.'));
    const { router } = await openPromotions('never', refresh);

    await signIn('Room2026!');
    await userEvent.click(await screen.findByRole('button', { name: 'Try again' }));

    expect((await screen.findByRole('status')).textContent).toBe('Your session has ended. Sign in again to continue.');
    expect(router.state.location.pathname).toBe('/sign-in');
  });

  it('keeps the tokens out of browser storage', async () => {
    await openPromotions('access-1', () => pair(2));

    await signIn('Room2026!');
    await screen.findByRole('heading', { level: 1, name: 'Promotions' });

    expect(localStorage.length + sessionStorage.length).toBe(0);
    expect(document.cookie).toBe('');
  });
});
