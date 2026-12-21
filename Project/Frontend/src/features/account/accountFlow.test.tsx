import { act, render, renderHook, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { createMemoryRouter, RouterProvider } from 'react-router';
import { describe, expect, it, vi } from 'vitest';
import { routes } from '../../app/routes';
import { AccountError, readActivationLink, type AccountService } from './accountService';
import { createMockAccountService } from './mockAccountService';
import { type RegistrationForm, type RegistrationField } from './registration';
import { useRegisterForm } from './useRegisterForm';

const form: RegistrationForm = {
  companyName: 'River Hotel',
  address: '21 River Road',
  countryOfResidence: 'VN',
  email: 'frontdesk@example.com',
  phone: '+84912345678',
  password: 'Room2026!',
  confirmPassword: 'Room2026!',
};

describe('useRegisterForm', () => {
  it('shows validation errors before contacting the account service', async () => {
    const register = vi.fn<AccountService['register']>();
    const { result } = renderHook(() => useRegisterForm({ ...createMockAccountService(), register }));

    await act(async () => result.current.submit());

    expect(Object.keys(result.current.errors).sort()).toEqual(Object.keys(form).sort());
    expect(register).not.toHaveBeenCalled();
  });

  it('maps server field errors and keeps the request key when retrying', async () => {
    const register = vi.fn<AccountService['register']>()
      .mockRejectedValueOnce(new Error('Connection interrupted'))
      .mockRejectedValueOnce(new AccountError(409, 'Email is already registered.', [
        { field: 'email', message: 'Use a different email.' },
      ]))
      .mockResolvedValueOnce({ accountId: 'provider-1', status: 'PENDING_ACTIVATION' });
    const { result } = renderHook(() => useRegisterForm({ ...createMockAccountService(), register }));
    act(() => {
      for (const [name, value] of Object.entries(form)) {
        result.current.change(name as RegistrationField, value);
      }
    });

    await act(async () => result.current.submit());
    await act(async () => result.current.submit());
    expect(register).toHaveBeenCalledTimes(2);
    expect(register.mock.calls[1][1]).toBe(register.mock.calls[0][1]);
    expect(result.current.errors.email).toBe('Use a different email.');

    act(() => result.current.change('email', 'office@example.com'));
    expect(result.current.errors.email).toBeUndefined();
    await act(async () => result.current.submit());

    expect(register.mock.calls[2][1]).not.toBe(register.mock.calls[0][1]);
    expect(result.current.submitted?.accountId).toBe('provider-1');
    expect(result.current.values.password).toBe('');
    expect(result.current.values.confirmPassword).toBe('');
  });
});

describe('mock account service', () => {
  it('resends an expired link, replays the same resend, and activates once', async () => {
    let time = 0;
    const service = createMockAccountService(() => time);
    const { accountId } = await service.register(form, 'registration-key');
    const link = () => readActivationLink(new URL(service.previewActivation!(accountId)!, 'http://localhost').searchParams)!;
    const first = link();

    await expect(service.resend(first, 'early-resend')).rejects.toMatchObject({ status: 429 });
    time += 24 * 60 * 60 * 1000;
    await expect(service.activate(first)).rejects.toMatchObject({ status: 410 });
    const result = await service.resend(first, 'resend-key');
    expect(result.status).toBe('SENT');
    await expect(service.resend(first, 'resend-key')).resolves.toEqual(result);
    const replacement = link();
    expect(replacement.version).toBe(first.version + 1);
    await expect(service.activate(first)).rejects.toMatchObject({ status: 410 });
    await expect(service.activate(replacement)).resolves.toEqual({ status: 'ACTIVE' });
    await expect(service.activate(replacement)).resolves.toEqual({ status: 'ALREADY_ACTIVE' });
  });
});

describe('public account routes', () => {
  it('registers and activates through the normal routes, then shows the sign-in layout', async () => {
    const user = userEvent.setup();
    const router = createMemoryRouter(routes, { initialEntries: ['/register'] });
    render(<RouterProvider router={router} />);

    await user.type(screen.getByLabelText('Company name'), form.companyName);
    await user.type(screen.getByLabelText('Business address'), form.address);
    await user.selectOptions(screen.getByLabelText('Country of residence'), form.countryOfResidence);
    await user.type(screen.getByLabelText('Email address'), form.email);
    await user.type(screen.getByLabelText('Phone number'), form.phone);
    await user.type(screen.getByLabelText('Password', { exact: true }), form.password);
    await user.type(screen.getByLabelText('Confirm password'), form.confirmPassword);
    await user.click(screen.getByRole('button', { name: 'Create account' }));

    expect(await screen.findByRole('heading', { name: 'Check your email' })).toBeTruthy();
    await user.click(screen.getByRole('link', { name: 'Open mock activation link' }));
    expect(await screen.findByRole('heading', { name: 'Turn on your account' })).toBeTruthy();
    await user.click(screen.getByRole('button', { name: 'Activate account' }));
    expect(await screen.findByRole('heading', { name: 'Your account is on' })).toBeTruthy();
    await user.click(screen.getByRole('link', { name: 'Go to sign in' }));
    expect(router.state.location.pathname).toBe('/sign-in');
    expect(screen.getByLabelText('Email address or phone number')).toBeTruthy();
    expect(screen.getByRole<HTMLButtonElement>('button', { name: 'Sign in' }).disabled).toBe(true);
    expect(screen.queryByRole('navigation', { name: 'Main' })).toBeNull();
  });

  it('shows the invalid-link screen for an incomplete activation URL', () => {
    const router = createMemoryRouter(routes, { initialEntries: ['/activate?accountId=missing-token&version=1'] });
    render(<RouterProvider router={router} />);

    expect(screen.getByRole('heading', { name: 'Invalid activation link' })).toBeTruthy();
    expect(screen.getByRole('link', { name: 'Back to registration' }).getAttribute('href')).toBe('/register');
  });
});
