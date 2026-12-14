// Top navigation from the design. Skip it if your app shell already has one.
import { useEffect, useRef } from 'react';

export interface NavItem {
  label: string;
  href: string;
}

const DEFAULT_ITEMS: NavItem[] = [
  { label: 'Bookings', href: '/bookings' },
  { label: 'Guest view', href: '/guest-view' },
  { label: 'Rooms', href: '/rooms' },
  { label: 'Reviews', href: '/reviews' },
  { label: 'Promotions', href: '/promotions' },
  { label: 'Events', href: '/events' },
  { label: 'Profile', href: '/profile' },
];

export interface PortalHeaderProps {
  /** Label of the current page's nav item. */
  active?: string;
  propertyName: string;
  items?: NavItem[];
}

export function PortalHeader({ active, propertyName, items = DEFAULT_ITEMS }: PortalHeaderProps) {
  const navRef = useRef<HTMLElement>(null);

  // On narrow screens the nav scrolls sideways; keep the current page's link in view.
  useEffect(() => {
    const nav = navRef.current;
    const current = nav?.querySelector<HTMLElement>('[aria-current="page"]');
    if (!nav || !current) return;
    const overflowRight = current.offsetLeft + current.offsetWidth - (nav.scrollLeft + nav.clientWidth);
    if (overflowRight > 0) nav.scrollLeft += overflowRight;
  }, [active]);

  return (
    <header className="ui-header">
      <a className="ui-header__brand" href="/">
        RoomScanner <span>Partner</span>
      </a>
      <nav aria-label="Main" ref={navRef}>
        {items.map((i) => (
          <a key={i.href} href={i.href} aria-current={i.label === active ? 'page' : undefined}>
            {i.label}
          </a>
        ))}
      </nav>
      <span className="ui-header__property">{propertyName}</span>
    </header>
  );
}
