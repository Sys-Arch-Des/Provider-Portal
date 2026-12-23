// Sign-in layout (SRS 2.2, Figma "2.1–2.2 Sign in"). Signing in itself comes with M2-34 (#163).
import { Link } from 'react-router';
import { Button } from '../../../components/common/Button';
import { TextField } from '../../../components/common/TextField';
import { useToast } from '../../../components/common/Toast';
import { AccountScreen } from './AccountScreen';
import { GoogleButton } from './GoogleButton';

export function SignInPage() {
  const toast = useToast();

  return (
    <AccountScreen title="Sign in to your property">
      <div className="account-form">
        <TextField label="Email or phone" autoComplete="username" />
        <TextField label="Password" type="password" autoComplete="current-password" />
        <Button variant="link" className="account-forgot"
          onClick={() => toast.show({ message: 'Resetting a password is not available yet.', tone: 'info' })}>
          Forgot it?
        </Button>
        <div className="account-actions">
          <Button variant="primary" disabled>Sign in</Button>
        </div>
      </div>
      <p className="account-or">or</p>
      <div className="account-actions">
        <GoogleButton label="Continue with Google" />
      </div>
      <p className="account-text">New to RoomScanner? <Link to="/register">Register your property</Link></p>
    </AccountScreen>
  );
}
