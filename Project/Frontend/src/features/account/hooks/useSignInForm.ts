import { useRef, useState } from 'react';
import { normalizePhone, phoneCountry } from '../registration';
import { useAccountService } from '../services/AccountServiceContext';
import { useProviderSession } from '../services/ProviderSessionContext';
import { AccountError, type Credentials } from '../services/accountService';

type CredentialErrors = Partial<Record<keyof Credentials, string>>;

/** An email as typed, or the international form of a phone number. No country is chosen here, so its form tells it. */
function readIdentifier(typed: string): string {
  return typed.includes('@') ? typed.trim() : normalizePhone(typed, phoneCountry(typed) ?? '');
}

export function useSignInForm() {
  const session = useProviderSession();
  const { demoAccount } = useAccountService();
  const [values, setValues] = useState<Credentials>({ identifier: '', password: '' });
  const [errors, setErrors] = useState<CredentialErrors>({});
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);
  /** Goes up each time a submit is turned down because of a field, so the page can move focus to it. */
  const [rejections, setRejections] = useState(0);
  const inFlight = useRef(false);

  function fill(next: Partial<Credentials>) {
    if (inFlight.current) return;
    setValues((current) => ({ ...current, ...next }));
    setErrors({});
    setError('');
  }

  function rejectFields(fields: CredentialErrors) {
    setErrors(fields);
    if (Object.keys(fields).length) setRejections((count) => count + 1);
  }

  async function submit() {
    if (inFlight.current) return;
    const identifier = readIdentifier(values.identifier);
    const invalid: CredentialErrors = {};
    if (!identifier) invalid.identifier = 'Enter your email address or phone number.';
    else if (!/@|^\+/.test(identifier)) {
      // Accounts store the full international number, so an incomplete one would only get the general refusal.
      invalid.identifier = 'Enter an email address or a full phone number, for example 0905 123 456 or +84 905 123 456.';
    }
    if (!values.password) invalid.password = 'Enter your password.';
    rejectFields(invalid);
    setError('');
    if (Object.keys(invalid).length) return;

    inFlight.current = true;
    setBusy(true);
    try {
      await session.signIn({ identifier, password: values.password });
    } catch (failure) {
      setError(failure instanceof AccountError ? failure.message : 'Sign-in could not be completed. Try again.');
    } finally {
      inFlight.current = false;
      setBusy(false);
    }
  }

  return {
    values, errors, error, busy, rejections, submit,
    change: (field: keyof Credentials, value: string) => fill({ [field]: value }),
    /** Only with the in-browser mock. */
    fillDemoAccount: demoAccount && (() => fill(demoAccount)),
  };
}
