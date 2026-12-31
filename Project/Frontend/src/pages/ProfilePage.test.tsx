import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { RouterProvider, createMemoryRouter } from 'react-router';
import { describe, expect, it, vi } from 'vitest';
import { createMockAccountService } from '../features/account';
import { withService } from '../features/account/testing';
import { ProfileApiProvider, createMockProfileApi, type MockProfileApi } from '../features/profile';
import { ProfilePage } from './ProfilePage';

function renderPage(api: MockProfileApi = createMockProfileApi(0)) {
  const router = createMemoryRouter([{ path: '/profile', element: <ProfilePage /> }], { initialEntries: ['/profile'] });
  render(
    <ProfileApiProvider api={api}>
      <RouterProvider router={router} />
    </ProfileApiProvider>,
    { wrapper: withService(createMockAccountService()) },
  );
  return api;
}

/** The mock starts with empty text fields; fill them so the form is valid. */
async function fillRequired(user: ReturnType<typeof userEvent.setup>) {
  await user.type(await screen.findByLabelText('Company name'), 'Lotus Riverside Co., Ltd');
  await user.type(screen.getByLabelText('Phone'), '+84 905 123 456');
  await user.type(screen.getByLabelText('Address'), 'Bach Dang Street, Hai Chau');
  await user.type(screen.getByLabelText('City'), 'Da Nang');
}

const country = () => screen.getByLabelText<HTMLSelectElement>('Country of residence');

describe('ProfilePage: new account', () => {
  it('opens while city and category are still null, with no type of property chosen', async () => {
    const base = createMockProfileApi(0);
    const profile = { ...(await base.getProfile()), companyName: 'Sunrise Company', city: null, category: null };
    renderPage({ ...base, getProfile: () => Promise.resolve(profile) });

    expect((await screen.findByLabelText<HTMLInputElement>('City')).value).toBe('');
    expect(screen.getAllByRole('radio').map((chip) => chip.getAttribute('aria-checked'))).toEqual(Array(4).fill('false'));
    expect(screen.getByRole('button', { name: 'Sign out' })).toBeTruthy();
  });
});

describe('ProfilePage: change country of residence', () => {
  it('asks before moving the account, and moves it on "Move account"', async () => {
    const user = userEvent.setup();
    const api = renderPage();
    await fillRequired(user);
    await user.selectOptions(country(), 'United States');

    await user.click(screen.getByRole('button', { name: 'Save changes' }));
    const dialog = screen.getByRole('dialog', { name: 'Move your account to the United States?' });
    expect(within(dialog).getByText(/Your country of residence decides where your account is stored/)).toBeTruthy();
    await user.click(within(dialog).getByRole('button', { name: 'Move account' }));

    expect(await screen.findByText(/Saved\. Your account now lives in the region for the United States\./, {}, { timeout: 3000 })).toBeTruthy();
    expect(api.currentShard()).toBe('s2');
    expect(country().value).toBe('US');
  });

  it('keeps Vietnam and saves nothing on "Keep Vietnam"', async () => {
    const user = userEvent.setup();
    const api = renderPage();
    await fillRequired(user);
    await user.selectOptions(country(), 'United States');

    await user.click(screen.getByRole('button', { name: 'Save changes' }));
    await user.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Keep Vietnam' }));

    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    expect(country().value).toBe('VN');
    expect(api.currentShard()).toBe('s1');
    // The other edits are still in the form, unsaved.
    expect(screen.getByLabelText<HTMLInputElement>('City').value).toBe('Da Nang');
    expect(screen.getByRole('button', { name: 'Discard' }).hasAttribute('disabled')).toBe(false);
  });

  it('saves without asking when the country does not change', async () => {
    const user = userEvent.setup();
    renderPage();
    await fillRequired(user);

    await user.click(screen.getByRole('button', { name: 'Save changes' }));

    expect(await screen.findByText('Changes saved.')).toBeTruthy();
    expect(screen.queryByRole('dialog')).toBeNull();
  });

  it('shows the field errors instead of the dialog when the form is invalid', async () => {
    const user = userEvent.setup();
    renderPage();
    await screen.findByLabelText('Company name');
    await user.selectOptions(country(), 'United States');

    await user.click(screen.getByRole('button', { name: 'Save changes' }));

    expect(screen.queryByRole('dialog')).toBeNull();
    expect(screen.getByText('Enter your company name.')).toBeTruthy();
  });
});

