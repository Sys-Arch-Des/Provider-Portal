import { useRef, useState } from 'react';
import { useAccountService } from '../services/AccountServiceContext';
import { AccountError, type RegistrationResult } from '../services/accountService';
import {
  emptyRegistration,
  isRegistrationField,
  normalizePhone,
  validateRegistration,
  type RegistrationErrors,
  type RegistrationField,
} from '../registration';

export interface SubmittedRegistration extends RegistrationResult {
  email: string;
  registrationKey: string;
}

/**
 * `own` means an earlier registration from this form has it. That account is not on yet, so signing in would fail.
 * Otherwise the form cannot tell whether the account is on, so the message has to be true either way.
 */
function inUseMessage(field: RegistrationField, own: boolean): string {
  if (field === 'email') {
    return own
      ? 'An earlier registration already uses this email. Open the link we sent to it.'
      : 'Already registered. Sign in, or open the activation link we emailed you.';
  }
  return own
    ? 'An earlier registration already uses this phone number. Use another number.'
    : 'Already registered. Sign in, or use another number.';
}

export function useRegisterForm() {
  const service = useAccountService();
  const [values, setValues] = useState(emptyRegistration);
  const [errors, setErrors] = useState<RegistrationErrors>({});
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);
  const [submitted, setSubmitted] = useState<SubmittedRegistration | null>(null);
  /** Goes up each time a submit is turned down because of a field, so the page can move focus to it. */
  const [rejections, setRejections] = useState(0);
  const key = useRef<string | null>(null);
  const inFlight = useRef(false);
  /** Registrations sent from this form. The server keeps their email and phone even if the account is never turned on. */
  const registered = useRef<{ phone: string; registration: SubmittedRegistration }[]>([]);
  /** The one that has the email that was just turned down. Its activation email can be sent again. */
  const [earlier, setEarlier] = useState<SubmittedRegistration | null>(null);

  function change(field: RegistrationField, value: string) {
    if (inFlight.current) return;
    key.current = null;
    setValues((current) => ({ ...current, [field]: value }));
    setErrors((current) => ({
      ...current,
      [field]: undefined,
      ...(field === 'password' && { confirmPassword: undefined }),
      // The country decides how a local phone number is read.
      ...(field === 'countryOfResidence' && { phone: undefined }),
    }));
    setError('');
    if (field === 'email') setEarlier(null);
  }

  function rejectFields(fields: RegistrationErrors) {
    setErrors(fields);
    if (Object.keys(fields).length) setRejections((count) => count + 1);
  }

  function showSubmitted(registration: SubmittedRegistration) {
    setSubmitted(registration);
    setValues((current) => ({ ...current, password: '', confirmPassword: '' }));
  }

  async function submit() {
    if (inFlight.current || submitted) return;
    const validation = validateRegistration(values);
    rejectFields(validation);
    setError('');
    setEarlier(null);
    if (Object.keys(validation).length) return;

    // The same key on a retry makes the server finish the first attempt instead of starting a second one.
    const registrationKey = key.current ??= crypto.randomUUID();
    inFlight.current = true;
    setBusy(true);
    const email = values.email.trim();
    const phone = normalizePhone(values.phone, values.countryOfResidence);
    try {
      const result = await service.register({ ...values, phone }, registrationKey);
      const registration = { ...result, email, registrationKey };
      registered.current.push({ phone, registration });
      showSubmitted(registration);
    } catch (failure) {
      if (failure instanceof AccountError) {
        const fields: RegistrationErrors = {};
        const sameEmail = registered.current.find(
          ({ registration }) => registration.email.toLowerCase() === email.toLowerCase(),
        );
        const samePhone = registered.current.some((sent) => sent.phone === phone);
        for (const { field, message } of failure.fieldErrors) {
          if (!isRegistrationField(field)) continue;
          const inUse = failure.code === 'IDENTIFIER_IN_USE';
          fields[field] ??= inUse ? inUseMessage(field, field === 'email' ? !!sameEmail : samePhone) : message;
          if (inUse && field === 'email' && sameEmail) setEarlier(sameEmail.registration);
        }
        rejectFields(fields);
        if (failure.code === 'REGISTRATION_ATTEMPT_EXPIRED') {
          // The server cancelled this attempt for good; only a new key can register these details.
          key.current = null;
          setError('This took too long to finish. Try again.');
        } else if (!Object.keys(fields).length) {
          // Otherwise each field says what is wrong with it.
          setError(failure.message);
        }
      } else {
        setError('Registration could not be completed. Try again.');
      }
    } finally {
      inFlight.current = false;
      setBusy(false);
    }
  }

  /** Back from "Turn on your account" to the form. The details stay; the passwords have to be typed again. */
  function goBack() {
    key.current = null;
    setSubmitted(null);
  }

  /** To "Turn on your account" for the earlier registration, where its email can be sent again. */
  function openEarlier() {
    if (!earlier) return;
    showSubmitted(earlier);
    setEarlier(null);
    setErrors({});
  }

  return { values, errors, error, busy, submitted, earlier, rejections, change, submit, goBack, openEarlier };
}
