// Top navigation from the design. The current page comes from the route (NavLink sets aria-current="page").
import { useEffect, useId, useRef, useState } from 'react';
import { Link, NavLink, useLocation } from 'react-router';

export interface NavItem {
  label: string;
  /** Route path, for example "/bookings". */
  to: string;
}

export interface PortalHeaderProps {
  /** Null while it is not known. */
  accountName: string | null;
  items: NavItem[];
}

export function PortalHeader({ accountName, items }: PortalHeaderProps) {
  const { pathname } = useLocation();
  const headerRef = useRef<HTMLElement>(null);
  const navRef = useRef<HTMLElement>(null);
  const toggleRef = useRef<HTMLButtonElement>(null);
  const navId = useId();
  // Phones show the nav behind a burger button; wider screens ignore this state.
  const [menuOpen, setMenuOpen] = useState(false);

  // On tablets the nav scrolls sideways; keep the current page's link in view.
  useEffect(() => {
    const nav = navRef.current;
    const current = nav?.querySelector<HTMLElement>('[aria-current="page"]');
    if (!nav || !current) return;
    const overflowRight = current.offsetLeft + current.offsetWidth - (nav.scrollLeft + nav.clientWidth);
    if (overflowRight > 0) nav.scrollLeft += overflowRight;
  }, [pathname]);

  // Close the menu on Escape or on a click outside the header.
  useEffect(() => {
    if (!menuOpen) return;
    const onKey = (e: KeyboardEvent) => {
      if (e.key !== 'Escape') return;
      setMenuOpen(false);
      toggleRef.current?.focus();
    };
    const onPointer = (e: PointerEvent) => {
      if (!headerRef.current?.contains(e.target as Node)) setMenuOpen(false);
    };
    document.addEventListener('keydown', onKey);
    document.addEventListener('pointerdown', onPointer);
    return () => {
      document.removeEventListener('keydown', onKey);
      document.removeEventListener('pointerdown', onPointer);
    };
  }, [menuOpen]);

  return (
    <header className="ui-header" ref={headerRef} data-menu-open={menuOpen || undefined}>
      <Link className="ui-header__brand" to="/">
        RoomScanner <span>for providers</span>
      </Link>
      <nav aria-label="Main" id={navId} ref={navRef}>
        {items.map((i) => (
          <NavLink key={i.to} to={i.to} onClick={() => setMenuOpen(false)}>
            {i.label}
          </NavLink>
        ))}
      </nav>
      <span className="ui-header__property" title={accountName ?? undefined}>{accountName}</span>
      <button
        type="button"
        ref={toggleRef}
        className="ui-header__menu"
        aria-expanded={menuOpen}
        aria-controls={navId}
        aria-label={menuOpen ? 'Close menu' : 'Open menu'}
        onClick={() => setMenuOpen((o) => !o)}
      >
        <svg width="24" height="24" viewBox="0 0 24 24" aria-hidden="true">
          {menuOpen ? (
            <path d="M6 6l12 12M18 6L6 18" stroke="currentColor" strokeWidth="2" strokeLinecap="round" />
          ) : (
            <path d="M4 7h16M4 12h16M4 17h16" stroke="currentColor" strokeWidth="2" strokeLinecap="round" />
          )}
        </svg>
      </button>
    </header>
  );
}
