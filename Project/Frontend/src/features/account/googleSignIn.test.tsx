import { act, fireEvent, render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { createMemoryRouter, RouterProvider } from 'react-router';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { routes } from '../../app/routes';
import { openAddress } from '../../services/http/openAddress';
import { GoogleSignInPage, RegisterPage, RequireSession, SignInPage } from './index';
import { AccountError, type AccountService, type SessionTokens } from './services/accountService';
import { createMockAccountService } from './services/accountService.mock';
import { useProviderSession } from './services/ProviderSessionContext';
import { stubService, validDetails, withService } from './testing';

vi.mock('../../services/http/openAddress');

const TOKENS: SessionTokens = { accessToken: 'access', refreshToken: 'refresh' };
const OTHER_TOKENS: SessionTokens = { accessToken: 'other-access', refreshToken: 'other-refresh' };
const GOOGLE = 'https://accounts.example/sign-in';
const NEW_USER = { registrationToken: 'token-1', email: 'first.last+hotel@example.com' };

function Portal() {
  const session = useProviderSession();
  return <><h1>Portal</h1><button onClick={() => void session.signOut()}>Sign out</button></>;
}

function renderAt(path: string, service: AccountService) {
  const router = createMemoryRouter([
    { path: '/sign-in', element: <SignInPage /> },
    { path: '/register', element: <RegisterPage /> },
    { path: '/sign-in/google', element: <GoogleSignInPage /> },
    { element: <RequireSession />, children: [{ path: '*', element: <Portal /> }] },
  ], { initialEntries: [path] });
  // As in main.tsx, around everything: further in, React does not run the first effects twice.
  render(<RouterProvider router={router} />, { wrapper: withService(service), reactStrictMode: true });
  return router;
}

const heading = (name: string) => screen.findByRole('heading', { level: 1, name });
const click = (name: string) => userEvent.click(screen.getByRole('button', { name }));
const refusal = (status: number, code: string, message = 'Server words.') => new AccountError(status, message, [], code);

async function fillDetails(phone = '+84 912 345 678', country = validDetails.countryOfResidence) {
  await userEvent.type(screen.getByLabelText('Company name'), validDetails.companyName);
  await userEvent.type(screen.getByLabelText('Phone'), phone);
  await userEvent.selectOptions(screen.getByLabelText('Country of residence'), country);
  await userEvent.type(screen.getByLabelText('Address'), validDetails.address);
}

async function signInWithPassword() {
  await userEvent.type(screen.getByLabelText('Email or phone'), 'frontdesk@example.com');
  await userEvent.type(screen.getByLabelText('Password'), 'Room2026!');
  await click('Sign in');
  await heading('Portal');
}

beforeEach(() => {
  sessionStorage.clear();
  vi.mocked(openAddress).mockReset();
});

afterEach(() => vi.useRealTimers());

describe('starting Google sign-in', () => {
  it.each([['/sign-in', 'Continue with Google'], ['/register', 'Register with Google']])('from %s opens Google', async (path, button) => {
    const service = stubService();
    service.startGoogle.mockResolvedValue(GOOGLE);
    renderAt(path, service);

    await click(button);

    expect(openAddress).toHaveBeenCalledExactlyOnceWith(GOOGLE);
  });

  it('stays on the page and says so when Google sign-in is unavailable', async () => {
    const service = stubService();
    service.startGoogle.mockRejectedValueOnce(refusal(503, 'GOOGLE_SIGN_IN_UNAVAILABLE')).mockRejectedValueOnce(new Error('offline'));
    renderAt('/sign-in', service);

    for (let attempt = 0; attempt < 2; attempt++) {
      await click('Continue with Google');
      expect((await screen.findAllByText('Google sign-in is not available right now. Use your email or phone, or try again later.')).length)
        .toBe(attempt + 1);
    }
    expect(openAddress).not.toHaveBeenCalled();
    expect(screen.getByLabelText('Email or phone')).toBeTruthy();
  });

  it('starts once while the first request is still running', async () => {
    const service = stubService();
    service.startGoogle.mockReturnValue(new Promise(() => {}));
    renderAt('/sign-in', service);

    await click('Continue with Google');
    await click('Continue with Google');

    expect(service.startGoogle).toHaveBeenCalledOnce();
    expect(screen.getByRole('button', { name: 'Continue with Google' }).getAttribute('aria-disabled')).toBe('true');
  });

  // A second attempt replaces the cookie of the first, and Google would then return to an expired sign-in.
  it('does not start again while the browser is still leaving, but does after coming back', async () => {
    vi.useFakeTimers();
    const service = stubService();
    service.startGoogle.mockResolvedValue(GOOGLE);
    renderAt('/sign-in', service);
    const button = screen.getByRole('button', { name: 'Continue with Google' });

    await act(async () => { fireEvent.click(button); });
    expect(openAddress).toHaveBeenCalledOnce();
    await act(async () => { fireEvent.click(button); });
    expect(service.startGoogle).toHaveBeenCalledOnce();

    await act(() => vi.advanceTimersByTimeAsync(5000));
    await act(async () => { fireEvent.click(button); });
    expect(service.startGoogle).toHaveBeenCalledTimes(2);
  });
});

describe('leaving the page before Google opens', () => {
  it.each([
    ['answers late', (resolve: (address: string) => void) => resolve(GOOGLE)],
    ['fails late', (_: unknown, reject: (reason: Error) => void) => reject(new Error('offline'))],
  ])('stays in the portal after a password sign-in when the server %s', async (_name, settle) => {
    const service = stubService();
    let finish!: () => void;
    service.startGoogle.mockReturnValue(new Promise((resolve, reject) => { finish = () => settle(resolve, reject); }));
    service.signIn.mockResolvedValue(TOKENS);
    renderAt('/sign-in', service);

    await click('Continue with Google');
    await signInWithPassword();
    await act(async () => finish());

    expect(openAddress).not.toHaveBeenCalled();
    expect(sessionStorage.length).toBe(0);
    expect(screen.queryByText(/^Google sign-in is not available/)).toBeNull();
    expect(screen.getByRole('heading', { name: 'Portal' })).toBeTruthy();
  });
});

describe('returning from Google', () => {
  it('signs a returning provider in, on the page they first asked for', async () => {
    const service = stubService();
    service.startGoogle.mockResolvedValue(GOOGLE);
    service.exchangeGoogleCode.mockResolvedValue(TOKENS);
    const before = renderAt('/rooms/deluxe/edit?tab=photos#top', service);
    expect(before.state.location.pathname).toBe('/sign-in');
    await click('Continue with Google');
    document.body.innerHTML = ''; // The browser leaves for Google and loads the app again.

    const router = renderAt('/sign-in/google#code=code-1', service);

    await heading('Portal');
    const { pathname, search, hash } = router.state.location;
    expect(pathname + search + hash).toBe('/rooms/deluxe/edit?tab=photos#top');
    expect(router.state.historyAction).toBe('REPLACE');
    expect(service.exchangeGoogleCode).toHaveBeenCalledExactlyOnceWith('code-1');
    // Neither tokens nor the page to return to stay behind.
    expect({ ...sessionStorage, ...localStorage }).toEqual({});
  });

  it('takes the code out of the address and the history', async () => {
    const service = stubService();
    service.exchangeGoogleCode.mockReturnValue(new Promise(() => {}));
    const router = renderAt('/sign-in/google#code=code-1', service);

    await heading('Signing you in…');

    expect(router.state.location.hash).toBe('');
    expect(router.state.historyAction).toBe('REPLACE');
  });

  it.each([
    ['#error=GOOGLE_SIGN_IN_CANCELLED', 'Google sign-in was cancelled'],
    ['#error=GOOGLE_SIGN_IN_EXPIRED', 'This Google sign-in has expired'],
    ['#error=GOOGLE_SIGN_IN_FAILED', 'We couldn’t confirm your Google account'],
    ['#error=GOOGLE_SIGN_IN_UNAVAILABLE', 'Google sign-in is not available right now'],
    ['#error=<b>made up</b>', 'We couldn’t confirm your Google account'],
    ['', 'This Google sign-in has expired'],
  ])('explains %s and leads back', async (hash, title) => {
    const service = stubService();
    service.startGoogle.mockResolvedValue(GOOGLE);
    const router = renderAt(`/sign-in/google${hash}`, service);

    await heading(title);
    await click('Continue with Google');
    expect(openAddress).toHaveBeenCalledWith(GOOGLE);
    await userEvent.click(screen.getByRole('link', { name: 'Back to sign in' }));

    expect(router.state.location.pathname).toBe('/sign-in');
    expect(service.exchangeGoogleCode).not.toHaveBeenCalled();
  });

  it.each(['Continue with Google', 'Email and password'])('still opens the page first asked for after a failed try and then %s', async (way) => {
    sessionStorage.setItem('pp.google.returnTo', '/promotions');
    const service = stubService();
    service.startGoogle.mockResolvedValue(GOOGLE);
    service.signIn.mockResolvedValue(TOKENS);
    const router = renderAt('/sign-in/google#error=GOOGLE_SIGN_IN_FAILED', service);
    await heading('We couldn’t confirm your Google account');
    expect(sessionStorage.getItem('pp.google.returnTo')).toBe('/promotions');

    if (way === 'Continue with Google') {
      await click(way);
      expect(sessionStorage.getItem('pp.google.returnTo')).toBe('/promotions');
      return;
    }
    await userEvent.click(screen.getByRole('link', { name: 'Back to sign in' }));
    await signInWithPassword();

    expect(router.state.location.pathname).toBe('/promotions');
  });

  it('uses a new answer that arrives while an earlier one is shown', async () => {
    const service = stubService();
    service.exchangeGoogleCode.mockRejectedValueOnce(refusal(401, 'GOOGLE_SIGN_IN_EXPIRED')).mockResolvedValueOnce(NEW_USER);
    const router = renderAt('/sign-in/google#code=code-1', service);
    await heading('This Google sign-in has expired');

    await act(() => router.navigate('/sign-in/google#code=code-2'));

    await heading('Finish your registration');
    expect(service.exchangeGoogleCode.mock.calls).toEqual([['code-1'], ['code-2']]);
  });

  it('sends a provider whose email has an account back to the way they registered', async () => {
    const service = stubService();
    service.exchangeGoogleCode.mockRejectedValue(refusal(409, 'GOOGLE_EMAIL_IN_USE'));
    renderAt('/sign-in/google#code=code-1', service);

    await heading('You already have an account');
    expect(screen.getByText(/Sign in the way you registered/)).toBeTruthy();
    expect(screen.queryByRole('button', { name: 'Continue with Google' })).toBeNull();
    expect(screen.getByRole('link', { name: 'Back to sign in' })).toBeTruthy();
  });

  it('sends the same code again after a temporary failure', async () => {
    const service = stubService();
    let finish!: (tokens: SessionTokens) => void;
    service.exchangeGoogleCode
      .mockRejectedValueOnce(refusal(503, 'TEMPORARILY_UNAVAILABLE'))
      .mockRejectedValueOnce(new Error('offline'))
      .mockImplementationOnce(() => new Promise((resolve) => { finish = resolve; }));
    renderAt('/sign-in/google#code=code-1', service);

    await heading('Sign-in could not be completed');
    await click('Try again');
    await heading('Sign-in could not be completed');
    await click('Try again');
    await heading('Signing you in…');
    expect(screen.queryByRole('button', { name: 'Try again' })).toBeNull();
    finish(TOKENS);

    await heading('Portal');
    expect(service.exchangeGoogleCode.mock.calls).toEqual([['code-1'], ['code-1'], ['code-1']]);
  });

  it('keeps the password session when the answer comes after the provider left the page', async () => {
    const service = stubService();
    let finish!: (tokens: SessionTokens) => void;
    service.exchangeGoogleCode.mockReturnValue(new Promise((resolve) => { finish = resolve; }));
    service.signIn.mockResolvedValue(TOKENS);
    const router = renderAt('/sign-in/google#code=code-1', service);
    await heading('Signing you in…');

    await act(() => router.navigate('/sign-in')); // As with the Back button of the browser.
    await signInWithPassword();
    await act(async () => finish(OTHER_TOKENS));

    await click('Sign out');
    expect(service.signOut).toHaveBeenCalledExactlyOnceWith(TOKENS.refreshToken);
  });
});

describe('registering with Google', () => {
  async function openForm(service: ReturnType<typeof stubService>) {
    service.exchangeGoogleCode.mockResolvedValue(NEW_USER);
    const router = renderAt('/sign-in/google#code=code-1', service);
    await heading('Finish your registration');
    return router;
  }

  it('asks only for the missing details and signs the provider in', async () => {
    const service = stubService();
    service.registerWithGoogle.mockResolvedValue(TOKENS);
    await openForm(service);

    expect(screen.getByText(NEW_USER.email)).toBeTruthy();
    expect(screen.queryByLabelText('Email')).toBeNull();
    expect(screen.queryByLabelText(/password/i)).toBeNull();
    await fillDetails();
    await click('Create account');

    await heading('Portal');
    expect(service.registerWithGoogle).toHaveBeenCalledExactlyOnceWith('token-1', validDetails);
  });

  it('keeps the password session when the registration answers after the provider left the form', async () => {
    const service = stubService();
    let finish!: (tokens: SessionTokens) => void;
    service.registerWithGoogle.mockReturnValue(new Promise((resolve) => { finish = resolve; }));
    service.signIn.mockResolvedValue(TOKENS);
    await openForm(service);
    await fillDetails();
    await click('Create account');

    await userEvent.click(screen.getByRole('link', { name: 'Sign in' }));
    await signInWithPassword();
    await act(async () => finish(OTHER_TOKENS));

    await click('Sign out');
    expect(service.signOut).toHaveBeenCalledExactlyOnceWith(TOKENS.refreshToken);
  });

  it('opens the page first asked for when the provider signs in with a password instead', async () => {
    sessionStorage.setItem('pp.google.returnTo', '/promotions');
    const service = stubService();
    service.signIn.mockResolvedValue(TOKENS);
    const router = await openForm(service);

    await userEvent.click(screen.getByRole('link', { name: 'Sign in' }));
    await signInWithPassword();

    expect(router.state.location.pathname).toBe('/promotions');
  });

  it('sends a local phone number with the calling code of the chosen country', async () => {
    const service = stubService();
    service.registerWithGoogle.mockResolvedValue(TOKENS);
    await openForm(service);
    await fillDetails('0912 345 678', 'US');

    await click('Create account');
    expect(screen.getByText(/^Enter the full number, like 202 555 0123/)).toBeTruthy();
    await userEvent.selectOptions(screen.getByLabelText('Country of residence'), 'VN');
    expect(screen.queryByText(/^Enter the full number/)).toBeNull();
    await click('Create account');

    await heading('Portal');
    expect(service.registerWithGoogle).toHaveBeenCalledExactlyOnceWith('token-1', validDetails);
  });

  it('shows what is missing without calling the service, and focuses the first field', async () => {
    const service = stubService();
    await openForm(service);

    await click('Create account');

    expect(document.activeElement).toBe(screen.getByLabelText('Company name'));
    expect(screen.getByText('Choose your country of residence.')).toBeTruthy();
    expect(service.registerWithGoogle).not.toHaveBeenCalled();
  });

  it('shows the fields the server refused, and keeps the details after a temporary failure', async () => {
    const service = stubService();
    service.registerWithGoogle
      .mockRejectedValueOnce(new AccountError(400, 'Check.', [{ field: 'phone', message: 'Unknown calling code.' }], 'VALIDATION_ERROR'))
      .mockRejectedValueOnce(new Error('offline'))
      .mockResolvedValueOnce(TOKENS);
    await openForm(service);
    await fillDetails();

    await click('Create account');
    expect(await screen.findByText('Unknown calling code.')).toBeTruthy();
    expect(document.activeElement).toBe(screen.getByLabelText('Phone'));
    await click('Create account');
    expect((await screen.findByRole('alert')).textContent).toBe('Registration could not be completed. Try again.');
    await click('Create account');

    await heading('Portal');
  });

  it.each([
    [401, 'GOOGLE_SIGN_IN_EXPIRED', 'This Google sign-in has expired', true],
    [409, 'GOOGLE_EMAIL_IN_USE', 'You already have an account', false],
    [409, 'IDEMPOTENCY_CONFLICT', 'Your registration is not finished yet', true],
  ])('leaves the form after %s %s', async (status, code, title, canRetry) => {
    const service = stubService();
    service.registerWithGoogle.mockRejectedValue(refusal(status, code));
    await openForm(service);
    await fillDetails();

    await click('Create account');

    expect(document.activeElement).toBe(await heading(title));
    expect(screen.queryByRole('button', { name: 'Continue with Google' }) !== null).toBe(canRetry);
    expect(screen.getByRole('link', { name: 'Back to sign in' })).toBeTruthy();
  });

  it('sends one request while the first is still running', async () => {
    const service = stubService();
    service.registerWithGoogle.mockReturnValue(new Promise(() => {}));
    await openForm(service);
    await fillDetails();

    await click('Create account');
    await click('Creating account…');
    await userEvent.type(screen.getByLabelText('Address'), ' 2');

    expect(service.registerWithGoogle).toHaveBeenCalledOnce();
    expect(screen.getByRole('button', { name: 'Creating account…' }).getAttribute('aria-disabled')).toBe('true');
    expect(screen.getByLabelText<HTMLInputElement>('Address').value).toBe(validDetails.address);
  });

  it('clears a message when the provider changes a field or submits again', async () => {
    const service = stubService();
    service.registerWithGoogle.mockRejectedValue(new Error('offline'));
    await openForm(service);
    await click('Create account');
    await fillDetails();
    expect(screen.queryByText(/^Enter a/)).toBeNull();

    await click('Create account');
    await screen.findByRole('alert');
    await userEvent.type(screen.getByLabelText('Address'), 'x');
    expect(screen.queryByRole('alert')).toBeNull();

    await click('Create account');
    await screen.findByRole('alert');
    service.registerWithGoogle.mockReturnValue(new Promise(() => {}));
    await click('Create account');
    expect(screen.queryByRole('alert')).toBeNull();
  });

  it('shows the first message of a field, and a general one when the form has no such field', async () => {
    const service = stubService();
    const refuse = (...fields: [string, string][]) => new AccountError(400, 'Check.',
      fields.map(([field, message]) => ({ field, message })), 'VALIDATION_ERROR');
    service.registerWithGoogle
      .mockRejectedValueOnce(refuse(['phone', 'First.'], ['phone', 'Second.']))
      .mockRejectedValueOnce(refuse(['body', 'Send a valid JSON request.']));
    await openForm(service);
    await fillDetails();

    await click('Create account');
    await screen.findByText('First.');
    expect(screen.queryByText('Second.')).toBeNull();
    await click('Create account');

    expect((await screen.findByRole('alert')).textContent).toBe('Registration could not be completed. Try again.');
  });
});

describe('Google sign-in with sample data', () => {
  function renderApp() {
    const router = createMemoryRouter(routes, { initialEntries: ['/sign-in/google'] });
    render(<RouterProvider router={router} />, { wrapper: withService(createMockAccountService()) });
    return router;
  }

  it('opens the list of sample answers instead of Google', async () => {
    renderAt('/sign-in', createMockAccountService());

    await click('Continue with Google');

    expect(openAddress).toHaveBeenCalledWith('/sign-in/google');
  });

  it.each([
    ['A new provider', 'Finish your registration'],
    ['A new provider whose email has an account', 'You already have an account'],
    ['The provider cancels', 'Google sign-in was cancelled'],
    ['The provider takes too long', 'This Google sign-in has expired'],
    ['Google can’t confirm the account', 'We couldn’t confirm your Google account'],
    ['Google is unavailable', 'Google sign-in is not available right now'],
  ])('%s', async (sample, title) => {
    renderApp();

    await userEvent.click(await screen.findByRole('link', { name: sample }));

    await heading(title);
  });

  it('signs a returning provider in', async () => {
    const router = createMemoryRouter([
      { path: '/sign-in/google', element: <GoogleSignInPage /> },
      { path: '/', element: <h1>Portal</h1> },
    ], { initialEntries: ['/sign-in/google'] });
    render(<RouterProvider router={router} />, { wrapper: withService(createMockAccountService()) });

    await userEvent.click(screen.getByRole('link', { name: 'A returning provider' }));

    await heading('Portal');
  });
});
