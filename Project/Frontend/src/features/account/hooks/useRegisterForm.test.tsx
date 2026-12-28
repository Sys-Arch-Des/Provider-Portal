import { act, renderHook } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { createMockAccountService } from '../services/accountService.mock';
import { AccountError, type AccountService } from '../services/accountService';
import type { RegistrationField } from '../registration';
import { validForm, withService } from '../testing';
import { useRegisterForm } from './useRegisterForm';

function setUp() {
  const register = vi.fn<AccountService['register']>();
  const { result } = renderHook(() => useRegisterForm(), {
    wrapper: withService({ ...createMockAccountService(), register }),
  });
  const fill = (values: Partial<typeof validForm> = {}) => act(() => {
    for (const [name, value] of Object.entries({ ...validForm, ...values })) {
      result.current.change(name as RegistrationField, value);
    }
  });
  return { register, result, fill, submit: () => act(async () => result.current.submit()) };
}

const pending = { accountId: 'provider-1', status: 'PENDING_ACTIVATION' } as const;

const inUse = (field: 'email' | 'phone') => new AccountError(409, 'A sign-in identifier is already in use.', [
  { field, message: `This ${field} is already registered.` },
], 'IDENTIFIER_IN_USE');

describe('useRegisterForm', () => {
  it('shows validation errors before contacting the account service', async () => {
    const { register, result, submit } = setUp();

    await submit();

    expect(Object.keys(result.current.errors).sort()).toEqual(Object.keys(validForm).sort());
    expect(result.current.rejections).toBe(1);
    expect(register).not.toHaveBeenCalled();
  });

  it('sends the phone number without spaces', async () => {
    const { register, fill, submit } = setUp();
    register.mockResolvedValue(pending);
    fill({ phone: '+84 905 123 456' });

    await submit();

    expect(register.mock.calls[0][0].phone).toBe('+84905123456');
  });

  it('sends a local number with the calling code of the chosen country', async () => {
    const { register, result, fill, submit } = setUp();
    register.mockResolvedValue(pending);
    fill({ phone: '0912 345 678' });

    await submit();

    expect(register.mock.calls[0][0].phone).toBe('+84912345678');
    expect(result.current.values.phone).toBe('0912 345 678');
  });

  it('checks the phone number again when the country changes', async () => {
    const { register, result, fill, submit } = setUp();
    register.mockResolvedValue(pending);
    fill({ countryOfResidence: 'US', phone: '0912 345 678' });
    await submit();
    expect(result.current.errors.phone).toBeDefined();

    act(() => result.current.change('countryOfResidence', 'VN'));
    expect(result.current.errors.phone).toBeUndefined();
    await submit();

    expect(register.mock.calls[0][0].phone).toBe('+84912345678');
  });

  it('says that an earlier registration holds the phone number after going back to correct the email', async () => {
    const { register, result, fill, submit } = setUp();
    register.mockResolvedValueOnce(pending).mockRejectedValue(inUse('phone'));
    fill({ phone: '0912 345 678' });
    await submit();
    act(() => result.current.goBack());

    fill({ email: 'office@example.com', phone: '+84 912 345 678' });
    await submit();
    expect(result.current.errors.phone).toBe('An earlier registration already uses this phone number. Use another number.');
    expect(result.current.earlier).toBeNull();

    fill({ email: 'office@example.com', phone: '0987 654 321' });
    await submit();
    expect(result.current.errors.phone).toBe('Already registered. Sign in, or use another number.');
  });

  it('offers the earlier registration when its email is sent again after going back', async () => {
    const { register, result, fill, submit } = setUp();
    register.mockResolvedValueOnce(pending).mockRejectedValue(inUse('email'));
    fill({ email: 'FrontDesk@example.com' });
    await submit();
    const first = result.current.submitted;
    act(() => result.current.goBack());

    fill({ email: ` ${validForm.email.toUpperCase()} ` });
    await submit();
    expect(result.current.errors.email).toBe('An earlier registration already uses this email. Open the link we sent to it.');
    expect(result.current.earlier).toEqual(first);

    register.mockRejectedValueOnce(new Error('Connection interrupted'));
    await submit();
    expect(result.current.earlier).toBeNull();
    await submit();
    expect(result.current.earlier).toEqual(first);

    act(() => result.current.change('email', 'office@example.com'));
    expect(result.current.earlier).toBeNull();
    await submit();
    expect(result.current.errors.email).toBe('Already registered. Sign in, or open the activation link we emailed you.');
    expect(result.current.earlier).toBeNull();
  });

  it('remembers every registration sent from the form, not only the last one', async () => {
    const { register, result, fill, submit } = setUp();
    register
      .mockResolvedValueOnce(pending)
      .mockResolvedValueOnce({ ...pending, accountId: 'provider-2' })
      .mockRejectedValueOnce(inUse('phone'))
      .mockRejectedValueOnce(inUse('email'));
    const first = { email: 'a@example.com', phone: '0912 345 678' };
    fill(first);
    await submit();
    act(() => result.current.goBack());
    fill({ email: 'b@example.com', phone: '0987 654 321' });
    await submit();
    act(() => result.current.goBack());

    fill({ ...first, email: 'c@example.com' });
    await submit();
    expect(result.current.errors.phone).toBe('An earlier registration already uses this phone number. Use another number.');
    fill(first);
    await submit();
    act(() => result.current.openEarlier());

    expect(result.current.submitted).toEqual({
      ...pending, email: 'a@example.com', registrationKey: register.mock.calls[0][1],
    });
    expect(result.current.earlier).toBeNull();
    expect(result.current.errors).toEqual({});
    expect(result.current.values.password).toBe('');
    expect(result.current.values.confirmPassword).toBe('');
  });

  it('sends once when submitted twice in a row', async () => {
    const { register, result, fill } = setUp();
    register.mockResolvedValue(pending);
    fill();

    await act(async () => {
      await Promise.all([result.current.submit(), result.current.submit()]);
    });

    expect(register).toHaveBeenCalledTimes(1);
  });

  it('maps server field errors and keeps the request key when retrying', async () => {
    const { register, result, fill, submit } = setUp();
    register
      .mockRejectedValueOnce(new Error('Connection interrupted'))
      .mockRejectedValueOnce(new AccountError(409, 'Email is already registered.', [
        { field: 'email', message: 'This email is already registered.' },
      ], 'IDENTIFIER_IN_USE'))
      .mockResolvedValueOnce(pending);
    fill();

    await submit();
    await submit();
    expect(register.mock.calls[1][1]).toBe(register.mock.calls[0][1]);
    expect(result.current.errors.email).toBe('Already registered. Sign in, or open the activation link we emailed you.');
    expect(result.current.error).toBe('');
    expect(result.current.rejections).toBe(1);

    act(() => result.current.change('email', 'office@example.com'));
    expect(result.current.errors.email).toBeUndefined();
    await submit();

    expect(register.mock.calls[2][1]).not.toBe(register.mock.calls[0][1]);
    expect(result.current.submitted?.accountId).toBe('provider-1');
  });

  it('starts a new attempt after the server cancelled the old one', async () => {
    const { register, fill, submit } = setUp();
    register
      .mockRejectedValueOnce(new AccountError(409, 'Expired.', [], 'REGISTRATION_ATTEMPT_EXPIRED'))
      .mockResolvedValueOnce(pending);
    fill();

    await submit();
    await submit();

    expect(register.mock.calls[1][1]).not.toBe(register.mock.calls[0][1]);
  });

  it('keeps the details but not the passwords when going back', async () => {
    const { register, result, fill, submit } = setUp();
    register.mockResolvedValue(pending);
    fill();
    await submit();

    act(() => result.current.goBack());

    expect(result.current.submitted).toBeNull();
    expect(result.current.values).toEqual({ ...validForm, password: '', confirmPassword: '' });
  });
});
