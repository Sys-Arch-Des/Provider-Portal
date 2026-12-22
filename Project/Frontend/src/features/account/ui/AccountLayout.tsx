// Signed-out pages (Figma 2.1 and 2.1–2.2 Sign in): the page on the left and a photo on the right; on tablets and
// phones the photo is a band on top.
import { Link, Outlet, ScrollRestoration } from 'react-router';
import './account.css';

export function AccountLayout() {
  return (
    <div className="account-shell">
      <div className="account-side">
        <header className="account-header">
          <Link className="ui-header__brand" to="/sign-in">
            RoomScanner <span>for providers</span>
          </Link>
        </header>
        <main className="account-main">
          <Outlet />
        </main>
      </div>
      {/* Decorative. Placeholder colours until the photo is exported from Figma. */}
      <div className="account-photo" aria-hidden="true" />
      <ScrollRestoration />
    </div>
  );
}
