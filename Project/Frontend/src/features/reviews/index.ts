// Public surface of the reviews module (SRS 2.7 Ratings).
export { ReviewsOverviewPage } from './ui/ReviewsOverviewPage';
export { RatingServiceProvider } from './services/RatingServiceContext';
export { createHttpRatingService } from './services/ratingService';
export { createMockRatingService } from './services/ratingService.mock';
export type { RatingService } from './services/ratingService';
export { useReviewsOverview } from './hooks/useReviewsOverview';
export type { Failure, FailureReason, LatestReviews, ReviewsOverview, ReviewsOverviewState } from './hooks/useReviewsOverview';
export type * from './types';
