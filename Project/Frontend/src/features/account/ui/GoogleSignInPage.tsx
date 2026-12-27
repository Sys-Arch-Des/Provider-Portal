// The page Account Service opens after Google (SRS 2.1 and 2.2). Figma has no frames for it, so the form follows
// "2.1 Register" and the messages follow "2.1 Activation link expired".
import { useEffect, useState } from 'react';
import { Link, Navigate } from 'react-router';
import { Button } from '../../../components/common/Button';
import type { GoogleStop } from '../googleStops';
import { useGoogleAnswer, type GoogleAnswer } from '../hooks/useGoogleAnswer';
import { useGoogleSignIn } from '../hooks/useGoogleSignIn';
import { useSampleGoogleAnswers } from '../hooks/useSampleGoogleAnswers';
import { useSessionStatus } from '../hooks/useSessionStatus';
import { forgetGoogleReturnTo, readGoogleReturnTo } from '../hooks/useStartGoogle';
import { AccountScreen } from './AccountScreen';
import { GoogleButton } from './GoogleButton';
import { GoogleRegistrationForm } from './GoogleRegistrationForm';

const NO_ANSWER: GoogleAnswer = { visit: '', code: null, error: null };

export function GoogleSignInPage() {
  const status = useSessionStatus();
  const answer = useGoogleAnswer();
  const samples = useSampleGoogleAnswers();
  const [returnTo] = useState(readGoogleReturnTo);

  useEffect(() => {
    if (status === 'active') forgetGoogleReturnTo();
  }, [status]);

  if (status === 'active') return <Navigate to={returnTo} replace />;
  if (!answer && samples) return <SampleAnswers answers={samples} />;
  const { visit, code, error } = answer ?? NO_ANSWER;
  return <GoogleResult key={visit} code={code} error={error} returnTo={returnTo} />;
}

function GoogleResult({ code, error, returnTo }: { code: string | null; error: string | null; returnTo: string }) {
  const { step, tryAgain, stop } = useGoogleSignIn({ code, error });

  switch (step.name) {
    case 'checking':
      return <AccountScreen title="Signing you in…" focusTitle />;
    case 'details':
      return <GoogleRegistrationForm {...step.registration} returnTo={returnTo} onStop={stop} />;
    case 'interrupted':
      return (
        <AccountScreen title="Sign-in could not be completed" focusTitle
          description="Google confirmed your account, but we could not sign you in. Try again.">
          <div className="account-actions">
            <Button variant="primary" onClick={() => void tryAgain()}>Try again</Button>
            <BackToSignIn returnTo={returnTo} />
          </div>
        </AccountScreen>
      );
    case 'stopped':
      return <Stopped {...step.stop} returnTo={returnTo} />;
  }
}

function Stopped({ title, description, canRetry, returnTo }: GoogleStop & { returnTo: string }) {
  return (
    <AccountScreen title={title} description={description} focusTitle>
      <div className="account-actions">
        {canRetry && <GoogleButton variant="primary" label="Continue with Google" returnTo={returnTo} />}
        <BackToSignIn returnTo={returnTo} primary={!canRetry} />
      </div>
    </AccountScreen>
  );
}

function BackToSignIn({ returnTo, primary }: { returnTo: string; primary?: boolean }) {
  return (
    <Link className={`ui-btn ui-btn--${primary ? 'primary' : 'secondary'}`} to="/sign-in" state={{ from: returnTo }}>
      Back to sign in
    </Link>
  );
}

/** Only with the in-browser mock, in place of Google's own page. */
function SampleAnswers({ answers }: { answers: { label: string; hash: string }[] }) {
  return (
    <AccountScreen title="Sample Google sign-in" focusTitle
      description="This page uses sample data, so Google does not open. Choose what happens there.">
      {answers.map(({ label, hash }) => <Link key={hash} to={{ hash }}>{label}</Link>)}
    </AccountScreen>
  );
}
