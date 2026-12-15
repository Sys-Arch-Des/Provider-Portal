// Phones: the pages that don't fit in the tab bar.
import { Link } from 'react-router';
import { PageHeading } from '../components/common/PageHeading';
import { MORE_ITEMS } from '../app/navigation';

export function MorePage() {
  return (
    <section className="ui-page">
      <PageHeading title="More" />
      <ul className="ui-link-list">
        {MORE_ITEMS.map((i) => (
          <li key={i.to}>
            <Link to={i.to}>{i.label}</Link>
          </li>
        ))}
      </ul>
    </section>
  );
}
