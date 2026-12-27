import { useEffect, useRef } from 'react';
import { Link } from 'react-router';
import { Button } from '../../../components/common/Button';
import { SelectField } from '../../../components/common/SelectField';
import { TextField } from '../../../components/common/TextField';
import type { GoogleStop } from '../googleStops';
import { useGoogleRegistrationForm } from '../hooks/useGoogleRegistrationForm';
import { residenceCountries, type BusinessDetails } from '../registration';
import { AccountScreen } from './AccountScreen';

export interface GoogleRegistrationFormProps {
  registrationToken: string;
  /** The address Google confirmed. It cannot be changed here. */
  email: string;
  /** The portal page to open once signed in. */
  returnTo: string;
  onStop: (stop: GoogleStop) => void;
}

export function GoogleRegistrationForm({ registrationToken, email, returnTo, onStop }: GoogleRegistrationFormProps) {
  const { values, errors, error, busy, rejections, change, submit } = useGoogleRegistrationForm(registrationToken, onStop);
  const formRef = useRef<HTMLFormElement>(null);

  useEffect(() => {
    if (rejections) formRef.current?.querySelector<HTMLElement>('[aria-invalid="true"]')?.focus();
  }, [rejections]);

  function field(name: keyof BusinessDetails) {
    return {
      id: `google-register-${name}`,
      value: values[name],
      error: errors[name],
      onChange: (value: string) => change(name, value),
      required: true,
    };
  }

  return (
    <AccountScreen wide focusTitle title="Finish your registration"
      description={<>You’re registering as <strong>{email}</strong>, the email of your Google account.</>}>
      <form ref={formRef} className="account-form" noValidate onSubmit={(event) => {
        event.preventDefault();
        void submit();
      }}>
        {error && <p className="account-error" role="alert">{error}</p>}
        <div className="account-grid">
          <TextField {...field('companyName')} label="Company name" autoComplete="organization" />
          <TextField {...field('phone')} label="Phone" type="tel" autoComplete="tel" placeholder="+84 905 123 456" />
          <SelectField {...field('countryOfResidence')} label="Country of residence" options={residenceCountries}
            placeholder="Select a country" />
          <TextField {...field('address')} label="Address" autoComplete="street-address" />
        </div>
        <div className="account-actions account-actions--row">
          {/* aria-disabled instead of Button's busy (which sets disabled), so focus stays on the button while sending. */}
          <Button type="submit" variant="primary" aria-busy={busy || undefined} aria-disabled={busy || undefined}>
            {busy ? 'Creating account…' : 'Create account'}
          </Button>
        </div>
      </form>
      <p className="account-text">Already registered? <Link to="/sign-in" state={{ from: returnTo }}>Sign in</Link></p>
      <p className="account-note">You’ll sign in with Google, so you don’t need a password.</p>
    </AccountScreen>
  );
}
