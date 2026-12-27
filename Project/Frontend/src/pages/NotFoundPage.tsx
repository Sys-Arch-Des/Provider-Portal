import { Link } from 'react-router';
import { PageHeading } from '../components/common/PageHeading';

export function NotFoundPage() {
  return (
    <section className="ui-page">
      <PageHeading title="Page not found" lede={<>This address doesn't match any page. <Link to="/bookings">Go to Bookings</Link></>} />
    </section>
  );
}
