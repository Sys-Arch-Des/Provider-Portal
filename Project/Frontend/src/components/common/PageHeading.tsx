// Page title block shared by every page: an <h1> plus an optional line under it.
import type { ReactNode } from 'react';

export interface PageHeadingProps {
  title: string;
  lede?: ReactNode;
}

export function PageHeading({ title, lede }: PageHeadingProps) {
  return (
    <div className="ui-page__heading">
      <h1 className="ui-page__title">{title}</h1>
      {lede && <p className="ui-page__lede">{lede}</p>}
    </div>
  );
}

export interface PagePlaceholderProps {
  title: string;
  /** Feature number and name from the SRS, for example "2.6 Booking". */
  feature: string;
}

/** Stand-in for a page whose feature is not built yet. Keeps the route and the layout in place. */
export function PagePlaceholder({ title, feature }: PagePlaceholderProps) {
  return (
    <section className="ui-page">
      <PageHeading title={title} lede={`${feature}: this page is not built yet.`} />
    </section>
  );
}
