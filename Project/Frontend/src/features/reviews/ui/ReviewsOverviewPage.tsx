// Page for SRS 2.7 "Ratings" (Figma "2.7 Reviews", "2.7 No reviews yet", "2.7 Couldn’t load reviews" and the
// "M · 2.7" phone frames): the provider's scores on the left, what guests ticked and the newest reviews on the right
// (one column on phones). Data comes from useReviewsOverview; every figure is CP's, shown as it came.
//
// Not shown, on purpose:
//  - the 5-to-1 star bars of the design: CP-02 sends no star distribution, and PP does not work it out;
//  - the number of guests in a whole star group ("194 guests who gave 4–5 stars"): CP sends each answer's own count
//    and share, which are shown on every row ("64% · 124 guests"), not a total per group.
// "See all 212 reviews" opens the full list (AllReviewsPage, M2-51c).
import { Link } from 'react-router';
import { Button } from '../../../components/common/Button';
import { EmptyState } from '../../../components/common/EmptyState';
import { PageHeading } from '../../../components/common/PageHeading';
import { useReviewsOverview, type FailureReason, type LatestReviews } from '../hooks/useReviewsOverview';
import { TOPICS, type RatingSummary } from '../types';
import { ReviewCard } from './ReviewCard';
import {
  TOPIC_LABELS,
  barShare,
  formatPercentage,
  formatScore,
  guestCountText,
  presetTopics,
  reviewCountText,
  starGroupHeading,
} from './reviewText';
import '../../../components/common/ui.css';
import './reviews.css';

/** What went wrong, by who failed: only a Customer Portal timeout or refusal is put on the Customer Portal. */
const FAILURE_TEXT: Record<FailureReason, string> = {
  unavailable: 'Your scores didn’t arrive in time: the Customer Portal or our ratings service isn’t answering right now. Try again in a minute; nothing is lost.',
  refused: 'The Customer Portal turned the request down. Try again; if it keeps happening, tell the RoomScanner team.',
  other: 'Something went wrong on our side. Try again.',
};

const LATEST_FAILURE_TEXT: Record<FailureReason, string> = {
  unavailable: 'They didn’t arrive in time.',
  refused: 'The Customer Portal turned the request down.',
  other: 'Something went wrong on our side.',
};

export function ReviewsOverviewPage() {
  const overview = useReviewsOverview();

  return (
    <section className="ui-page rv-page" aria-busy={overview.status === 'loading'}>
      {overview.status === 'ready' ? (
        <div className="rv-layout">
          <Scores summary={overview.summary} />
          <Feedback summary={overview.summary} latest={overview.latest} onRetryLatest={overview.retryLatest} />
        </div>
      ) : (
        <>
          <PageHeading title="Reviews" />
          {overview.status === 'loading' && (
            <p className="rv-loading" role="status">
              Loading your scores…
            </p>
          )}
          {overview.status === 'empty' && (
            <EmptyState
              title="No reviews yet"
              text="Guests can review you from the first day of a confirmed stay. Your scores and comments show here once guests have written some."
              action={
                <Link className="ui-btn ui-btn--secondary rv-action" to="/bookings">
                  See confirmed bookings
                </Link>
              }
            />
          )}
          {overview.status === 'error' && (
            <div role="alert">
              <EmptyState
                title="We couldn’t get your scores"
                text={FAILURE_TEXT[overview.reason]}
                action={
                  <Button className="rv-action" onClick={overview.retry}>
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

function Scores({ summary }: { summary: RatingSummary }) {
  return (
    <div className="rv-scores">
      <PageHeading title="Reviews" />
      <p className="rv-score">
        <span className="rv-score__value">{formatScore(summary.overall.average)}</span>{' '}
        <span className="rv-score__text">out of 5 · {reviewCountText(summary.overall.count)}</span>
      </p>
      <h2 className="rv-label">By topic</h2>
      <ul className="rv-bars" aria-label="Scores by topic">
        {TOPICS.map((topic) => {
          const score = summary.subcategories[topic];
          return (
            <li key={topic} className="rv-bar">
              <span className="rv-bar__label">{TOPIC_LABELS[topic]}</span>
              <span className="rv-bar__track" aria-hidden="true">
                <span className="rv-bar__fill" style={{ width: `${barShare(score.average)}%` }} />
              </span>
              <span className="rv-bar__value">
                {formatScore(score.average)}
                <span className="ui-visually-hidden"> out of 5</span>
              </span>
            </li>
          );
        })}
      </ul>
      <p className="rv-note">
        Scores come from guests’ reviews, worked out by the Customer Portal. Updated when you open this page.
      </p>
    </div>
  );
}

interface FeedbackProps {
  summary: RatingSummary;
  latest: LatestReviews;
  onRetryLatest: () => void;
}

function Feedback({ summary, latest, onRetryLatest }: FeedbackProps) {
  return (
    <div className="rv-feedback">
      {presetTopics(summary).map(({ topic, groups }) => {
        const title = `What guests ticked about ${TOPIC_LABELS[topic].toLowerCase()}`;
        return (
          <section key={topic} className="rv-ticks" aria-label={title}>
            <h2 className="rv-ticks__title">{title}</h2>
            {groups.map((group) => (
              <div key={group.starGroup} className="rv-ticks__group">
                <h3 className="rv-ticks__group-title">{starGroupHeading(group.starGroup)}</h3>
                {group.noneTicked ? (
                  <p className="rv-ticks__none">No guests ticked these answers yet.</p>
                ) : (
                  <ul className="rv-ticks__list">
                    {group.options.map((option) => (
                      <li key={option.optionId} className="rv-tick">
                        <span className="rv-tick__label">“{option.label}”</span>
                        <span className="rv-tick__sep" aria-hidden="true"> · </span>
                        <span className="rv-tick__share">
                          <strong>{formatPercentage(option.percentage)}</strong> · {guestCountText(option.count)}
                        </span>
                      </li>
                    ))}
                  </ul>
                )}
              </div>
            ))}
          </section>
        );
      })}
      <section className="rv-latest" aria-labelledby="rv-latest-title">
        <div className="rv-latest__head">
          <h2 id="rv-latest-title" className="rv-latest__title">
            Latest reviews
          </h2>
          <Link className="rv-latest__all" to="/reviews/all">
            See all {reviewCountText(summary.overall.count)}
          </Link>
        </div>
        {latest.status === 'loading' && (
          <p className="rv-latest__note" role="status">
            Loading the latest reviews…
          </p>
        )}
        {latest.status === 'error' && (
          <div className="rv-latest__note" role="alert">
            <p>
              We couldn’t load the latest reviews. {LATEST_FAILURE_TEXT[latest.reason]} Your scores are shown as usual.
            </p>
            <Button className="rv-action" onClick={onRetryLatest}>
              Try again
            </Button>
          </div>
        )}
        {latest.status === 'ready' &&
          (latest.items.length > 0 ? (
            latest.items.map((review) => <ReviewCard key={review.reviewId} review={review} />)
          ) : (
            <p className="rv-latest__note">No written reviews yet.</p>
          ))}
      </section>
    </div>
  );
}
