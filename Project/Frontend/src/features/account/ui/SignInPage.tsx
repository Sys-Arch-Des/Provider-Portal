// Sign in (SRS 2.2, Figma "2.1–2.2 Sign in").
import { useEffect, useRef } from 'react';
import { Link, Navigate, useLocation } from 'react-router';
import { Button } from '../../../components/common/Button';
import { TextField } from '../../../components/common/TextField';
import { useSignInForm } from '../hooks/useSignInForm';
import { useSessionStatus } from '../hooks/useSessionStatus';
import { AccountScreen } from './AccountScreen';

export function SignInPage() {
  const status = useSessionStatus();
  const { values, errors, error, busy, rejections, change, submit, fillDemoAccount } = useSignInForm();
  const formRef = useRef<HTMLFormElement>(null);
  // Set by RequireSession: the page the visitor asked for.
  const from = (useLocation().state as { from?: string } | null)?.from ?? '/';

  useEffect(() => {
    if (rejections) formRef.current?.querySelector<HTMLElement>('[aria-invalid="true"]')?.focus();
  }, [rejections]);

  if (status === 'active') return <Navigate to={from} replace />;

  return (
    <AccountScreen title="Sign in to your property" description="Use the email address or phone number you registered with.">
      <form ref={formRef} className="account-form" noValidate onSubmit={(event) => {
        event.preventDefault();
        void submit();
      }}>
        {status === 'expired' && !error && (
          <p className="account-feedback" role="status">Your session has ended. Sign in again to continue.</p>
        )}
        {error && <p className="account-feedback account-feedback--error" role="alert">{error}</p>}
        <TextField id="sign-in-identifier" label="Email address or phone number" autoComplete="username" required
          value={values.identifier} error={errors.identifier} onChange={(value) => change('identifier', value)} />
        <TextField id="sign-in-password" label="Password" type="password" autoComplete="current-password" required
          value={values.password} error={errors.password} onChange={(value) => change('password', value)} />
        {/* aria-disabled instead of Button's busy (which sets disabled), so focus stays on the button while sending. */}
        <Button type="submit" variant="primary" aria-busy={busy || undefined} aria-disabled={busy || undefined}>
          {busy ? 'Signing in…' : 'Sign in'}
        </Button>
      </form>
      {fillDemoAccount && (
        <p className="account-footer">
          This page uses sample data. <Button variant="link" onClick={fillDemoAccount}>Fill in the demo account</Button>
        </p>
      )}
      <p className="account-footer">New to RoomScanner? <Link to="/register">Register your property</Link></p>
    </AccountScreen>
  );
}
