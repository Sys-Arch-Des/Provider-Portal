import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { createMemoryRouter, RouterProvider } from 'react-router';
import { describe, expect, it, vi } from 'vitest';
import { routes } from '../../app/routes';
import { AccountError, type AccountService, type RegistrationResult } from './services/accountService';
import { createMockAccountService } from './services/accountService.mock';
import { validForm, withService } from './testing';

const LINK = '/activate?accountId=provider-1&version=1&token=secret';

function stubService() {
  return {
    register: vi.fn<AccountService['register']>(),
    activate: vi.fn<AccountService['activate']>(),
    resend: vi.fn<AccountService['resend']>(),
  };
}

function renderAt(path: string, service: AccountService) {
  const router = createMemoryRouter(routes, { initialEntries: [path] });
  render(<RouterProvider router={router} />, { wrapper: withService(service) });
  return router;
}

const heading = (name: string) => screen.findByRole('heading', { level: 1, name });
const click = (name: string) => userEvent.click(screen.getByRole('button', { name }));

async function register() {
  const user = userEvent.setup();
  await user.type(screen.getByLabelText('Company name'), validForm.companyName);
  await user.type(screen.getByLabelText('Address'), validForm.address);
  await user.selectOptions(screen.getByLabelText('Country of residence'), validForm.countryOfResidence);
  await user.type(screen.getByLabelText('Email'), validForm.email);
  await user.type(screen.getByLabelText('Phone'), validForm.phone);
  await user.type(screen.getByLabelText('Password', { exact: true }), validForm.password);
  await user.type(screen.getByLabelText('Repeat password'), validForm.confirmPassword);
  await user.click(screen.getByRole('button', { name: 'Create account' }));
}

describe('account pages with the mock', () => {
  it('registers and activates through the normal routes, then shows the sign-in layout', async () => {
    const router = renderAt('/register', createMockAccountService());

    await register();
    await heading('Turn on your account');
    await userEvent.click(screen.getByRole('link', { name: 'Open mock activation link' }));
    await screen.findByRole('button', { name: 'Turn on account' });
    await click('Turn on account');
    const title = await heading('Your account is on');
    await waitFor(() => expect(document.activeElement).toBe(title));
    await userEvent.click(screen.getByRole('link', { name: 'Sign in' }));

    expect(router.state.location.pathname).toBe('/sign-in');
    expect(await heading('Sign in to your property')).toBeTruthy();
    expect(screen.getByRole<HTMLButtonElement>('button', { name: 'Sign in' }).disabled).toBe(true);
    expect(screen.queryByRole('navigation', { name: 'Main' })).toBeNull();
  });
});

describe('register page', () => {
  it('moves focus to the first field that needs fixing', async () => {
    renderAt('/register', stubService());

    await click('Create account');

    expect(document.activeElement).toBe(screen.getByLabelText('Company name'));
  });

  it('describes the password field with its rules and its error', async () => {
    renderAt('/register', stubService());
    const rules = screen.getByRole('list');
    // Chrome reads an aria-label in a description instead of the text under it. The library used here does not.
    expect(rules.matches('[aria-label], [aria-labelledby]')).toBe(false);
    expect(rules.textContent).toContain('8 characters or more (not met)');
    const description = () => screen.getByLabelText('Password', { exact: true }).getAttribute('aria-describedby')!
      .split(' ').map((id) => document.getElementById(id));
    expect(description()).toEqual([rules]);

    await click('Create account');

    expect(description()).toEqual([rules, screen.getByText('Meet the password requirements.')]);
  });

  it('keeps focus on the button while sending, and shows no mock link with the real service', async () => {
    const service = stubService();
    let finish!: (result: RegistrationResult) => void;
    service.register.mockReturnValue(new Promise((resolve) => { finish = resolve; }));
    renderAt('/register', service);

    await register();
    const button = screen.getByRole<HTMLButtonElement>('button', { name: 'Creating account…' });
    expect(document.activeElement).toBe(button);
    expect(button.getAttribute('aria-disabled')).toBe('true');

    finish({ accountId: 'provider-1', status: 'PENDING_ACTIVATION' });
    await heading('Turn on your account');
    expect(screen.queryByRole('link', { name: 'Open mock activation link' })).toBeNull();
  });

  it('says when a new email was sent, and why one was not', async () => {
    const service = stubService();
    service.register.mockResolvedValue({ accountId: 'provider-1', status: 'PENDING_ACTIVATION' });
    service.resend
      .mockRejectedValueOnce(new AccountError(429, 'Wait one minute between activation emails.'))
      .mockResolvedValueOnce({ status: 'PENDING_ACTIVATION', sendId: 'send-1' });
    renderAt('/register', service);
    await register();
    await heading('Turn on your account');

    await click('Send it again');
    expect((await screen.findByRole('alert')).textContent).toBe('Wait one minute between activation emails.');
    await click('Send it again');
    expect((await screen.findByRole('status')).textContent).toBe('A new activation email was sent.');
    expect(screen.queryByRole('alert')).toBeNull();
  });

  it('goes back to the filled-in form when the email was wrong', async () => {
    const service = stubService();
    service.register.mockResolvedValue({ accountId: 'provider-1', status: 'PENDING_ACTIVATION' });
    renderAt('/register', service);
    await register();
    await heading('Turn on your account');

    await click('Wrong email? Go back');

    const title = await heading('Register your property');
    await waitFor(() => expect(document.activeElement).toBe(title));
    expect(screen.getByLabelText<HTMLInputElement>('Email').value).toBe(validForm.email);
    expect(screen.getByLabelText<HTMLInputElement>('Password', { exact: true }).value).toBe('');
  });

  it('sends a new activation email after going back and sending the same email again', async () => {
    const service = stubService();
    service.register
      .mockResolvedValueOnce({ accountId: 'provider-1', status: 'PENDING_ACTIVATION' })
      .mockRejectedValueOnce(new AccountError(409, 'A sign-in identifier is already in use.', [
        { field: 'email', message: 'This email is already registered.' },
      ], 'IDENTIFIER_IN_USE'));
    service.resend.mockResolvedValue({ status: 'PENDING_ACTIVATION', sendId: 'send-1' });
    renderAt('/register', service);
    await register();
    await heading('Turn on your account');
    await click('Wrong email? Go back');
    await userEvent.type(screen.getByLabelText('Password', { exact: true }), validForm.password);
    await userEvent.type(screen.getByLabelText('Repeat password'), validForm.confirmPassword);
    expect(screen.queryByRole('button', { name: 'Back to “Turn on your account”' })).toBeNull();
    await click('Create account');

    await userEvent.click(await screen.findByRole('button', { name: 'Back to “Turn on your account”' }));
    const title = await heading('Turn on your account');
    await waitFor(() => expect(document.activeElement).toBe(title));
    await click('Send it again');

    expect((await screen.findByRole('status')).textContent).toBe('A new activation email was sent.');
    expect(service.resend.mock.calls[0][0]).toEqual({
      accountId: 'provider-1',
      registrationKey: service.register.mock.calls[0][1],
    });
  });
});

