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

  /** Only `validAccess` opens portal data; the refresh endpoint answers with `refresh`. */
  async function openPromotions(validAccess: string, refresh: () => Response) {
    vi.stubEnv('VITE_USE_MOCK_API', 'false');
    vi.resetModules();
    const fetch = vi.fn<typeof globalThis.fetch>(async (url, init) => {
      const path = String(url);
      if (path === '/api/v1/auth/login') {
        return String(init?.body).includes('Room2026!') ? pair(1) : rejected('SIGN_IN_REJECTED', 'Check your details.');
      }
      if (path === '/api/v1/auth/refresh') return refresh();
      const authorized = new Headers(init?.headers).get('Authorization') === `Bearer ${validAccess}`;
      return authorized ? Response.json([]) : rejected('INVALID_SESSION', 'Sign in again.');
    });
    vi.stubGlobal('fetch', fetch);
    const { AppProviders } = await import('./AppProviders');
    const { routes } = await import('./routes');
    const router = createMemoryRouter(routes, { initialEntries: ['/promotions'] });
    render(<AppProviders><RouterProvider router={router} /></AppProviders>);
    const calls = (path: string) => fetch.mock.calls.filter(([url]) => url === path);
    return { fetch, router, calls };
  }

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

  it('keeps the tokens out of browser storage', async () => {
    await openPromotions('access-1', () => pair(2));

    await signIn('Room2026!');
    await screen.findByRole('heading', { level: 1, name: 'Promotions' });

    expect(localStorage.length + sessionStorage.length).toBe(0);
    expect(document.cookie).toBe('');
  });
});
