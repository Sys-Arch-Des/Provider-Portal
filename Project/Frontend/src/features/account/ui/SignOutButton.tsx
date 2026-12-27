// "Sign out" (PP-LOGIN-M03) for any portal page. Shows its own error, because the page stays open when it fails.
import { Button } from '../../../components/common/Button';
import { useSignOut } from '../hooks/useSignOut';
import './account.css';

export function SignOutButton() {
  const { signOut, busy, failed } = useSignOut();
  return (
    <>
      {/* aria-disabled instead of Button's busy (which sets disabled), so focus stays on the button while sending. */}
      <Button variant="link" aria-busy={busy || undefined} aria-disabled={busy || undefined} onClick={() => void signOut()}>
        {busy ? 'Signing out…' : 'Sign out'}
      </Button>
      {failed && (
        <p className="account-error account-sign-out-error" role="alert">
          We could not finish signing you out. Try again. If it keeps failing, close this tab to end the session here.
        </p>
      )}
    </>
  );
}
