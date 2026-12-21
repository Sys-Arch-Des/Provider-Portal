import { useRef, useState } from 'react';
import { Link, useOutletContext, useSearchParams } from 'react-router';
import { Button } from '../components/common/Button';
import { AccountError, readActivationLink, type AccountService, type ActivationLink } from '../features/account/accountService';
import { useResendActivation } from '../features/account/useResendActivation';

export function ActivationPage() {
  const [params] = useSearchParams();
  const link = readActivationLink(params);

  if (link) return <ActivationForm key={params.toString()} link={link} />;

  return (
    <section className="account-card account-card--compact" aria-labelledby="activation-heading">
      <div className="account-intro">
        <h1 id="activation-heading">Invalid activation link</h1>
        <p>Open the full link from your activation email.</p>
      </div>
      <Link to="/register">Back to registration</Link>
    </section>
  );
}

type ActivationStep = 'confirm' | 'active' | 'expired' | 'resent' | 'invalid';

const content: Record<ActivationStep, { heading: string; description: string }> = {
  confirm: { heading: 'Turn on your account', description: 'Confirm this email address to activate your provider account.' },
  active: { heading: 'Your account is on', description: 'Your provider account is ready to use.' },
  expired: { heading: 'Activation link expired', description: 'Request a new email to activate your account.' },
  resent: { heading: 'Check your email', description: 'Open the new activation link to finish registration.' },
  invalid: { heading: 'Invalid activation link', description: 'Open the full link from your activation email.' },
};

function ActivationForm({ link }: { link: ActivationLink }) {
  const service = useOutletContext<AccountService>();
  const [step, setStep] = useState<ActivationStep>('confirm');
  const [activating, setActivating] = useState(false);
  const [activationError, setActivationError] = useState('');
  const activationInFlight = useRef(false);
  const resend = useResendActivation(service);
  const preview = step === 'resent' ? service.previewActivation?.(link.accountId) : undefined;
  const { heading, description } = content[step];
  const error = activationError || resend.error;

  async function activate() {
    if (activationInFlight.current) return;
    activationInFlight.current = true;
    setActivating(true);
    setActivationError('');
    try {
      await service.activate(link);
      setStep('active');
    } catch (failure) {
      if (failure instanceof AccountError && failure.status === 410) setStep('expired');
      else if (failure instanceof AccountError && failure.status === 404) setStep('invalid');
      else setActivationError('Activation could not be completed. Try again.');
    } finally {
      activationInFlight.current = false;
      setActivating(false);
    }
  }

  async function sendAgain() {
    const result = await resend.send(link);
    if (result) setStep(result.status === 'ACTIVE' ? 'active' : 'resent');
  }

  return (
    <section className="account-card account-card--compact" aria-labelledby="activation-heading">
      <div className="account-intro" aria-live="polite">
        <h1 id="activation-heading">{heading}</h1>
        <p>{description}</p>
      </div>
      {error && <p className="account-feedback account-feedback--error" role="alert">{error}</p>}
      {step === 'confirm' && (
        <Button variant="primary" busy={activating} onClick={() => void activate()}>Activate account</Button>
      )}
      {step === 'expired' && (
        <Button variant="primary" busy={resend.busy} onClick={() => void sendAgain()}>Send it again</Button>
      )}
      {step === 'active' && <Link className="ui-btn ui-btn--primary" to="/sign-in">Go to sign in</Link>}
      {step === 'invalid' && <Link to="/register">Back to registration</Link>}
      {preview && <Link to={preview}>Open mock activation link</Link>}
    </section>
  );
}
