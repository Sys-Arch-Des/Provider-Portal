// Headless business component: profile editing (PP-PROFILE-S01, U01, U02).
// Owns load, form values, validation, dirty tracking, save, discard and
// backend error mapping. Renders nothing; any UI can sit on top of it.

import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { useShowAccountName } from '../services/AccountNameContext';
import { useProfileApi } from '../services/ProfileApiContext';
import { toProfileApiError } from '../services/profileApi';
import type {
  Country,
  EditableField,
  ProfileApiError,
  ProfilePatchRequest,
  ProfileView,
  ProviderCategory,
} from '../types';

/** What the form edits. Phone is one display string, split on save. */
export interface ProfileFormValues {
  companyName: string;
  phone: string;
  countryOfResidence: string;
  addressLine: string;
  city: string;
  /** Null until the provider chooses one. */
  category: ProviderCategory | null;
}

export type ProfileFormField = keyof ProfileFormValues;
export type FieldErrors = Partial<Record<ProfileFormField, string>>;

export interface Notice {
  kind: 'success' | 'error';
  message: string;
  canReload?: boolean;
  canRetry?: boolean;
}

export type LoadState = 'loading' | 'ready' | 'error';

const toValues = (p: ProfileView): ProfileFormValues => ({
  companyName: p.companyName,
  phone: p.phoneNumber ? formatPhone(p.phoneCountryCode, p.phoneNumber) : '',
  countryOfResidence: p.countryOfResidence,
  addressLine: p.addressLine,
  city: p.city ?? '',
  category: p.category,
});

export function formatPhone(dialCode: string, number: string): string {
  // Display grouping only: "+84 905 123 456".
  const groups = number.match(/.{1,3}/g) ?? [];
  return [dialCode, ...groups].join(' ').trim();
}

/** Splits "+84 905 123 456" into dial code and digits using the country list. */
export function parsePhone(raw: string, countries: Country[]): { dialCode: string; number: string } | null {
  const compact = raw.replace(/[\s().-]/g, '');
  if (!/^\+\d+$/.test(compact)) return null;
  const dialCodes = [...new Set(countries.map((c) => c.dialCode))].sort((a, b) => b.length - a.length);
  const dialCode = dialCodes.find((d) => compact.startsWith(d));
  if (!dialCode) return null;
  return { dialCode, number: compact.slice(dialCode.length) };
}

/** Country name for a sentence: "Vietnam", "the United States". */
// ISO codes whose English short name takes "the" in a sentence ("move to the United States").
const NAMES_WITH_THE = new Set(['US', 'GB', 'AE', 'NL', 'PH', 'CZ', 'BS', 'GM', 'DO', 'CF', 'KM', 'MV', 'MH', 'SB', 'VA']);

export function countryName(countries: Country[], code: string): string {
  const name = countries.find((c) => c.code === code)?.name ?? code;
  return NAMES_WITH_THE.has(code) ? `the ${name}` : name;
}

/**
 * Maximum lengths after trimming, the same as the Account Service
 * (ProfileEdit.java, PATCH /api/v1/providers/me/profile) and registration (2.1).
 */
export const MAX_LENGTH = { companyName: 255, addressLine: 1000, city: 200 } as const;

/** Same rules as registration (PP-REG-M03 via design §5.1). Lengths count the trimmed value, as the server does. */
export function validate(values: ProfileFormValues, countries: Country[]): FieldErrors {
  const errors: FieldErrors = {};
  const companyName = values.companyName.trim();
  if (!companyName) errors.companyName = 'Enter your company name.';
  else if (companyName.length > MAX_LENGTH.companyName)
    errors.companyName = `Use ${MAX_LENGTH.companyName} characters or fewer.`;

  const phone = parsePhone(values.phone, countries);
  if (!phone) errors.phone = 'Start with a valid dialling code, for example +84.';
  else if (phone.number.length === 0) errors.phone = 'Enter the phone number after the dialling code.';
  else if (phone.number.length >= 13) errors.phone = 'Use fewer than 13 digits after the dialling code.';

  if (countries.length > 0 && !countries.some((c) => c.code === values.countryOfResidence)) {
    errors.countryOfResidence = 'Choose a country from the list.';
  }
  const addressLine = values.addressLine.trim();
  if (!addressLine) errors.addressLine = 'Enter the address.';
  else if (addressLine.length > MAX_LENGTH.addressLine)
    errors.addressLine = `Use ${MAX_LENGTH.addressLine} characters or fewer.`;

  const city = values.city.trim();
  if (!city) errors.city = 'Enter the city.';
  else if (city.length > MAX_LENGTH.city) errors.city = `Use ${MAX_LENGTH.city} characters or fewer.`;
  return errors;
}

