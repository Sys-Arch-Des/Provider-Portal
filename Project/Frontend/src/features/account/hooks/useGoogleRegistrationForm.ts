import { useRef, useState } from 'react';
import { stopForFailure, type GoogleStop } from '../googleStops';
import { emptyDetails, isDetailField, normalizePhone, validateDetails, type BusinessDetails, type DetailErrors } from '../registration';
import { useAccountService } from '../services/AccountServiceContext';
import { useProviderSession } from '../services/ProviderSessionContext';
import { AccountError } from '../services/accountService';
import { useOnPage } from './useOnPage';

export function useGoogleRegistrationForm(registrationToken: string, onStop: (stop: GoogleStop) => void) {
  const service = useAccountService();
  const session = useProviderSession();
  const [values, setValues] = useState(emptyDetails);
  const [errors, setErrors] = useState<DetailErrors>({});
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);
  /** Goes up each time a submit is turned down because of a field, so the page can move focus to it. */
  const [rejections, setRejections] = useState(0);
  const inFlight = useRef(false);
  const onPage = useOnPage();

  function change(field: keyof BusinessDetails, value: string) {
    if (inFlight.current) return;
    setValues((current) => ({ ...current, [field]: value }));
    setErrors((current) => ({
      ...current,
      [field]: undefined,
      // The country decides how a local phone number is read.
      ...(field === 'countryOfResidence' && { phone: undefined }),
    }));
    setError('');
  }

  function rejectFields(fields: DetailErrors) {
    setErrors(fields);
    if (Object.keys(fields).length) setRejections((count) => count + 1);
  }

  async function submit() {
    if (inFlight.current) return;
    const invalid = validateDetails(values);
    rejectFields(invalid);
    setError('');
    if (Object.keys(invalid).length) return;

    inFlight.current = true;
    setBusy(true);
    try {
      // The same token on a retry makes the server finish the first submission instead of starting a second one.
      const phone = normalizePhone(values.phone, values.countryOfResidence);
      const tokens = await service.registerWithGoogle(registrationToken, { ...values, phone });
      // Someone who has moved on may have signed in to another account meanwhile.
      if (onPage.current) session.start(tokens);
    } catch (failure) {
      const stop = stopForFailure(failure);
      if (stop) {
        onStop(stop);
        return;
      }
      const fields: DetailErrors = {};
      for (const { field, message } of failure instanceof AccountError ? failure.fieldErrors : []) {
        if (isDetailField(field)) fields[field] ??= message;
      }
      rejectFields(fields);
      if (!Object.keys(fields).length) setError('Registration could not be completed. Try again.');
    } finally {
      inFlight.current = false;
      setBusy(false);
    }
  }

  return { values, errors, error, busy, rejections, change, submit };
}
