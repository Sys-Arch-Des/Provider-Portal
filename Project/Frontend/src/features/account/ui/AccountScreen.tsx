import { useEffect, useId, useRef, type ReactNode } from 'react';

export interface AccountScreenProps {
  title: string;
  description: ReactNode;
  /** Wider column, for the two-column form. */
  wide?: boolean;
  /** Set when this screen replaces another one without a page load: focus moves to its title, so it is read out. */
  focusTitle?: boolean;
  children?: ReactNode;
}

export function AccountScreen({ title, description, wide, focusTitle, children }: AccountScreenProps) {
  const titleId = useId();
  const titleRef = useRef<HTMLHeadingElement>(null);

  useEffect(() => {
    if (focusTitle) titleRef.current?.focus();
  }, [focusTitle, title]);

  return (
    <section className={wide ? 'account-screen account-screen--wide' : 'account-screen'} aria-labelledby={titleId}>
      <div className="account-intro">
        <h1 id={titleId} ref={titleRef} tabIndex={-1} className="ui-page__title">{title}</h1>
        <p>{description}</p>
      </div>
      {children}
    </section>
  );
}
