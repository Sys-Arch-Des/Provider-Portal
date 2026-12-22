// Page for SRS 2.3 "Password and sign-in" (Figma "2.3 Password and sign-in" and "M · 2.3 Password and sign-in").
// Composes useSignInMethods with presentational markup; it has no backend calls of its own (FE-L02).
// Shows the Password and Google rows only. The Figma "Where you're signed in" devices section is left out: it needs
// session endpoints that are not in the SRS or the Account Service tasks (review of M2-29, option A).
// Desktop: profile side nav on the left. Phones and tablets: a "‹ Property profile" back link instead.
import { Fragment } from 'react';
import { Link } from 'react-router';
import { Button } from '../../../components/common/Button';
import { useToast } from '../../../components/common/Toast';
import { useSignInMethods, type SignInMethods } from '../hooks/useSignInMethods';
import { ssoName } from '../ssoName';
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

export function PasswordSignInPage({ profileHref = '/profile', onChangePassword, onConnectGoogle }: PasswordSignInPageProps) {
  const signIn = useSignInMethods();
  const toast = useToast();

  const notReady = (what: string) => () =>
    toast.show({ message: `${what} is not available yet.`, tone: 'info' });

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
          <MethodList
            data={signIn.data}
            onChangePassword={onChangePassword ?? notReady('Changing the password')}
            onConnectGoogle={onConnectGoogle ?? notReady('Connecting Google')}
          />
        )}
      </div>
    </div>
  );
}

function MethodList({
  data,
  onChangePassword,
  onConnectGoogle,
}: {
  data: SignInMethods;
  onChangePassword: () => void;
  onConnectGoogle: () => void;
}) {
  const sso = data.authType === 'SSO';

  return (
    <ul className="pp-signin__methods" aria-label="Sign-in methods">
      <li className="pp-signin__row">
        <div className="pp-signin__text">
          <h2 className="pp-signin__label">Password</h2>
          {sso ? (
            // SSO accounts have no local password, so there is nothing to change (issue #136).
            <p className="pp-signin__desc">
              You sign in with {ssoName(data.ssoProvider)}, so this account has no password to change.
            </p>
          ) : (
            <p className="pp-signin__desc">
              Sign in with <BreakableEmail email={data.email} />
              {data.phone && (
                <>
                  {' '}
                  or <span className="pp-signin__nowrap">{data.phone}</span>
                </>
              )}
              .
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
              ? 'Connected. You sign in with Google.'
              : sso
                ? 'Not connected.'
                : 'Not connected. Connect it to sign in without a password.'}
          </p>
        </div>
        {!data.googleConnected && !sso && <Button onClick={onConnectGoogle}>Connect Google</Button>}
      </li>
    </ul>
  );
}

/** Lets a long email wrap after "@" and before each "." on narrow screens, instead of mid-word. */
function BreakableEmail({ email }: { email: string }) {
  const parts = email.split(/(?<=@)|(?=\.)/);
  return (
    <>
      {parts.map((part, i) => (
        <Fragment key={i}>
          {i > 0 && <wbr />}
          {part}
        </Fragment>
      ))}
    </>
  );
}
