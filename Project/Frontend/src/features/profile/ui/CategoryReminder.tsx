// Shown on the Rooms page until the provider has chosen a type of property (#290).
import { Link } from 'react-router';
import { useNeedsCategory } from '../hooks/useNeedsCategory';
import './profile.css';

export function CategoryReminder() {
  if (!useNeedsCategory()) return null;
  return (
    <p className="pp-notice pp-notice--reminder">
      <span>
        <Link to="/profile">Choose your type of property</Link> on the profile, so that guests can find you.
      </span>
    </p>
  );
}
