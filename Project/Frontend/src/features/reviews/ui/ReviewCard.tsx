// One guest review (Figma "Style E/Review card" 4:97, CP-03). CP sends the name, stars, comment and date; the stay
// dates and room in the Figma example are not in CP-03, so the line under the name shows when the review was written.
import type { ReviewItem } from '../types';
import { reviewedOn } from './reviewText';

export function ReviewCard({ review }: { review: ReviewItem }) {
  return (
    <article className="rv-review" aria-label={`Review by ${review.customerName}`}>
      <div className="rv-review__head">
        <h3 className="rv-review__name">{review.customerName}</h3>
        <p className="rv-review__score">{review.overall} / 5</p>
      </div>
      <p className="rv-review__meta">{reviewedOn(review.createdAt)}</p>
      {review.comment && <p className="rv-review__text">{review.comment}</p>}
    </article>
  );
}
