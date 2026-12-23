// Page for SRS 2.7 "Ratings" (Figma "2.7 Reviews", "2.7 No reviews yet", "2.7 Couldn’t load reviews" and the
// "M · 2.7" phone frames): the provider's scores on the left, what guests ticked and the newest reviews on the right
// (one column on phones). Data comes from useReviewsOverview; every figure is CP's, shown as it came.
//
// Not shown, on purpose:
//  - the 5-to-1 star bars of the design: CP-02 sends no star distribution, and PP does not work it out;
//  - the number of guests in a star group ("194 guests who gave 4–5 stars"): CP sends only each answer's share;
//  - "See all reviews": the full list is M2-51c, which adds the link with its page.
import { Link } from 'react-router';
import { Button } from '../../../components/common/Button';
import { EmptyState } from '../../../components/common/EmptyState';
import { PageHeading } from '../../../components/common/PageHeading';
import { useReviewsOverview } from '../hooks/useReviewsOverview';
import { TOPICS, type RatingSummary, type ReviewItem } from '../types';
import { ReviewCard } from './ReviewCard';
import {
  TOPIC_LABELS,
  barShare,
  formatPercentage,
  formatScore,
  presetGroups,
  reviewCountText,
  starGroupText,
} from './reviewText';
import '../../../components/common/ui.css';
import './reviews.css';

const ERROR_TEXT = {
  retryable: 'The Customer Portal didn’t answer in time. We asked again automatically 3 times. Try again in a minute; nothing is lost.',
  refused: 'The Customer Portal turned the request down. Try again; if it keeps happening, tell the RoomScanner team.',
};

export function ReviewsOverviewPage() {
  const overview = useReviewsOverview();

  return (
    <section className="ui-page rv-page" aria-busy={overview.status === 'loading'}>
      {overview.status === 'ready' ? (
        <div className="rv-layout">
          <Scores summary={overview.summary} />
          <Feedback summary={overview.summary} latest={overview.latest} />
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
                text={overview.retryable ? ERROR_TEXT.retryable : ERROR_TEXT.refused}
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

function Feedback({ summary, latest }: { summary: RatingSummary; latest: ReviewItem[] }) {
  return (
    <div className="rv-feedback">
      {presetGroups(summary).map((group) => (
        <section key={`${group.topic}:${group.starGroup}`} className="rv-ticks" aria-label={`What guests ticked about ${TOPIC_LABELS[group.topic].toLowerCase()}`}>
          <div className="rv-ticks__head">
            <h2 className="rv-ticks__title">What guests ticked about {TOPIC_LABELS[group.topic].toLowerCase()}</h2>
            <p className="rv-ticks__group">Guests who gave {starGroupText(group.starGroup)}</p>
          </div>
          <ul className="rv-ticks__list">
            {group.options.map((option) => (
              <li key={option.optionId} className="rv-tick">
                <span className="rv-tick__label">“{option.label}”</span>
                <span className="rv-tick__sep" aria-hidden="true"> · </span>
                <span className="rv-tick__share">{formatPercentage(option.percentage)}</span>
              </li>
            ))}
          </ul>
        </section>
      ))}
      <section className="rv-latest" aria-labelledby="rv-latest-title">
        <h2 id="rv-latest-title" className="rv-latest__title">
          Latest reviews
        </h2>
        {latest.length > 0 ? (
          latest.map((review) => <ReviewCard key={review.reviewId} review={review} />)
        ) : (
          <p className="rv-latest__none">No written reviews yet.</p>
        )}
      </section>
    </div>
  );
}
