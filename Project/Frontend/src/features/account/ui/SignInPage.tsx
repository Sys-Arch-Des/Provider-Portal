// Sign-in layout (SRS 2.2, Figma "2.1–2.2 Sign in"). Signing in itself comes with M2-34 (#163).
import { Link } from 'react-router';
import { Button } from '../../../components/common/Button';
import { TextField } from '../../../components/common/TextField';
import { AccountScreen } from './AccountScreen';

export function SignInPage() {
  return (
    <AccountScreen title="Sign in to your property" description="Use the email address or phone number you registered with.">
      <div className="account-form">
        <TextField label="Email address or phone number" autoComplete="username" />
        <TextField label="Password" type="password" autoComplete="current-password" />
        <Button variant="primary" disabled>Sign in</Button>
        <p className="account-footer">Sign-in is not available yet.</p>
      </div>
      <p className="account-footer">New to RoomScanner? <Link to="/register">Register your property</Link></p>
    </AccountScreen>
  );
}
