// Headless business component: profile editing (PP-PROFILE-S01, U01, U02).
// Owns load, form values, validation, dirty tracking, save, discard and
// backend error mapping. Renders nothing; any UI can sit on top of it.

import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { useProfileApi } from '../services/ProfileApiContext';
import { toProfileApiError } from '../services/profileApi';

const toValues = (p) => ({
  companyName: p.companyName,
  phone: formatPhone(p.phoneCountryCode, p.phoneNumber),
  countryOfResidence: p.countryOfResidence,
  addressLine: p.addressLine,
  city: p.city,
  category: p.category,
});

export function formatPhone(dialCode, number) {
  // Display grouping only: "+84 905 123 456".
  const groups = number.match(/.{1,3}/g) ?? [];
  return [dialCode, ...groups].join(' ').trim();
}

/** Splits "+84 905 123 456" into dial code and digits using the country list. */
export function parsePhone(raw, countries) {
  const compact = raw.replace(/[\s().-]/g, '');
  if (!/^\+\d+$/.test(compact)) return null;
  const dialCodes = [...new Set(countries.map((c) => c.dialCode))].sort((a, b) => b.length - a.length);
  const dialCode = dialCodes.find((d) => compact.startsWith(d));
  if (!dialCode) return null;
  return { dialCode, number: compact.slice(dialCode.length) };
}

/** Same rules as registration (PP-REG-M03 via design §5.1). */
export function validate(values, countries) {
  const errors = {};
  if (!values.companyName.trim()) errors.companyName = 'Enter your company name.';
  else if (values.companyName.length > 120) errors.companyName = 'Use 120 characters or fewer.';

  const phone = parsePhone(values.phone, countries);
  if (!phone) errors.phone = 'Start with a valid dialling code, for example +84.';
  else if (phone.number.length === 0) errors.phone = 'Enter the phone number after the dialling code.';
  else if (phone.number.length >= 13) errors.phone = 'Use fewer than 13 digits after the dialling code.';

  if (countries.length > 0 && !countries.some((c) => c.code === values.countryOfResidence)) {
    errors.countryOfResidence = 'Choose a country from the list.';
  }
  if (!values.addressLine.trim()) errors.addressLine = 'Enter the address.';
  if (!values.city.trim()) errors.city = 'Enter the city.';
  return errors;
}

function buildPatch(saved, values, countries) {
  const patch = {};
  const base = toValues(saved);
  if (values.companyName.trim() !== base.companyName) patch.companyName = values.companyName.trim();
  if (values.addressLine.trim() !== base.addressLine) patch.addressLine = values.addressLine.trim();
  if (values.city.trim() !== base.city) patch.city = values.city.trim();
  if (values.category !== base.category) patch.category = values.category;
  if (values.countryOfResidence !== base.countryOfResidence)
    patch.countryOfResidence = values.countryOfResidence;
  const phone = parsePhone(values.phone, countries);
  if (phone && (phone.dialCode !== saved.phoneCountryCode || phone.number !== saved.phoneNumber)) {
    patch.phoneCountryCode = phone.dialCode;
    patch.phoneNumber = phone.number;
  }
  return patch;
}

const newKey = () =>
  typeof crypto !== 'undefined' && 'randomUUID' in crypto
    ? crypto.randomUUID()
    : `${Date.now()}-${Math.random().toString(16).slice(2)}`;

function noticeFor(err) {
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
  const [loadState, setLoadState] = useState('loading');
  const [saved, setSaved] = useState(null);
  const [values, setValues] = useState(null);
  const [countries, setCountries] = useState([]);
  const [touched, setTouched] = useState({});
  const [serverErrors, setServerErrors] = useState({});
  const [submitted, setSubmitted] = useState(false);
  const [isSaving, setIsSaving] = useState(false);
  const [notice, setNotice] = useState(null);
  // Reuse the idempotency key while retrying the same edit.
  const pendingKey = useRef(null);

  const load = useCallback(
    async (signal) => {
      setLoadState('loading');
      try {
        const [profile, countryList] = await Promise.all([api.getProfile(signal), api.getCountries(signal)]);
        if (signal?.aborted) return;
        setSaved(profile);
        setValues(toValues(profile));
        setCountries(countryList);
        setTouched({});
        setServerErrors({});
        setSubmitted(false);
        setLoadState('ready');
      } catch (e) {
        if (!signal?.aborted) setLoadState('error');
      }
    },
    [api],
  );

  useEffect(() => {
    const ctrl = new AbortController();
    void load(ctrl.signal);
    return () => ctrl.abort();
  }, [load]);

  const clientErrors = useMemo(() => (values ? validate(values, countries) : {}), [values, countries]);

  const patch = useMemo(
    () => (saved && values ? buildPatch(saved, values, countries) : {}),
    [saved, values, countries],
  );
  const isDirty = Object.keys(patch).length > 0;

  /** True when the pending edit changes the shard key (may migrate the account, U02). */
  const changesCountry = patch.countryOfResidence !== undefined;

  // Warn before leaving with unsaved edits.
  useEffect(() => {
    if (!isDirty) return;
    const onBeforeUnload = (e) => {
      e.preventDefault();
      e.returnValue = '';
    };
    window.addEventListener('beforeunload', onBeforeUnload);
    return () => window.removeEventListener('beforeunload', onBeforeUnload);
  }, [isDirty]);

  const canEdit = useCallback((field) => Boolean(saved?.editableFields.includes(field)), [saved]);

  const setField = useCallback((field, value) => {
    setValues((v) => (v ? { ...v, [field]: value } : v));
    setTouched((t) => ({ ...t, [field]: true }));
    setServerErrors((s) => ({ ...s, [field]: undefined }));
    setNotice(null);
  }, []);

  /** Errors shown in the UI: client errors after a field is touched or after submit, plus server errors. */
  const errors = useMemo(() => {
    const shown = {};
    Object.keys(clientErrors).forEach((k) => {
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

    setIsSaving(true);
    setNotice(null);
    try {
      const updated = await api.updateProfile(patch, {
        version: saved.version,
        idempotencyKey: pendingKey.current.key,
      });
      pendingKey.current = null;
      // Show what the backend saved, not what was typed (S01 "display the saved values").
      setSaved(updated);
      setValues(toValues(updated));
      setTouched({});
      setServerErrors({});
      setSubmitted(false);
      const countryName = countries.find((c) => c.code === updated.countryOfResidence)?.name;
      setNotice({
        kind: 'success',
        message: changesCountry
          ? `Saved. Your account now lives in the region for ${countryName ?? updated.countryOfResidence}. Sign-in works as before.`
          : 'Changes saved.',
      });
    } catch (e) {
      const err = toProfileApiError(e);
      const fieldErrs = {};
      err.fieldErrors.forEach(({ field, message }) => {
        const key = field === 'phoneNumber' || field === 'phoneCountryCode' ? 'phone' : field;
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
  const applyServerProfile = useCallback((updater) => {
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
    notice,
    isSso: saved?.authType === 'SSO',
    canEdit,
    setField,
    save,
    discard,
    reload: () => load(),
    dismissNotice: () => setNotice(null),
    applyServerProfile,
  };
}
