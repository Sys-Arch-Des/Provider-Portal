// Shared layout for every page: header, the routed page, and the phone tab bar.
import { Outlet, ScrollRestoration } from 'react-router';
import { PortalHeader } from '../components/common/PortalHeader';
import { MobileTabBar } from '../components/common/MobileTabBar';
import { NAV_ITEMS, TAB_ITEMS } from './navigation';
import '../components/common/ui.css';

// Until 2.2 Login provides the session, the property name is fixed.
const PROPERTY_NAME = 'Lotus Riverside Hotel';

export function AppLayout() {
  return (
    <div className="ui-shell">
      <PortalHeader propertyName={PROPERTY_NAME} items={NAV_ITEMS} />
      <main className="ui-shell__main">
        <Outlet />
      </main>
      <MobileTabBar items={TAB_ITEMS} />
      <ScrollRestoration />
    </div>
  );
}
