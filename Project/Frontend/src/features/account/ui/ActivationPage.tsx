// The page an activation link opens (SRS 2.1, Figma "2.1 Account is on" and "2.1 Activation link expired").
// Opening the link is not enough: mail scanners open links too, so the provider confirms with a button.
import { Link } from 'react-router';
import { Button } from '../../../components/common/Button';
import { useActivation, type ActivationStep } from '../hooks/useActivation';
import { useActivationLink } from '../hooks/useActivationLink';
import { useMockActivationLink } from '../hooks/useMockActivationLink';
import { AccountIsOn } from './AccountIsOn';
import { AccountScreen } from './AccountScreen';

const content: Record<Exclude<ActivationStep, 'active'>, { title: string; description: string }> = {
  confirm: { title: 'Turn on your account', description: 'Confirm that this is your email, then sign in with your email or phone.' },
  expired: {
    title: 'This link has expired',
    description: 'Activation links work for 24 hours. We can send a new one to the same email. Older links stop working once a new one is sent.',
  },
  resent: { title: 'Check your email', description: 'We sent a new activation link. Open it within 24 hours to turn on your account.' },
  invalid: { title: 'This link is not valid', description: 'Open the full link from your activation email.' },
};

const backToSignIn = <Link className="ui-btn ui-btn--secondary" to="/sign-in">Back to sign in</Link>;

export function ActivationPage() {
  const link = useActivationLink();

  if (link) return <Activation key={`${link.accountId}/${link.version}/${link.token}`} link={link} />;

  return <InvalidLink />;
}

function InvalidLink({ focusTitle }: { focusTitle?: boolean }) {
  return (
    <AccountScreen {...content.invalid} focusTitle={focusTitle}>
      <div className="account-actions">{backToSignIn}</div>
      <Link to="/register">Back to registration</Link>
    </AccountScreen>
  );
}

function Activation({ link }: { link: NonNullable<ReturnType<typeof useActivationLink>> }) {
  const { step, busy, error, activate, sendNewLink } = useActivation(link);
  const mockLink = useMockActivationLink(step === 'resent' ? link.accountId : undefined);
  const busyProps = { 'aria-busy': busy || undefined, 'aria-disabled': busy || undefined };

  if (step === 'active') return <AccountIsOn />;
  if (step === 'invalid') return <InvalidLink focusTitle />;

  return (
    <AccountScreen {...content[step]} focusTitle={step !== 'confirm'}>
      {error && <p className="account-error" role="alert">{error}</p>}
      <div className="account-actions">
        {step === 'confirm' && (
          <Button variant="primary" {...busyProps} onClick={() => void activate()}>Turn on account</Button>
        )}
        {step === 'expired' && (
          <Button variant="primary" {...busyProps} onClick={() => void sendNewLink()}>Send a new link</Button>
        )}
        {step !== 'confirm' && backToSignIn}
      </div>
      {step === 'expired' && <Link to="/register">Wrong email? Go back</Link>}
      {mockLink && <Link to={mockLink}>Open mock activation link</Link>}
    </AccountScreen>
  );
}
