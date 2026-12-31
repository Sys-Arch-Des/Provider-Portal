import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { createMemoryRouter, RouterProvider } from 'react-router';
import { describe, expect, it } from 'vitest';
import { RequireSession, SignInPage } from './index';
import { AccountError, readActivationLink, type AccountService, type SessionTokens } from './services/accountService';
import { createMockAccountService } from './services/accountService.mock';
import { stubService, validForm, withService } from './testing';

const TOKENS: SessionTokens = { accessToken: 'access', refreshToken: 'refresh' };

function renderAt(path: string, service: AccountService) {
  const router = createMemoryRouter([
    { path: '/sign-in', element: <SignInPage /> },
    { element: <RequireSession />, children: [{ path: '*', element: <h1>Portal</h1> }] },
  ], { initialEntries: [path] });
  render(<RouterProvider router={router} />, { wrapper: withService(service) });
  return router;
}

const identifier = () => screen.getByLabelText<HTMLInputElement>('Email or phone');
const password = () => screen.getByLabelText<HTMLInputElement>('Password');
const submit = () => userEvent.click(screen.getByRole('button', { name: 'Sign in' }));

async function signIn(name = 'frontdesk@example.com') {
  await userEvent.type(identifier(), name);
  await userEvent.type(password(), 'Room2026!');
  await submit();
}

