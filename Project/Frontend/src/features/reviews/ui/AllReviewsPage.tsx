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
          <ReviewList items={reviews.items} added={reviews.added} />
          <Pager
            shown={reviews.items.length}
            total={reviews.total}
            hasMore={reviews.hasMore}
            more={reviews.more}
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

function ReviewList({ items, added }: { items: ReviewItem[]; added: number }) {
  const firstNew = useRef<HTMLElement>(null);
  const firstNewIndex = items.length - added;

  // After "Next page", move focus to the first review it added, so keyboard and screen-reader users carry on there.
  useEffect(() => {
    if (added > 0) firstNew.current?.focus();
  }, [items.length, added]);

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

/** One review (Figma row "Review · …"): who and when, the comment, the stars. Stacked as a review card on phones. */
function ReviewRow({ review, rowRef }: { review: ReviewItem; rowRef?: Ref<HTMLElement> }) {
  return (
    <article className="rv-row" aria-label={`Review by ${review.customerName}`} ref={rowRef} tabIndex={rowRef ? -1 : undefined}>
      <div className="rv-row__who">
        <h2 className="rv-row__name">{review.customerName}</h2>
        <p className="rv-row__meta">{reviewedOn(review.createdAt)}</p>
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
  onMore: () => void;
}

function Pager({ shown, total, hasMore, more, onMore }: PagerProps) {
  const count = total === null ? `Showing 1–${shown}` : `Showing 1–${shown} of ${total.toLocaleString('en-GB')}`;
  return (
    <div className="rv-pager">
      <p className="rv-pager__count">{hasMore ? count : `${count} · that’s every review`}</p>
      {more.status === 'loading' && (
        <p className="rv-pager__note" role="status">
          Loading more reviews…
        </p>
      )}
      {more.status === 'error' && (
        <div className="rv-pager__note" role="alert">
          <p>We couldn’t load more reviews. {MORE_FAILURE_TEXT[more.reason]}</p>
          <Button className="rv-action" onClick={onMore}>
            Try again
          </Button>
        </div>
      )}
      {more.status === 'idle' && hasMore && (
        <button type="button" className="rv-pager__next" onClick={onMore}>
          Next page
        </button>
      )}
    </div>
  );
}
