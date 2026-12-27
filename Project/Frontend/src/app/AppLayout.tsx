// Shared layout for every page: header, the routed page, and the phone tab bar.
import { Outlet, ScrollRestoration } from 'react-router';
import { PortalHeader } from '../components/common/PortalHeader';
import { MobileTabBar } from '../components/common/MobileTabBar';
import { AccountNameProvider, useAccountName } from '../features/profile';
import { NAV_ITEMS, TAB_ITEMS } from './navigation';
import '../components/common/ui.css';

export function AppLayout() {
  const { name, showName } = useAccountName();
  return (
    <div className="ui-shell">
      <PortalHeader accountName={name} items={NAV_ITEMS} />
      <main className="ui-shell__main">
        <AccountNameProvider onChange={showName}>
          <Outlet />
        </AccountNameProvider>
      </main>
      <MobileTabBar items={TAB_ITEMS} />
      <ScrollRestoration />
    </div>
  );
}
