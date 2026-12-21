import { useRef, useState } from 'react';
import { AccountError, type AccountService, type RegistrationResult } from './accountService';
import { emptyRegistration, isRegistrationField, validateRegistration, type RegistrationErrors, type RegistrationField } from './registration';

interface SubmittedRegistration extends RegistrationResult {
  email: string;
  registrationKey: string;
}

export function useRegisterForm(service: AccountService) {
  const [values, setValues] = useState(emptyRegistration);
  const [errors, setErrors] = useState<RegistrationErrors>({});
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);
  const [submitted, setSubmitted] = useState<SubmittedRegistration | null>(null);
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
    }));
    setError('');
  }

  async function submit() {
    if (inFlight.current || submitted) return;
    const validation = validateRegistration(values);
    setErrors(validation);
    setError('');
    if (Object.keys(validation).length) return;

    const registrationKey = key.current ??= crypto.randomUUID();
    inFlight.current = true;
    setBusy(true);
    try {
      const result = await service.register(values, registrationKey);
      setSubmitted({ ...result, email: values.email.trim(), registrationKey });
      setValues(emptyRegistration);
    } catch (failure) {
      if (failure instanceof AccountError) {
        const fields: RegistrationErrors = {};
        for (const { field, message } of failure.fieldErrors) {
          if (isRegistrationField(field)) fields[field] ??= message;
        }
        setErrors(fields);
        setError(failure.message);
      } else {
        setError('Registration could not be completed. Try again.');
      }
    } finally {
      inFlight.current = false;
      setBusy(false);
    }
  }

  return { values, errors, error, busy, submitted, change, submit };
}
