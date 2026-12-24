// Side navigation between the profile pages (Figma "2.3 Password and sign-in", desktop only).
// Phones and tablets use the page's back link instead; see signin.css.
import { NavLink } from 'react-router';

export interface ProfileSideNavProps {
  profileHref?: string;
  passwordHref?: string;
}

export function ProfileSideNav({ profileHref = '/profile', passwordHref = '/profile/password' }: ProfileSideNavProps) {
  return (
    <nav className="pp-subnav" aria-label="Profile">
      <NavLink className="pp-subnav__link" to={profileHref} end>
        Property profile
      </NavLink>
      <NavLink className="pp-subnav__link" to={passwordHref} end>
        Password and sign-in
      </NavLink>
    </nav>
  );
}
