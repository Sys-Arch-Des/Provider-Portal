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
  }

  function rejectFields(fields: RegistrationErrors) {
    setErrors(fields);
    if (Object.keys(fields).length) setRejections((count) => count + 1);
  }

  async function submit() {
    if (inFlight.current || submitted) return;
    const validation = validateRegistration(values);
    rejectFields(validation);
    setError('');
    if (Object.keys(validation).length) return;

    // The same key on a retry makes the server finish the first attempt instead of starting a second one.
    const registrationKey = key.current ??= crypto.randomUUID();
    inFlight.current = true;
    setBusy(true);
    try {
      const result = await service.register({ ...values, phone: normalizePhone(values.phone, values.countryOfResidence) }, registrationKey);
      setSubmitted({ ...result, email: values.email.trim(), registrationKey });
      setValues((current) => ({ ...current, password: '', confirmPassword: '' }));
    } catch (failure) {
      if (failure instanceof AccountError) {
        const fields: RegistrationErrors = {};
        for (const { field, message } of failure.fieldErrors) {
          if (!isRegistrationField(field)) continue;
          fields[field] ??= failure.code === 'IDENTIFIER_IN_USE' ? 'Already registered. Sign in instead.' : message;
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

  return { values, errors, error, busy, submitted, rejections, change, submit, goBack };
}