function buildPatch(saved: ProfileView, values: ProfileFormValues, countries: Country[]): ProfilePatchRequest {
  const patch: ProfilePatchRequest = {};
  const base = toValues(saved);
  if (values.companyName.trim() !== base.companyName) patch.companyName = values.companyName.trim();
  if (values.addressLine.trim() !== base.addressLine) patch.addressLine = values.addressLine.trim();
  if (values.city.trim() !== base.city) patch.city = values.city.trim();
  if (values.category && values.category !== base.category) patch.category = values.category;
  if (values.countryOfResidence !== base.countryOfResidence)
    patch.countryOfResidence = values.countryOfResidence;
  const phone = parsePhone(values.phone, countries);
  if (phone && (phone.dialCode !== saved.phoneCountryCode || phone.number !== saved.phoneNumber)) {
    patch.phoneCountryCode = phone.dialCode;
    patch.phoneNumber = phone.number;
  }
  return patch;
}

const newKey = (): string =>
  typeof crypto !== 'undefined' && 'randomUUID' in crypto
    ? crypto.randomUUID()
    : `${Date.now()}-${Math.random().toString(16).slice(2)}`;

function noticeFor(err: ProfileApiError): Notice {
  switch (err.code) {
    case 'VERSION_CONFLICT':
      return {
        kind: 'error',
        message:
          'Your profile was changed in another tab or by another user. Reload to see the latest version.',
        canReload: true,
      };
    case 'ACCOUNT_MIGRATING':
      return {
        kind: 'error',
        message: 'Your account is being moved to its new region. Try again in a few seconds.',
        canRetry: true,
      };
    case 'MIGRATION_TEMPORARILY_UNAVAILABLE':
      return {
        kind: 'error',
        message: 'We could not change your country of residence right now. Nothing was saved. Try again.',
        canRetry: true,
      };
    case 'FIELD_NOT_EDITABLE':
      return { kind: 'error', message: 'One of these fields cannot be changed for your account.' };
    case 'VALIDATION_ERROR':
    case 'PHONE_ALREADY_USED':
      return { kind: 'error', message: 'Check the highlighted fields.' };
    default:
      return {
        kind: 'error',
        message: err.message || 'Saving failed. Try again.',
        canRetry: err.retryable,
      };
  }
}