describe('sign-in page', () => {
  it('sends a signed-out visitor to sign-in and back to the page they asked for', async () => {
    const service = stubService();
    service.signIn.mockResolvedValue(TOKENS);
    const router = renderAt('/rooms/deluxe/edit?tab=photos#top', service);

    expect(router.state.location.pathname).toBe('/sign-in');
    expect(screen.queryByRole('heading', { name: 'Portal' })).toBeNull();
    await signIn();

    await screen.findByRole('heading', { name: 'Portal' });
    const { pathname, search, hash } = router.state.location;
    expect(pathname + search + hash).toBe('/rooms/deluxe/edit?tab=photos#top');
    expect(service.signIn).toHaveBeenCalledWith({ identifier: 'frontdesk@example.com', password: 'Room2026!' });
  });

  it('stays in the portal when the address starts with two slashes', async () => {
    const service = stubService();
    service.signIn.mockResolvedValue(TOKENS);
    const router = renderAt('//example.com/rooms?tab=photos', service);

    await signIn();

    await screen.findByRole('heading', { name: 'Portal' });
    expect(router.state.location.pathname + router.state.location.search).toBe('/example.com/rooms?tab=photos');
  });

  it('opens the portal home after a direct visit', async () => {
    const service = stubService();
    service.signIn.mockResolvedValue(TOKENS);
    const router = renderAt('/sign-in', service);

    await signIn();

    await screen.findByRole('heading', { name: 'Portal' });
    expect(router.state.location.pathname).toBe('/');
  });

  it.each([
    [' +84 905 123 456 ', '+84905123456'],
    ['+84 (90) 512-3456', '+84905123456'],
    ['0905 123 456', '+84905123456'],
    ['(202) 555-0123', '+12025550123'],
    ['+44 20 7946 0958', '+442079460958'],
  ])('sends the phone number %s as %s', async (typed, sent) => {
    const service = stubService();
    service.signIn.mockResolvedValue(TOKENS);
    renderAt('/sign-in', service);

    await signIn(typed);

    expect(service.signIn.mock.calls[0][0].identifier).toBe(sent);
  });

  it.each(['0905 123', '555-0123', 'frontdesk'])('refuses %s before sending anything', async (typed) => {
    const service = stubService();
    renderAt('/sign-in', service);

    await signIn(typed);

    expect(screen.getByText('Enter an email address or a full phone number, for example 0905 123 456 or +84 905 123 456.'))
      .toBeTruthy();
    expect(document.activeElement).toBe(identifier());
    expect(service.signIn).not.toHaveBeenCalled();
  });

  it('signs in with the local number used to register', async () => {
    const service = createMockAccountService();
    const { accountId } = await service.register({ ...validForm, phone: '0905 123 456' }, 'registration-key');
    const link = new URL(service.previewActivation!(accountId)!, 'http://localhost').searchParams;
    await service.activate(readActivationLink(link)!);
    renderAt('/sign-in', service);

    await signIn('0905 123 456');

    await screen.findByRole('heading', { name: 'Portal' });
  });

  it('sends an email address without the spaces around it, and keeps its dash', async () => {
    const service = stubService();
    service.signIn.mockResolvedValue(TOKENS);
    renderAt('/sign-in', service);

    await signIn(' front-desk@example.com ');

    expect(service.signIn.mock.calls[0][0].identifier).toBe('front-desk@example.com');
  });

  it('asks for missing details without calling the service, and focuses the first one', async () => {
    const service = stubService();
    renderAt('/sign-in', service);

    await submit();

    expect(screen.getByText('Enter your email address or phone number.')).toBeTruthy();
    expect(screen.getByText('Enter your password.')).toBeTruthy();
    expect(document.activeElement).toBe(identifier());
    expect(service.signIn).not.toHaveBeenCalled();
  });

  it('shows why the server refused and lets the provider try again', async () => {
    const service = stubService();
    service.signIn
      .mockRejectedValueOnce(new AccountError(401, 'Check your details.', [], 'SIGN_IN_REJECTED'))
      .mockRejectedValueOnce(new Error('offline'))
      .mockResolvedValueOnce(TOKENS);
    const router = renderAt('/sign-in', service);

    await signIn();
    expect((await screen.findByRole('alert')).textContent).toBe('Check your details.');
    expect(router.state.location.pathname).toBe('/sign-in');
    await submit();
    expect((await screen.findByRole('alert')).textContent).toBe('Sign-in could not be completed. Try again.');
    await submit();

    await screen.findByRole('heading', { name: 'Portal' });
  });

  it('clears a message when the provider changes a field or submits again', async () => {
    const service = stubService();
    service.signIn.mockRejectedValue(new AccountError(401, 'Check your details.', [], 'SIGN_IN_REJECTED'));
    renderAt('/sign-in', service);

    await submit();
    await userEvent.type(password(), 'Room2026!');
    expect(screen.queryByText('Enter your password.')).toBeNull();

    await userEvent.type(identifier(), 'frontdesk@example.com');
    await submit();
    await screen.findByRole('alert');
    await userEvent.type(password(), 'x');
    expect(screen.queryByRole('alert')).toBeNull();

    await submit();
    await screen.findByRole('alert');
    service.signIn.mockReturnValue(new Promise(() => {}));
    await submit();
    expect(screen.queryByRole('alert')).toBeNull();
  });

  it('sends one request while the first is still running', async () => {
    const service = stubService();
    let finish!: (tokens: SessionTokens) => void;
    service.signIn.mockReturnValue(new Promise((resolve) => { finish = resolve; }));
    renderAt('/sign-in', service);

    await signIn();
    const button = screen.getByRole('button', { name: 'Signing in…' });
    expect(button.getAttribute('aria-disabled')).toBe('true');
    expect(document.activeElement).toBe(button);
    await userEvent.click(button);
    await userEvent.type(password(), 'x');
    expect(password().value).toBe('Room2026!');
    finish(TOKENS);

    await screen.findByRole('heading', { name: 'Portal' });
    expect(service.signIn).toHaveBeenCalledOnce();
  });

  it('offers the demo account only with the mock', async () => {
    renderAt('/sign-in', createMockAccountService());

    await userEvent.click(screen.getByRole('button', { name: 'Fill in the demo account' }));
    await submit();

    await screen.findByRole('heading', { name: 'Portal' });
  });

  it('shows no demo account with the real service', () => {
    renderAt('/sign-in', stubService());

    expect(screen.queryByRole('button', { name: 'Fill in the demo account' })).toBeNull();
  });
});