describe('an account that was already turned on elsewhere', () => {
  it('shows that it is on after "Send it again"', async () => {
    const service = stubService();
    service.register.mockResolvedValue({ accountId: 'provider-1', status: 'PENDING_ACTIVATION' });
    service.resend.mockResolvedValue({ status: 'ACTIVE', sendId: 'send-1' });
    renderAt('/register', service);
    await register();
    await heading('Turn on your account');

    await click('Send it again');

    await heading('Your account is on');
  });

  it('shows that it is on after asking for a new link', async () => {
    const service = stubService();
    service.activate.mockRejectedValue(new AccountError(410, 'Expired.'));
    service.resend.mockResolvedValue({ status: 'ACTIVE', sendId: 'send-1' });
    renderAt(LINK, service);
    await click('Turn on account');
    await heading('This link has expired');

    await click('Send a new link');

    await heading('Your account is on');
  });
});

describe('activation page', () => {
  it('takes the token out of the address and still activates with it', async () => {
    const service = stubService();
    service.activate.mockResolvedValue({ status: 'ACTIVE' });
    const router = renderAt(LINK, service);

    await vi.waitFor(() => expect(router.state.location.search).toBe(''));
    expect(router.state.historyAction).toBe('REPLACE');
    await click('Turn on account');

    await heading('Your account is on');
    expect(service.activate).toHaveBeenCalledWith({ accountId: 'provider-1', version: 1, token: 'secret' });
  });

  it('offers a new link when the link has expired (410)', async () => {
    const service = stubService();
    service.activate.mockRejectedValue(new AccountError(410, 'Expired.'));
    service.resend
      .mockRejectedValueOnce(new AccountError(429, 'Wait one minute between activation emails.'))
      .mockResolvedValueOnce({ status: 'PENDING_ACTIVATION', sendId: 'send-1' });
    renderAt(LINK, service);

    await click('Turn on account');
    await heading('This link has expired');
    await click('Send a new link');
    expect((await screen.findByRole('alert')).textContent).toBe('Wait one minute between activation emails.');
    await click('Send a new link');

    await heading('Check your email');
    // The key stays until the request succeeds, so a retry never sends twice.
    expect(service.resend.mock.calls[1][1]).toBe(service.resend.mock.calls[0][1]);
  });

  it('says the link is not valid when the server does not know it (404)', async () => {
    const service = stubService();
    service.activate.mockRejectedValue(new AccountError(404, 'Unknown.'));
    renderAt(LINK, service);

    await click('Turn on account');

    await heading('This link is not valid');
  });

  it('can be tried again after any other failure', async () => {
    const service = stubService();
    service.activate.mockRejectedValueOnce(new Error('offline')).mockResolvedValueOnce({ status: 'ALREADY_ACTIVE' });
    renderAt(LINK, service);

    await click('Turn on account');
    expect((await screen.findByRole('alert')).textContent).toBe('Activation could not be completed. Try again.');
    await click('Turn on account');

    await heading('Your account is on');
  });

  it('shows the invalid-link screen for an incomplete link', async () => {
    renderAt('/activate?accountId=missing-token&version=1', stubService());

    await heading('This link is not valid');
    expect(screen.getByRole('link', { name: 'Back to registration' }).getAttribute('href')).toBe('/register');
  });
});
