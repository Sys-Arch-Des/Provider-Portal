import { AllReviewsPage, ReviewsOverviewPage } from '../features/reviews';

export function ReviewsPage() {
  return <ReviewsOverviewPage />;
}

/** "All reviews" (M2-51c), opened from "See all … reviews" on the Reviews page. */
export function AllReviewsRoute() {
  return <AllReviewsPage />;
}
