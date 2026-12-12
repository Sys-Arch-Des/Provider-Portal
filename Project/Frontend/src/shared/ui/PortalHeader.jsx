// Top navigation from the design. Skip it if your app shell already has one.

const DEFAULT_ITEMS = [
  { label: 'Bookings', href: '/bookings' },
  { label: 'Guest view', href: '/guest-view' },
  { label: 'Rooms', href: '/rooms' },
  { label: 'Reviews', href: '/reviews' },
  { label: 'Promotions', href: '/promotions' },
  { label: 'Events', href: '/events' },
  { label: 'Profile', href: '/profile' },
];

export function PortalHeader({ active, propertyName, items = DEFAULT_ITEMS }) {
  return (
    <header className="ui-header">
      <a className="ui-header__brand" href="/">
        RoomScanner <span>Partner</span>
      </a>
      <nav aria-label="Main">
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
