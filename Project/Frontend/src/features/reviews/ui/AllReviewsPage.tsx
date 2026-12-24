// Page for SRS 2.7 "All reviews" (M2-51c; Figma "2.7 All reviews" 11:1093, phones "M · 2.7 All reviews" 68:1912):
// every active review, newest first, a page at a time with CP's cursor. Data comes from useAllReviews.
//
// Differences from the design, on purpose:
//  - the filter chips ("5 stars", "3 stars or less", "Mentions the room") are shown but disabled: CP-03 has no filter,
//    and filtering only the rows already loaded would hide reviews on pages not loaded yet;
//  - each row shows the guest's name, stars, comment and when the review was written: CP-03 sends no city, stay
//    dates, room or ticked answers, so those parts of the design's rows are left out.
import { useEffect, useRef, type Ref } from 'react';
import { Link } from 'react-router';
import { Button } from '../../../components/common/Button';
import { Chip } from '../../../components/common/Chip';
import { EmptyState } from '../../../components/common/EmptyState';
import { PageHeading } from '../../../components/common/PageHeading';
import { useAllReviews, type MoreReviews } from '../hooks/useAllReviews';
import type { FailureReason } from '../hooks/useReviewsOverview';
import type { ReviewItem } from '../types';
import { reviewCountText, reviewedOn } from './reviewText';
import '../../../components/common/ui.css';
import './reviews.css';

const FAILURE_TEXT: Record<FailureReason, string> = {
  unavailable: 'The reviews didn’t arrive in time: the Customer Portal or our ratings service isn’t answering right now. Try again in a minute; nothing is lost.',
  refused: 'The Customer Portal turned the request down. Try again; if it keeps happening, tell the RoomScanner team.',
  other: 'Something went wrong on our side. Try again.',
};

const MORE_FAILURE_TEXT: Record<FailureReason, string> = {
  unavailable: 'They didn’t arrive in time.',
  refused: 'The Customer Portal turned the request down.',
  other: 'Something went wrong on our side.',
};

/** The design's filters. CP-03 cannot filter yet, so only "All" is on and the others are disabled. */
const FILTERS = ['5 stars', '3 stars or less', 'Mentions the room'];

const noop = () => undefined;

export function AllReviewsPage() {
  const reviews = useAllReviews();

  return (
    <section className="ui-page rv-page rv-all" aria-busy={reviews.status === 'loading'}>
      <Link className="rv-back" to="/reviews">
        ‹ Reviews
      </Link>
      {reviews.status === 'ready' ? (
        <>
          <div className="rv-all__head">
            <PageHeading
              title="All reviews"
              lede={reviews.total === null ? 'Newest first' : `${reviewCountText(reviews.total)} · newest first`}
            />
            <div className="rv-filters" role="group" aria-label="Filter reviews" aria-describedby="rv-filters-note">
              <Chip selected>All</Chip>
              {FILTERS.map((label) => (
                <Chip key={label} onToggle={noop} disabled>
                  {label}
                </Chip>
              ))}
              <p id="rv-filters-note" className="ui-visually-hidden">
                Filters are not available yet: the Customer Portal sends every review, newest first.
              </p>
            </div>
          </div>
          <ReviewList items={reviews.items} added={reviews.added} loads={reviews.loads} />
          <Pager
            shown={reviews.items.length}
            total={reviews.total}
            hasMore={reviews.hasMore}
            more={reviews.more}
            added={reviews.added}
            loads={reviews.loads}
            onMore={reviews.loadMore}
          />
        </>
      ) : (
        <>
          <PageHeading title="All reviews" />
          {reviews.status === 'loading' && (
            <p className="rv-loading" role="status">
              Loading your reviews…
            </p>
          )}
          {reviews.status === 'empty' && (
            <EmptyState
              title="No reviews yet"
              text="Guests can review you from the first day of a confirmed stay. Their reviews show here, newest first."
              action={
                <Link className="ui-btn ui-btn--secondary rv-action" to="/reviews">
                  Back to Reviews
                </Link>
              }
            />
          )}
          {reviews.status === 'error' && (
            <div role="alert">
              <EmptyState
                title="We couldn’t get your reviews"
                text={FAILURE_TEXT[reviews.reason]}
                action={
                  <Button className="rv-action" onClick={reviews.retry}>
                    Try again
                  </Button>
                }
              />
            </div>
          )}
        </>
      )}
    </section>
  );
}