export function useProfileEditor() {
  const api = useProfileApi();
  const showAccountName = useShowAccountName();
  const [loadState, setLoadState] = useState<LoadState>('loading');
  const [saved, setSaved] = useState<ProfileView | null>(null);
  const [values, setValues] = useState<ProfileFormValues | null>(null);
  const [countries, setCountries] = useState<Country[]>([]);
  const [touched, setTouched] = useState<Partial<Record<ProfileFormField, boolean>>>({});
  const [serverErrors, setServerErrors] = useState<FieldErrors>({});
  const [submitted, setSubmitted] = useState(false);
  const [isSaving, setIsSaving] = useState(false);
  const [notice, setNotice] = useState<Notice | null>(null);
  // Reuse the idempotency key while retrying the same edit.
  const pendingKey = useRef<{ patch: string; key: string } | null>(null);

  // Fetches the profile and countries; state is only set in the promise callbacks,
  // after the request settles (so the mount effect never sets state synchronously).
  const load = useCallback(
    (signal?: AbortSignal): Promise<void> =>
      Promise.all([api.getProfile(signal), api.getCountries(signal)]).then(
        ([profile, countryList]) => {
          if (signal?.aborted) return;
          setSaved(profile);
          setValues(toValues(profile));
          setCountries(countryList);
          setTouched({});
          setServerErrors({});
          setSubmitted(false);
          setLoadState('ready');
        },
        () => {
          if (!signal?.aborted) setLoadState('error');
        },
      ),
    [api],
  );

  // loadState starts as 'loading', so the first load needs no state change up front.
  useEffect(() => {
    const ctrl = new AbortController();
    void load(ctrl.signal);
    return () => ctrl.abort();
  }, [load]);

  // Keep the name in the portal header in step with the profile, including after a save.
  const displayName = saved?.displayName;
  useEffect(() => {
    if (displayName) showAccountName(displayName);
  }, [displayName, showAccountName]);

  const clientErrors = useMemo<FieldErrors>(() => (values ? validate(values, countries) : {}), [values, countries]);

  const patch = useMemo<ProfilePatchRequest>(
    () => (saved && values ? buildPatch(saved, values, countries) : {}),
    [saved, values, countries],
  );
  const isDirty = Object.keys(patch).length > 0;

  /** True when the pending edit changes the shard key (may migrate the account, U02). */
  const changesCountry = patch.countryOfResidence !== undefined;

  // Warn before leaving with unsaved edits.
  useEffect(() => {
    if (!isDirty) return;
    const onBeforeUnload = (e: BeforeUnloadEvent) => {
      e.preventDefault();
      e.returnValue = '';
    };
    window.addEventListener('beforeunload', onBeforeUnload);
    return () => window.removeEventListener('beforeunload', onBeforeUnload);
  }, [isDirty]);

  const canEdit = useCallback((field: EditableField) => Boolean(saved?.editableFields.includes(field)), [saved]);

  const setField = useCallback(<F extends ProfileFormField>(field: F, value: ProfileFormValues[F]) => {
    setValues((v) => (v ? { ...v, [field]: value } : v));
    setTouched((t) => ({ ...t, [field]: true }));
    setServerErrors((s) => ({ ...s, [field]: undefined }));
    setNotice(null);
  }, []);

  /** Errors shown in the UI: client errors after a field is touched or after submit, plus server errors. */
  const errors = useMemo<FieldErrors>(() => {
    const shown: FieldErrors = {};
    (Object.keys(clientErrors) as ProfileFormField[]).forEach((k) => {
      if (submitted || touched[k]) shown[k] = clientErrors[k];
    });
    return { ...shown, ...Object.fromEntries(Object.entries(serverErrors).filter(([, v]) => v)) };
  }, [clientErrors, serverErrors, submitted, touched]);

  const save = useCallback(async () => {
    if (!saved || !values) return;
    setSubmitted(true);
    if (Object.keys(clientErrors).length > 0) {
      setNotice({ kind: 'error', message: 'Check the highlighted fields.' });
      return;
    }
    if (!isDirty) return;

    const patchJson = JSON.stringify(patch);
    if (pendingKey.current?.patch !== patchJson) pendingKey.current = { patch: patchJson, key: newKey() };
    const idempotencyKey = pendingKey.current.key;

    setIsSaving(true);
    setNotice(null);
    try {
      const updated = await api.updateProfile(patch, {
        version: saved.version,
        idempotencyKey,
      });
      pendingKey.current = null;
      // Show what the backend saved, not what was typed (S01 "display the saved values").
      setSaved(updated);
      setValues(toValues(updated));
      setTouched({});
      setServerErrors({});
      setSubmitted(false);
      setNotice({
        kind: 'success',
        message: changesCountry
          ? `Saved. Your account now lives in the region for ${countryName(countries, updated.countryOfResidence)}. Sign-in works as before.`
          : 'Changes saved.',
      });
    } catch (e) {
      const err = toProfileApiError(e);
      const fieldErrs: FieldErrors = {};
      err.fieldErrors.forEach(({ field, message }) => {
        const key = (field === 'phoneNumber' || field === 'phoneCountryCode' ? 'phone' : field) as ProfileFormField;
        fieldErrs[key] = message;
      });
      setServerErrors(fieldErrs);
      setNotice(noticeFor(err));
    } finally {
      setIsSaving(false);
    }
  }, [api, saved, values, clientErrors, isDirty, patch, changesCountry, countries]);

  const discard = useCallback(() => {
    if (!saved) return;
    setValues(toValues(saved));
    setTouched({});
    setServerErrors({});
    setSubmitted(false);
    setNotice(null);
    pendingKey.current = null;
  }, [saved]);

  /** Lets the logo uploader keep the saved snapshot in sync without touching form edits. */
  const applyServerProfile = useCallback((updater: (profile: ProfileView) => ProfileView) => {
    setSaved((p) => (p ? updater(p) : p));
  }, []);

  return {
    loadState,
    profile: saved,
    values,
    countries,
    errors,
    isDirty,
    isSaving,
    changesCountry,
    /** No client-side errors, so save() will send the request (shown or not yet). */
    isValid: Object.keys(clientErrors).length === 0,
    notice,
    isSso: saved?.authType === 'SSO',
    canEdit,
    setField,
    save,
    discard,
    reload: () => {
      setLoadState('loading');
      return load();
    },
    dismissNotice: () => setNotice(null),
    applyServerProfile,
  };
}

export type ProfileEditor = ReturnType<typeof useProfileEditor>;
