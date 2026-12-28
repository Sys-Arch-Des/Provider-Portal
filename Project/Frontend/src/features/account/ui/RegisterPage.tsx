// Registration (SRS 2.1, Figma "2.1 Register", "2.1 Register · fix these fields" and "2.1 Turn on your account").
import { useEffect, useRef, useState } from 'react';
import { Link } from 'react-router';
import { Button } from '../../../components/common/Button';
import { PasswordRule } from '../../../components/common/PasswordRule';
import { SelectField } from '../../../components/common/SelectField';
import { TextField } from '../../../components/common/TextField';
import { useMockActivationLink } from '../hooks/useMockActivationLink';
import { useRegisterForm, type SubmittedRegistration } from '../hooks/useRegisterForm';
import { useResendActivation } from '../hooks/useResendActivation';
import { residenceCountries, type RegistrationField } from '../registration';
import { AccountIsOn } from './AccountIsOn';
import { AccountScreen } from './AccountScreen';
import { GoogleButton } from './GoogleButton';

export function RegisterPage() {
  const {
    values, errors, error, busy, submitted, earlier, rejections, change, submit, goBack, openEarlier,
  } = useRegisterForm();
  const formRef = useRef<HTMLFormElement>(null);
  const [cameBack, setCameBack] = useState(false);

  useEffect(() => {
    if (rejections) formRef.current?.querySelector<HTMLElement>('[aria-invalid="true"]')?.focus();
  }, [rejections]);

  if (submitted) {
    return <TurnOnAccount registration={submitted} onBack={() => {
      setCameBack(true);
      goBack();
    }} />;
  }

  function field(name: RegistrationField) {
    return {
      id: `register-${name}`,
      value: values[name],
      error: errors[name],
      onChange: (value: string) => change(name, value),
      required: true,
    };
  }

  return (
    <AccountScreen wide title="Register your property" focusTitle={cameBack}
      description="One account for the whole property. Your front desk signs in with it.">
      <form ref={formRef} className="account-form" noValidate onSubmit={(event) => {
        event.preventDefault();
        void submit();
      }}>
        {error && <p className="account-error" role="alert">{error}</p>}
        <div className="account-grid">
          <TextField {...field('companyName')} label="Company name" autoComplete="organization" />
          <TextField {...field('email')} label="Email" type="email" autoComplete="email" />
          <TextField {...field('phone')} label="Phone" type="tel" autoComplete="tel" placeholder="+84 905 123 456" />
          <SelectField {...field('countryOfResidence')} label="Country of residence" options={residenceCountries}
            placeholder="Select a country" />
          <TextField {...field('address')} label="Address" autoComplete="street-address" />
          <TextField {...field('password')} label="Password" type="password" autoComplete="new-password"
            describedBy="register-password-rules" />
          <TextField {...field('confirmPassword')} label="Repeat password" type="password" autoComplete="new-password" />
        </div>
        <PasswordRule id="register-password-rules" password={values.password} />
        {earlier && (
          <p className="account-text">
            No activation email? <Button variant="link" onClick={openEarlier}>Back to “Turn on your account”</Button>
          </p>
        )}
        <div className="account-actions account-actions--row">
          {/* aria-disabled instead of Button's busy (which sets disabled), so focus stays on the button while sending. */}
          <Button type="submit" variant="primary" aria-busy={busy || undefined} aria-disabled={busy || undefined}>
            {busy ? 'Creating account…' : 'Create account'}
          </Button>
          <GoogleButton label="Register with Google" />
        </div>
      </form>
      <p className="account-text">Already registered? <Link to="/sign-in">Sign in</Link></p>
      <p className="account-note">
        We’ll email you a link to turn your account on. <span className="account-wide-only">You can sign in once you’ve opened it.</span>
      </p>
    </AccountScreen>
  );
}

function TurnOnAccount({ registration, onBack }: { registration: SubmittedRegistration; onBack: () => void }) {
  const { accountId, email, registrationKey } = registration;
  const { busy, error, send } = useResendActivation();
  const [sent, setSent] = useState(false);
  const [active, setActive] = useState(registration.status === 'ACTIVE');
  const mockLink = useMockActivationLink(accountId);

  async function resend() {
    setSent(false);
    const result = await send({ accountId, registrationKey });
    if (result?.status === 'ACTIVE') setActive(true);
    else if (result) setSent(true);
  }

  if (active) return <AccountIsOn />;

  return (
    <AccountScreen focusTitle title="Turn on your account"
      description={<>We sent an activation link to {email}. Open it within 24 hours, then sign in with your email or phone.</>}>
      {sent && <p className="account-note" role="status">A new activation email was sent.</p>}
      {error && <p className="account-error" role="alert">{error}</p>}
      <div className="account-actions">
        <Link className="ui-btn ui-btn--primary" to="/sign-in">I’ve opened the link</Link>
        <Button aria-busy={busy || undefined} aria-disabled={busy || undefined} onClick={() => void resend()}>
          Send it again
        </Button>
      </div>
      <Button variant="link" onClick={onBack}>Wrong email? Go back</Button>
      {mockLink && <Link to={mockLink}>Open mock activation link</Link>}
    </AccountScreen>
  );
}