function ReviewList({ items, added, loads }: { items: ReviewItem[]; added: number; loads: number }) {
  const firstNew = useRef<HTMLElement>(null);
  const firstNewIndex = items.length - added;

  // After "Next page", move focus to the first review it added, so keyboard and screen-reader users carry on there.
  useEffect(() => {
    if (loads > 0 && added > 0) firstNew.current?.focus();
  }, [loads, added]);

  return (
    <ol className="rv-rows" aria-label="Reviews, newest first">
      {items.map((review, index) => (
        <li key={review.reviewId}>
          <ReviewRow review={review} rowRef={added > 0 && index === firstNewIndex ? firstNew : undefined} />
        </li>
      ))}
    </ol>
  );
}

/**
 * One review (Figma row "Review · …"): who and when, the comment, the stars. Stacked as a review card on phones.
 * The label carries the stars and date too: CP may send the same name ("Guest") for many reviews.
 */
function ReviewRow({ review, rowRef }: { review: ReviewItem; rowRef?: Ref<HTMLElement> }) {
  const reviewed = reviewedOn(review.createdAt);
  const label = `Review by ${review.customerName}, ${review.overall} out of 5, ${reviewed.charAt(0).toLowerCase()}${reviewed.slice(1)}`;
  return (
    <article className="rv-row" aria-label={label} ref={rowRef} tabIndex={rowRef ? -1 : undefined}>
      <div className="rv-row__who">
        <h2 className="rv-row__name">{review.customerName}</h2>
        <p className="rv-row__meta">{reviewed}</p>
      </div>
      {review.comment && <p className="rv-row__text">{review.comment}</p>}
      <p className="rv-row__score">{review.overall} / 5</p>
    </article>
  );
}

interface PagerProps {
  shown: number;
  total: number | null;
  hasMore: boolean;
  more: MoreReviews;
  added: number;
  loads: number;
  onMore: () => void;
}

/** The count, and before CP's last page a "Next page" button that stays in place while it loads or after it fails. */
function Pager({ shown, total, hasMore, more, added, loads, onMore }: PagerProps) {
  const countRef = useRef<HTMLParagraphElement>(null);
  const atEnd = !hasMore && more.status === 'idle';

  // A last page that added nothing removes the button: keep focus near it instead of losing it to the page body.
  useEffect(() => {
    if (loads > 0 && added === 0 && atEnd) countRef.current?.focus();
  }, [loads, added, atEnd]);

  return (
    <div className="rv-pager">
      <p className="rv-pager__count" ref={countRef} tabIndex={-1}>
        {countText(shown, total, atEnd)}
      </p>
      <p className="ui-visually-hidden" role="status">
        {more.status === 'loading' ? 'Loading more reviews…' : more.status === 'idle' && loads > 0 ? loadedText(added) : ''}
      </p>
      {more.status === 'error' && (
        <p className="rv-pager__note" role="alert">
          We couldn’t load more reviews. {MORE_FAILURE_TEXT[more.reason]}
        </p>
      )}
      {!atEnd && (
        <button
          type="button"
          className="rv-pager__next"
          aria-disabled={more.status === 'loading' || undefined}
          onClick={more.status === 'loading' ? undefined : onMore}
        >
          {more.status === 'loading' ? 'Loading…' : more.status === 'error' ? 'Try again' : 'Next page'}
        </button>
      )}
    </div>
  );
}

/**
 * "Showing 1–10 of 212" until CP's last page, then "Showing all 23 reviews". The total comes from CP-02, which
 * rating-service may cache while the list is fresh, so it is left out once it no longer covers the rows shown.
 */
function countText(shown: number, total: number | null, atEnd: boolean): string {
  if (atEnd) return shown === 1 ? 'Showing the only review' : `Showing all ${shown.toLocaleString('en-GB')} reviews`;
  if (total === null || shown > total) return `Showing 1–${shown}`;
  return `Showing 1–${shown} of ${total.toLocaleString('en-GB')}`;
}

function loadedText(added: number): string {
  if (added === 0) return 'That page had no new reviews.';
  return added === 1 ? '1 more review loaded.' : `${added} more reviews loaded.`;
}
