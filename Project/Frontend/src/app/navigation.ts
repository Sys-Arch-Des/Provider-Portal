// Navigation items for the header (desktop, tablet, burger menu) and the phone tab bar.
// Paths must match app/routes.tsx.
import type { NavItem } from '../components/common/PortalHeader';
import type { TabItem } from '../components/common/MobileTabBar';

export const NAV_ITEMS: NavItem[] = [
  { label: 'Bookings', to: '/bookings' },
  { label: 'Guest view', to: '/guest-view' },
  { label: 'Rooms', to: '/rooms' },
  { label: 'Search', to: '/search' },
  { label: 'Reviews', to: '/reviews' },
  { label: 'Promotions', to: '/promotions' },
  { label: 'Events', to: '/events' },
  { label: 'Profile', to: '/profile' },
];

/** Pages reached through "More" on phones; "More" stays highlighted on them. */
export const MORE_ITEMS: NavItem[] = [
  { label: 'Guest view', to: '/guest-view' },
  { label: 'Promotions', to: '/promotions' },
  { label: 'Events', to: '/events' },
  { label: 'Profile', to: '/profile' },
];

/** Phone tab bar (Figma 63:149). */
export const TAB_ITEMS: TabItem[] = [
  { label: 'Bookings', to: '/bookings' },
  { label: 'Rooms', to: '/rooms' },
  { label: 'Search', to: '/search' },
  { label: 'Reviews', to: '/reviews' },
  { label: 'More', to: '/more', alsoActiveFor: MORE_ITEMS.map((i) => i.to) },
];
