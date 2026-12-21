import { Link } from 'react-router';
import { Button } from '../components/common/Button';
import { TextField } from '../components/common/TextField';

export function SignInPage() {
  return (
    <section className="account-card account-card--compact" aria-labelledby="sign-in-heading">
      <div className="account-intro">
        <h1 id="sign-in-heading">Sign in</h1>
        <p>Sign in to your provider account.</p>
      </div>
      <div className="account-form">
        <TextField label="Email address or phone number" autoComplete="username" />
        <TextField label="Password" type="password" autoComplete="current-password" />
        <Button variant="primary" disabled>Sign in</Button>
        <p className="account-footer">Sign-in is unavailable in this preview.</p>
      </div>
      <p className="account-footer">New to RoomScanner? <Link to="/register">Create an account</Link></p>
    </section>
  );
}
