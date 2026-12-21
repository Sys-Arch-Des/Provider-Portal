import { useState } from 'react';
import { Link, Outlet, ScrollRestoration } from 'react-router';
import { createMockAccountService } from './mockAccountService';
import './account.css';

export function AccountLayout() {
  const [accountService] = useState(createMockAccountService);

  return (
    <div className="account-shell">
      <header className="account-header">
        <Link className="ui-header__brand" to="/sign-in">
          RoomScanner <span>for providers</span>
        </Link>
      </header>
      <main className="account-main">
        <Outlet context={accountService} />
      </main>
      <ScrollRestoration />
    </div>
  );
}
