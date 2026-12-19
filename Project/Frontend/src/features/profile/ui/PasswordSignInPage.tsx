// Page for SRS 2.3 "Password and sign-in" (Figma "2.3 Password and sign-in" and "M · 2.3 Password and sign-in").
// Composes useSignInSettings with presentational markup; it has no backend calls of its own (FE-L02).
// Desktop: profile side nav on the left. Phones and tablets: a "‹ Property profile" back link instead.
import { Link } from 'react-router';
import { Button } from '../../../components/common/Button';
import { ConfirmDialog } from '../../../components/common/ConfirmDialog';
import { useToast } from '../../../components/common/Toast';
import { useConfirmDialog } from '../../../components/headless/useConfirmDialog';
import { formatChangedOn, formatLastActive, useSignInSettings } from '../hooks/useSignInSettings';
import type { SignInSession, SignInSettings } from '../types';
import { ProfileSideNav } from './ProfileSideNav';
import '../../../components/common/ui.css';
import './signin.css';

export interface PasswordSignInPageProps {
  /** Where "Property profile" (back link and side nav) goes. */
  profileHref?: string;
  /** Opens the change-password flow. Not built yet (no Figma frame); without it the button says so in a toast. */
  onChangePassword?: () => void;
  /** Starts linking a Google account. Not built yet; without it the button says so in a toast. */
  onConnectGoogle?: () => void;
}

const SSO_NAME: Record<NonNullable<SignInSettings['ssoProvider']>, string> = {
  GOOGLE: 'Google',
  MICROSOFT: 'Microsoft',
  FACEBOOK: 'Facebook',
};

export function PasswordSignInPage({ profileHref = '/profile', onChangePassword, onConnectGoogle }: PasswordSignInPageProps) {
  const signIn = useSignInSettings();
  const toast = useToast();
  const dialog = useConfirmDialog();

  const notReady = (what: string) => () =>
    toast.show({ message: `${what} is not available yet.`, tone: 'info' });

  const signOut = async (session: SignInSession) => {
    const result = await signIn.signOut(session);
    toast.show({ message: result.message, tone: result.ok ? 'ok' : 'danger' });
  };

  const signOutEverywhere = async () => {
    const answer = await dialog.confirm({
      title: 'Sign out everywhere?',
      message: 'Every other device is signed out straight away. This device stays signed in.',
      confirmLabel: 'Sign out everywhere',
      tone: 'danger',
    });
    if (!answer.confirmed) return;
    const result = await signIn.signOutEverywhere();
    toast.show({ message: result.message, tone: result.ok ? 'ok' : 'danger' });
  };

  return (
    <div className="pp-signin">
      <Link className="pp-signin__back" to={profileHref}>
        <span aria-hidden="true">‹ </span>Property profile
      </Link>
      <h1 className="ui-page__title pp-signin__title">Password and sign-in</h1>
      <ProfileSideNav profileHref={profileHref} />

      <div className="pp-signin__main">
        {signIn.state === 'loading' && (
          <p className="pp-signin__status" aria-busy="true">
            Loading sign-in settings…
          </p>
        )}
        {signIn.state === 'error' && (
          <div className="pp-signin__status">
            <p role="alert">We could not load your sign-in settings.</p>
            <Button onClick={signIn.reload}>Try again</Button>
          </div>
        )}
        {signIn.state === 'ready' && signIn.data && (
          <>
            <SignInMethods
              data={signIn.data}
              onChangePassword={onChangePassword ?? notReady('Changing the password')}
              onConnectGoogle={onConnectGoogle ?? notReady('Connecting Google')}
            />

            <section className="pp-signin__devices" aria-labelledby="pp-signin-devices">
              <div className="pp-signin__devices-head">
                <h2 id="pp-signin-devices" className="pp-signin__label">
                  Where you’re signed in
                </h2>
                {signIn.hasOtherSessions && (
                  <Button
                    variant="link"
                    className="pp-signin__danger-link"
                    busy={signIn.signingOutAll}
                    onClick={() => void signOutEverywhere()}
                  >
                    {signIn.signingOutAll ? 'Signing out…' : 'Sign out everywhere'}
                  </Button>
                )}
              </div>
              <ul className="pp-signin__list">
                {signIn.data.sessions.map((s) => (
                  <SessionRow
                    key={s.id}
                    session={s}
                    busy={signIn.pendingIds.has(s.id) || signIn.signingOutAll}
                    onSignOut={() => void signOut(s)}
                  />
                ))}
              </ul>
              <p className="pp-signin__note">
                You stay signed in for {signIn.data.sessionDays} days on each device. Signing out ends that device’s
                session straight away.
              </p>
            </section>
          </>
        )}
      </div>

      <ConfirmDialog dialog={dialog} />
    </div>
  );
}

function SignInMethods({
  data,
  onChangePassword,
  onConnectGoogle,
}: {
  data: SignInSettings;
  onChangePassword: () => void;
  onConnectGoogle: () => void;
}) {
  const sso = data.authType === 'SSO';
  const ssoName = data.ssoProvider ? SSO_NAME[data.ssoProvider] : 'single sign-on';

  return (
    <ul className="pp-signin__methods" aria-label="Sign-in methods">
      <li className="pp-signin__row">
        <div className="pp-signin__text">
          <h2 className="pp-signin__label">Password</h2>
          {sso ? (
            // SSO accounts have no local password, so there is nothing to change (issue #136).
            <p className="pp-signin__desc">
              You sign in with {ssoName}, so this account has no password to change.
            </p>
          ) : (
            <p className="pp-signin__desc">
              {data.passwordChangedAt ? `Changed on ${formatChangedOn(data.passwordChangedAt)}.` : 'Set.'}
              <span className="pp-signin__wide-only">
                {' '}
                Sign in with {data.email}
                {data.phone && (
                  <>
                    {' '}
                    or <span className="pp-signin__nowrap">{data.phone}</span>
                  </>
                )}
                .
              </span>
            </p>
          )}
        </div>
        {!sso && <Button onClick={onChangePassword}>Change password</Button>}
      </li>
      <li className="pp-signin__row">
        <div className="pp-signin__text">
          <h2 className="pp-signin__label">Google</h2>
          <p className="pp-signin__desc">
            {data.googleConnected
              ? sso
                ? 'Connected. You sign in with Google.'
                : 'Connected. You can sign in with Google or your password.'
              : 'Not connected. Connect it to sign in without a password.'}
          </p>
        </div>
        {!data.googleConnected && !sso && <Button onClick={onConnectGoogle}>Connect Google</Button>}
      </li>
    </ul>
  );
}

function SessionRow({ session, busy, onSignOut }: { session: SignInSession; busy: boolean; onSignOut: () => void }) {
  const name = `${session.device} · ${session.browser}`;
  return (
    <li className="pp-signin__row pp-signin__row--device">
      <div className="pp-signin__text">
        <p className="pp-signin__label">{name}</p>
        <p className="pp-signin__meta">
          {session.city} ·{' '}
          {session.current ? (
            <>
              this device<span className="pp-signin__phone-only"> · signed in now</span>
            </>
          ) : (
            formatLastActive(session.lastActiveAt)
          )}
        </p>
      </div>
      {session.current ? (
        <span className="pp-signin__now pp-signin__wide-only">Signed in now</span>
      ) : (
        <Button className="pp-signin__signout" busy={busy} aria-label={`Sign out ${name}`} onClick={onSignOut}>
          Sign out
        </Button>
      )}
    </li>
  );
}
