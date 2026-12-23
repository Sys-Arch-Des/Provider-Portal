// Figma "2.1 Account is on". The activation link does not carry the company name, so the text says "Your property".
import { Link } from 'react-router';
import { AccountScreen } from './AccountScreen';

const check = (
  <svg className="account-wide-only" width="56" height="56" viewBox="0 0 56 56" fill="none" aria-hidden="true">
    <circle cx="28" cy="28" r="27" fill="var(--pp-account-check)" />
    <path d="M17 28.5 25 36 39 20.5" stroke="var(--pp-ink-inverse)" strokeWidth="3" strokeLinecap="round" strokeLinejoin="round" />
  </svg>
);

export function AccountIsOn() {
  return (
    <AccountScreen focusTitle icon={check} title="Your account is on"
      description="Your property is registered. Sign in, then add your properties and rooms so guests can find you.">
      <div className="account-actions">
        <Link className="ui-btn ui-btn--primary" to="/sign-in">Sign in</Link>
      </div>
    </AccountScreen>
  );
}
