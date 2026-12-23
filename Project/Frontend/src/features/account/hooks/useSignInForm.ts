import { useRef, useState } from 'react';
import { normalizePhone } from '../registration';
import { useAccountService } from '../services/AccountServiceContext';
import { useProviderSession } from '../services/ProviderSessionContext';
import { AccountError, type Credentials } from '../services/accountService';

type CredentialErrors = Partial<Record<keyof Credentials, string>>;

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
    const typed = values.identifier.trim();
    const missing: CredentialErrors = {};
    if (!typed) missing.identifier = 'Enter your email address or phone number.';
    if (!values.password) missing.password = 'Enter your password.';
    rejectFields(missing);
    setError('');
    if (Object.keys(missing).length) return;

    inFlight.current = true;
    setBusy(true);
    try {
      const identifier = typed.includes('@') ? typed : normalizePhone(typed);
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