describe('ProfilePage: side cards and logo, error and retry', () => {
  it('shows "Try again" on the guest preview card when it fails, and recovers', async () => {
    const user = userEvent.setup();
    const base = createMockProfileApi(0);
    let fail = true;
    renderPage({
      ...base,
      getGuestPreviewReviews: (signal) => (fail ? Promise.reject(new TypeError('down')) : base.getGuestPreviewReviews(signal)),
      getGuestPreviewRooms: (signal) => (fail ? Promise.reject(new TypeError('down')) : base.getGuestPreviewRooms(signal)),
    });

    expect(await screen.findByText('Reviews and prices are unavailable right now.')).toBeTruthy();
    const preview = screen.getByRole('article', { name: 'Guest preview' });

    fail = false;
    await user.click(within(preview).getByRole('button', { name: 'Try again' }));

    expect(await screen.findByText('212 reviews', { exact: false })).toBeTruthy();
    expect(screen.queryByRole('button', { name: 'Try again' })).toBeNull();
  });

  it('still shows the price when only the reviews fail', async () => {
    renderPage({ ...createMockProfileApi(0), getGuestPreviewReviews: () => Promise.reject(new TypeError('down')) });

    expect(await screen.findByText('Reviews are unavailable right now.')).toBeTruthy();
    const preview = screen.getByRole('article', { name: 'Guest preview' });
    expect(await within(preview).findByText('₫1,200,000')).toBeTruthy();
  });

  it('does not show the Partner sharing (PMS) card or ask for its data (PMS dropped on 20 Dec 2026)', async () => {
    const getPartnerSharing = vi.fn();
    renderPage({ ...createMockProfileApi(0), getPartnerSharing });

    await screen.findByRole('article', { name: 'Guest preview' });
    expect(screen.queryByText('Partner sharing (PMS)')).toBeNull();
    expect(screen.queryByRole('link', { name: 'Manage sharing' })).toBeNull();
    expect(getPartnerSharing).not.toHaveBeenCalled();
  });

  it('offers "Try again" after a logo upload fails on the network, and uploads the same file again', async () => {
    const user = userEvent.setup();
    const base = createMockProfileApi(0);
    let fail = true;
    const uploaded: File[] = [];
    renderPage({
      ...base,
      uploadLogo: async (file) => {
        uploaded.push(file);
        if (fail) throw new TypeError('Failed to fetch');
        return { url: 'blob:logo', width: 256, height: 256, sizeBytes: file.size };
      },
    });
    const file = new File(['png'], 'logo.png', { type: 'image/png' });
    await screen.findByRole('button', { name: 'Upload logo' });
    await user.upload(document.querySelector<HTMLInputElement>('input[type="file"]')!, file);

    expect((await screen.findByRole('alert')).textContent).toBe('The upload failed: could not reach the server.');
    fail = false;
    await user.click(screen.getByRole('button', { name: 'Try again' }));

    expect(await screen.findByRole('img', { name: /logo$/ })).toBeTruthy();
    expect(uploaded).toEqual([file, file]);
  });
});

describe('ProfilePage: sign-in link and saving', () => {
  it('links to "Password and sign-in" for an account with a password', async () => {
    renderPage();
    const link = await screen.findByRole('link', { name: 'Password and sign-in' });
    expect(link.getAttribute('href')).toBe('/profile/password');
    expect(screen.queryByText(/so there is no password to manage here/)).toBeNull();
  });

  it('has no "Password and sign-in" link for an SSO account, and says why', async () => {
    renderPage(createMockProfileApi(0, { authType: 'SSO', ssoProvider: 'GOOGLE' }));
    expect(await screen.findByText('You sign in with Google, so there is no password to manage here.')).toBeTruthy();
    expect(screen.queryByRole('link', { name: 'Password and sign-in' })).toBeNull();
  });

  it('keeps "Save changes" focusable (aria-disabled) while saving, and saves once', async () => {
    const user = userEvent.setup();
    const base = createMockProfileApi(0);
    let finish!: () => void;
    const updateProfile = vi.fn((...args: Parameters<typeof base.updateProfile>) =>
      new Promise<void>((r) => (finish = r)).then(() => base.updateProfile(...args)),
    );
    renderPage({ ...base, updateProfile });
    await fillRequired(user);

    const save = screen.getByRole('button', { name: 'Save changes' });
    await user.click(save);
    const saving = screen.getByRole('button', { name: 'Saving…' });
    expect(saving.getAttribute('aria-disabled')).toBe('true');
    expect(saving.hasAttribute('disabled')).toBe(false);
    expect(document.activeElement).toBe(saving);

    await user.click(saving); // ignored while saving
    finish();
    expect(await screen.findByText('Changes saved.')).toBeTruthy();
    expect(updateProfile).toHaveBeenCalledTimes(1);
    expect(screen.getByRole('button', { name: 'Save changes' }).getAttribute('aria-disabled')).toBeNull();
  });
});
