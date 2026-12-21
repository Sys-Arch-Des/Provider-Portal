import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { RouterProvider, createMemoryRouter } from 'react-router';
import { describe, expect, it } from 'vitest';
import { ProfileApiProvider, createMockProfileApi, type MockProfileApi } from '../features/profile';
import { ProfilePage } from './ProfilePage';

function renderPage(api: MockProfileApi = createMockProfileApi(0)) {
  const router = createMemoryRouter([{ path: '/profile', element: <ProfilePage /> }], { initialEntries: ['/profile'] });
  render(
    <ProfileApiProvider api={api}>
      <RouterProvider router={router} />
    </ProfileApiProvider>,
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
