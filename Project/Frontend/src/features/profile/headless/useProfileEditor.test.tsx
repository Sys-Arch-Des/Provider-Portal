import type { ReactNode } from 'react';
import { act, renderHook, waitFor } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { ProfileApiProvider } from '../services/ProfileApiContext';
import { createMockProfileApi, type MockProfileApi } from '../services/profileApi.mock';
import type { ProfileApi } from '../services/profileApi';
import type { Country, ProfileView } from '../types';
import { countryName, parsePhone, useProfileEditor, validate, type ProfileFormValues } from './useProfileEditor';

const COUNTRIES: Country[] = [
  { code: 'VN', name: 'Vietnam', dialCode: '+84' },
  { code: 'US', name: 'United States', dialCode: '+1' },
];

const VALID: ProfileFormValues = {
  companyName: 'Lotus Riverside Co., Ltd',
  phone: '+84 905 123 456',
  countryOfResidence: 'VN',
  addressLine: 'Bach Dang Street, Hai Chau',
  city: 'Da Nang',
  category: 'HOTEL',
};

function renderEditor(overrides: Partial<ProfileApi> = {}, base: MockProfileApi = createMockProfileApi(0)) {
  const api: ProfileApi = { ...base, ...overrides };
  const wrapper = ({ children }: { children: ReactNode }) => <ProfileApiProvider api={api}>{children}</ProfileApiProvider>;
  return { result: renderHook(() => useProfileEditor(), { wrapper }).result, api, base };
}

/** What GET /profile returns until the provider sets them: registration does not ask for a city, category or logo. */
const NOT_SET_YET: Pick<ProfileView, 'city' | 'category' | 'logo'> = { city: null, category: null, logo: null };

/** An API whose account has just registered: contact details filled, public profile fields still null. */
async function newAccountApi() {
  const base = createMockProfileApi(0);
  const profile: ProfileView = {
    ...(await base.getProfile()),
    companyName: 'Sunrise Company',
    phoneNumber: '901000301',
    addressLine: '1 Le Loi',
    ...NOT_SET_YET,
  };
  const updateProfile = vi.fn<ProfileApi['updateProfile']>((patch) =>
    Promise.resolve({ ...profile, ...patch, version: profile.version + 1 }),
  );
  return { getProfile: () => Promise.resolve(profile), updateProfile };
}

type Editor = ReturnType<typeof renderEditor>['result'];

async function ready(result: Editor) {
  await waitFor(() => expect(result.current.loadState).toBe('ready'));
}

/** Fills the empty mock profile with valid values. */
function fill(result: Editor, values: Partial<ProfileFormValues> = {}) {
  const all = { ...VALID, ...values };
  act(() => {
    (Object.keys(all) as (keyof ProfileFormValues)[]).forEach((k) => result.current.setField(k, all[k]));
  });
}

async function save(result: Editor) {
  await act(async () => {
    await result.current.save();
  });
}

