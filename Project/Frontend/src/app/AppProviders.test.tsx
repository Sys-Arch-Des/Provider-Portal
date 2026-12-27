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
