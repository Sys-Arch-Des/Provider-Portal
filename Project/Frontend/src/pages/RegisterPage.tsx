import { useState } from 'react';
import { Link, useOutletContext } from 'react-router';
import { Button } from '../components/common/Button';
import { Field } from '../components/common/Field';
import { PasswordRule } from '../components/common/PasswordRule';
import { SelectField } from '../components/common/SelectField';
import { TextField } from '../components/common/TextField';
import type { AccountService } from '../features/account/accountService';
import { residenceCountries, type RegistrationField } from '../features/account/registration';
import { useRegisterForm } from '../features/account/useRegisterForm';
import { useResendActivation } from '../features/account/useResendActivation';

export function RegisterPage() {
  const service = useOutletContext<AccountService>();
  const { values, errors, error, busy, submitted, change, submit } = useRegisterForm(service);

  if (submitted) {
    return (
      <RegistrationEmail
        service={service}
        accountId={submitted.accountId}
        email={submitted.email}
        registrationKey={submitted.registrationKey}
        alreadyActive={submitted.status === 'ACTIVE'}
      />
    );
  }

  function field(name: RegistrationField) {
    return {
      id: `register-${name}`,
      value: values[name],
      error: errors[name],
      onChange: (value: string) => change(name, value),
      disabled: busy,
      required: true,
    };
  }

  return (
    <section className="account-card" aria-labelledby="register-heading">
      <div className="account-intro">
        <h1 id="register-heading">Register</h1>
        <p>Create a provider account with your business details.</p>
      </div>
      <form className="account-form" noValidate onSubmit={(event) => {
        event.preventDefault();
        void submit();
      }}>
        {error && <p className="account-feedback account-feedback--error" role="alert">{error}</p>}
        <TextField {...field('companyName')} label="Company name" autoComplete="organization" />
        <Field {...field('address')} label="Business address">
          {(props) => <textarea {...props} className="ui-field__input account-address" autoComplete="street-address" rows={2} />}
        </Field>
        <SelectField {...field('countryOfResidence')} label="Country of residence" options={residenceCountries}
          placeholder="Select a country" />
        <div className="account-field-row">
          <TextField {...field('email')} label="Email address" type="email" autoComplete="email" />
          <TextField {...field('phone')} label="Phone number" type="tel" autoComplete="tel"
            description="Include the international calling code." />
        </div>
        <TextField {...field('password')} label="Password" type="password" autoComplete="new-password"
          description={<PasswordRule password={values.password} />} />
        <TextField {...field('confirmPassword')} label="Confirm password" type="password" autoComplete="new-password" />
        <Button type="submit" variant="primary" busy={busy}>{busy ? 'Creating account…' : 'Create account'}</Button>
      </form>
      <p className="account-footer">Already have an account? <Link to="/sign-in">Sign in</Link></p>
    </section>
  );
}

interface RegistrationEmailProps {
  service: AccountService;
  accountId: string;
  email: string;
  registrationKey: string;
  alreadyActive: boolean;
}

function RegistrationEmail({ service, accountId, email, registrationKey, alreadyActive }: RegistrationEmailProps) {
  const { busy, error, send } = useResendActivation(service);
  const [sent, setSent] = useState(false);
  const [active, setActive] = useState(alreadyActive);
  const preview = service.previewActivation?.(accountId);

  async function resend() {
    setSent(false);
    const result = await send({ accountId, registrationKey });
    if (result?.status === 'ACTIVE') setActive(true);
    if (result?.status === 'SENT') setSent(true);
  }

  return (
    <section className="account-card account-card--compact" aria-labelledby="register-result">
      <div className="account-intro">
        <h1 id="register-result">{active ? 'Your account is on' : 'Check your email'}</h1>
        <p>{active ? 'Your provider account is ready to use.' : <>Open the activation link sent to <strong>{email}</strong>.</>}</p>
      </div>
      {active ? (
        <Link className="ui-btn ui-btn--primary" to="/sign-in">Go to sign in</Link>
      ) : (
        <div className="account-actions">
          {sent && <p className="account-feedback" role="status">A new activation email was sent.</p>}
          {error && <p className="account-feedback account-feedback--error" role="alert">{error}</p>}
          <Button busy={busy} onClick={() => void resend()}>Send it again</Button>
          {preview && <Link to={preview}>Open mock activation link</Link>}
        </div>
      )}
    </section>
  );
}