describe('validate', () => {
  it('accepts a complete profile', () => {
    expect(validate(VALID, COUNTRIES)).toEqual({});
  });

  it.each([
    [{ companyName: ' ' }, 'companyName', 'Enter your company name.'],
    [{ companyName: 'x'.repeat(256) }, 'companyName', 'Use 255 characters or fewer.'],
    [{ addressLine: 'x'.repeat(1001) }, 'addressLine', 'Use 1000 characters or fewer.'],
    [{ city: 'x'.repeat(201) }, 'city', 'Use 200 characters or fewer.'],
    [{ phone: '0905123456' }, 'phone', 'Start with a valid dialling code, for example +84.'],
    [{ phone: '+84' }, 'phone', 'Enter the phone number after the dialling code.'],
    [{ phone: '+84 1234567890123' }, 'phone', 'Use fewer than 13 digits after the dialling code.'],
    [{ countryOfResidence: 'TH' }, 'countryOfResidence', 'Choose a country from the list.'],
    [{ addressLine: '' }, 'addressLine', 'Enter the address.'],
    [{ city: '' }, 'city', 'Enter the city.'],
  ])('rejects %o', (change, field, message) => {
    expect(validate({ ...VALID, ...change }, COUNTRIES)).toEqual({ [field]: message });
  });

  it('accepts values at the server limits, counted after trimming', () => {
    expect(
      validate(
        {
          ...VALID,
          companyName: `  ${'x'.repeat(255)}  `,
          addressLine: ` ${'x'.repeat(1000)} `,
          city: ` ${'x'.repeat(200)} `,
          phone: '+84 123456789012',
        },
        COUNTRIES,
      ),
    ).toEqual({});
  });

  it('splits a phone number on the longest matching dialling code', () => {
    expect(parsePhone('+1 (555) 010-0000', COUNTRIES)).toEqual({ dialCode: '+1', number: '5550100000' });
    expect(parsePhone('+44 20 7946 0000', COUNTRIES)).toBeNull();
  });

  it('puts "the" before country names that need it', () => {
    expect(countryName(COUNTRIES, 'US')).toBe('the United States');
    expect(countryName(COUNTRIES, 'VN')).toBe('Vietnam');
    // Goes by the code, not the name: "United Kingdom" is not in the list, but GB still gets "the".
    expect(countryName([{ code: 'GB', name: 'United Kingdom', dialCode: '+44' }], 'GB')).toBe('the United Kingdom');
  });
});

