// Signed-out pages (Figma 2.1 and 2.1–2.2 Sign in): the page on the left and a photo on the right; on tablets and
// phones the photo is a band on top.
import { Link, Outlet, ScrollRestoration } from 'react-router';
import './account.css';

export function AccountLayout() {
  return (
    <div className="account-shell">
      <div className="account-side">
        <header>
          <Link className="account-brand" to="/sign-in">RoomScanner <span>Partner</span></Link>
        </header>
        <main className="account-main">
          <Outlet />
        </main>
      </div>
      {/* Decorative. Figma has no photo yet either: the frame is this colour with "replace with photo" on it. */}
      <div className="account-photo" aria-hidden="true" />
      <ScrollRestoration />
    </div>
  );
}
