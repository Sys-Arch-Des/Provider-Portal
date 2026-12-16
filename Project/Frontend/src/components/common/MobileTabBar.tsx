// Bottom tab bar for phones (Figma 63:149). Hidden from 768px up, where the header nav is enough.
import { Link, useLocation } from 'react-router';

export interface TabItem {
  label: string;
  to: string;
  /** Other paths that count as this tab, for example the pages listed under "More". */
  alsoActiveFor?: string[];
}

export interface MobileTabBarProps {
  items: TabItem[];
}

/** True when `pathname` is `path` or a page below it ("/bookings/42" is under "/bookings"). */
function isUnder(pathname: string, path: string): boolean {
  return pathname === path || pathname.startsWith(`${path}/`);
}

export function MobileTabBar({ items }: MobileTabBarProps) {
  const { pathname } = useLocation();

  return (
    <nav className="ui-tabbar" aria-label="Sections">
      {items.map((item) => {
        const active = [item.to, ...(item.alsoActiveFor ?? [])].some((p) => isUnder(pathname, p));
        return (
          <Link
            key={item.to}
            to={item.to}
            className="ui-tabbar__item"
            aria-current={active ? 'page' : undefined}
          >
            {item.label}
          </Link>
        );
      })}
    </nav>
  );
}