describe('useProfileEditor', () => {
  it('loads the profile and countries, then saves the edits and shows what the server saved', async () => {
    const { result } = renderEditor();
    expect(result.current.loadState).toBe('loading');
    await ready(result);
    expect(result.current.countries).toHaveLength(2);
    expect(result.current.isDirty).toBe(false);

    fill(result, { companyName: '  Lotus Riverside Co., Ltd  ' });
    expect(result.current.isDirty).toBe(true);
    await save(result);

    expect(result.current.notice).toEqual({ kind: 'success', message: 'Changes saved.' });
    expect(result.current.values?.companyName).toBe('Lotus Riverside Co., Ltd');
    expect(result.current.profile?.phoneNumber).toBe('905123456');
    expect(result.current.isDirty).toBe(false);
  });

  it('does not call the server when the form is invalid, and shows every error after submit', async () => {
    const updateProfile = vi.fn();
    const { result } = renderEditor({ updateProfile });
    await ready(result);
    expect(result.current.isValid).toBe(false);
    expect(result.current.errors).toEqual({}); // nothing touched yet

    await save(result);

    expect(updateProfile).not.toHaveBeenCalled();
    expect(result.current.notice).toEqual({ kind: 'error', message: 'Check the highlighted fields.' });
    expect(Object.keys(result.current.errors).sort()).toEqual(['addressLine', 'city', 'companyName', 'phone']);
  });

  it('shows the server field error when the phone is used by another account', async () => {
    const { result } = renderEditor();
    await ready(result);
    fill(result, { phone: '+84 900 000 000' });
    await save(result);

    expect(result.current.errors.phone).toBe('This phone number is used by another account.');
    expect(result.current.notice?.message).toBe('Check the highlighted fields.');

    // Editing the field clears its server error.
    act(() => result.current.setField('phone', '+84 905 123 456'));
    expect(result.current.errors.phone).toBeUndefined();
  });

  // The backend names the phone parts separately; both belong to the one "Phone" field in the form.
  it.each(['phoneNumber', 'phoneCountryCode'])('shows a server error on "%s" under the Phone field', async (field) => {
    const { result } = renderEditor({
      updateProfile: () =>
        Promise.reject({
          status: 400,
          code: 'VALIDATION_FAILED',
          message: 'Some fields are invalid.',
          retryable: false,
          fieldErrors: [{ field, message: 'Enter a phone number we can reach.' }],
        }),
    });
    await ready(result);
    fill(result);
    await save(result);

    expect(result.current.errors.phone).toBe('Enter a phone number we can reach.');
    expect(result.current.errors).not.toHaveProperty(field);
  });

  it('asks to reload when the profile was changed elsewhere (version conflict)', async () => {
    const { result, base } = renderEditor();
    await ready(result);
    fill(result);
    base.simulateConcurrentEdit();
    await save(result);

    expect(result.current.notice).toMatchObject({ kind: 'error', canReload: true });
    await act(async () => {
      await result.current.reload();
    });
    expect(result.current.notice).toMatchObject({ kind: 'error' }); // notice stays until the next edit
    expect(result.current.isDirty).toBe(false);
  });

  it('offers a retry when the account move is unavailable, and the retry reuses the idempotency key', async () => {
    const base = createMockProfileApi(0);
    const keys: string[] = [];
    const { result } = renderEditor(
      {
        updateProfile: (patch, opts) => {
          keys.push(opts.idempotencyKey);
          return base.updateProfile(patch, opts);
        },
      },
      base,
    );
    await ready(result);
    fill(result, { countryOfResidence: 'US' });
    expect(result.current.changesCountry).toBe(true);

    base.failNextSave('MIGRATION_TEMPORARILY_UNAVAILABLE');
    await save(result);
    expect(result.current.notice).toMatchObject({ kind: 'error', canRetry: true });
    expect(base.currentShard()).toBe('s1');

    await save(result);
    expect(result.current.notice?.message).toBe(
      'Saved. Your account now lives in the region for the United States. Sign-in works as before.',
    );
    expect(base.currentShard()).toBe('s2');
    expect(keys).toHaveLength(2);
    expect(keys[0]).toBe(keys[1]);
  });

  it('tells the user to try again while the account is being moved', async () => {
    const { result, base } = renderEditor();
    await ready(result);
    fill(result);
    base.failNextSave('ACCOUNT_MIGRATING');
    await save(result);
    expect(result.current.notice).toMatchObject({
      kind: 'error',
      message: 'Your account is being moved to its new region. Try again in a few seconds.',
      canRetry: true,
    });
  });

  it('keeps the edits and offers a retry on a network error', async () => {
    const { result } = renderEditor({ updateProfile: () => Promise.reject(new TypeError('Failed to fetch')) });
    await ready(result);
    fill(result);
    await save(result);

    expect(result.current.notice).toEqual({ kind: 'error', message: 'Could not reach the server.', canRetry: true });
    expect(result.current.values?.city).toBe('Da Nang');
    expect(result.current.isDirty).toBe(true);
    expect(result.current.isSaving).toBe(false);
  });

  it('shows the error state when the profile cannot be loaded, and recovers on reload', async () => {
    const base = createMockProfileApi(0);
    let fail = true;
    const { result } = renderEditor(
      { getProfile: (signal) => (fail ? Promise.reject(new TypeError('Failed to fetch')) : base.getProfile(signal)) },
      base,
    );
    await waitFor(() => expect(result.current.loadState).toBe('error'));
    fail = false;
    await act(async () => {
      await result.current.reload();
    });
    expect(result.current.loadState).toBe('ready');
  });

  it('shows the error state when the countries cannot be loaded', async () => {
    const { result } = renderEditor({ getCountries: () => Promise.reject(new TypeError('Failed to fetch')) });
    await waitFor(() => expect(result.current.loadState).toBe('error'));
  });

  it('puts the saved values back on discard', async () => {
    const { result } = renderEditor();
    await ready(result);
    fill(result);
    act(() => result.current.discard());
    expect(result.current.isDirty).toBe(false);
    expect(result.current.values?.city).toBe('');
  });

  it('opens a new account, whose city and category are null, with nothing changed yet', async () => {
    const { result } = renderEditor(await newAccountApi());
    await ready(result);

    expect(result.current.values).toMatchObject({ city: '', category: null });
    expect(result.current.isDirty).toBe(false);
    expect(result.current.errors).toEqual({});
  });

  it('saves the first city of a new account, and leaves a category that was not chosen out of the request', async () => {
    const api = await newAccountApi();
    const { result } = renderEditor(api);
    await ready(result);

    act(() => result.current.setField('city', 'Da Nang'));
    await save(result);

    expect(api.updateProfile.mock.calls[0][0]).toEqual({ city: 'Da Nang' });
    expect(result.current.notice).toEqual({ kind: 'success', message: 'Changes saved.' });
  });
});
