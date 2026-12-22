// The page an activation link opens (SRS 2.1, Figma "2.1 Account is on" and "2.1 Activation link expired").
// Opening the link is not enough: mail scanners open links too, so the provider confirms with a button.
import { Link } from 'react-router';
import { Button } from '../../../components/common/Button';
import { useActivation, type ActivationStep } from '../hooks/useActivation';
import { useActivationLink } from '../hooks/useActivationLink';
import { useMockActivationLink } from '../hooks/useMockActivationLink';
import { AccountScreen } from './AccountScreen';

const content: Record<ActivationStep, { title: string; description: string }> = {
  confirm: { title: 'Turn on your account', description: 'Confirm this email address to turn on your provider account.' },
  active: { title: 'Your account is on', description: 'Your provider account is ready to use.' },
  expired: { title: 'This link has expired', description: 'We can send a new one to the same email address.' },
  resent: { title: 'Check your email', description: 'Open the new link to turn on your account.' },
  invalid: { title: 'This link is not valid', description: 'Open the full link from your activation email.' },
};

export function ActivationPage() {
  const link = useActivationLink();

  if (link) return <Activation key={`${link.accountId}/${link.version}/${link.token}`} link={link} />;

  return (
    <AccountScreen {...content.invalid}>
      <Link to="/register">Back to registration</Link>
    </AccountScreen>
  );
}

function Activation({ link }: { link: NonNullable<ReturnType<typeof useActivationLink>> }) {
  const { step, busy, error, activate, sendNewLink } = useActivation(link);
  const mockLink = useMockActivationLink(step === 'resent' ? link.accountId : undefined);
  const busyProps = { 'aria-busy': busy || undefined, 'aria-disabled': busy || undefined };

  return (
    <AccountScreen {...content[step]} focusTitle={step !== 'confirm'}>
      <div className="account-actions">
        {error && <p className="account-feedback account-feedback--error" role="alert">{error}</p>}
        {step === 'confirm' && (
          <Button variant="primary" {...busyProps} onClick={() => void activate()}>Turn on account</Button>
        )}
        {step === 'expired' && (
          <Button variant="primary" {...busyProps} onClick={() => void sendNewLink()}>Send a new link</Button>
        )}
        {step === 'active' && <Link className="ui-btn ui-btn--primary" to="/sign-in">Go to sign in</Link>}
        {step === 'invalid' && <Link to="/register">Back to registration</Link>}
        {mockLink && <Link to={mockLink}>Open mock activation link</Link>}
      </div>
    </AccountScreen>
  );
}
