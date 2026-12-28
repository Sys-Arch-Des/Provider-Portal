// Public surface of the reviews module (SRS 2.7 Ratings).
export { ReviewsOverviewPage } from './ui/ReviewsOverviewPage';
export { AllReviewsPage } from './ui/AllReviewsPage';
export { RatingServiceProvider } from './services/RatingServiceContext';
export { createHttpRatingService } from './services/ratingService';
export { createMockRatingService } from './services/ratingService.mock';
export type { RatingService } from './services/ratingService';
export { useReviewsOverview } from './hooks/useReviewsOverview';
export { useAllReviews, ALL_REVIEWS_PAGE_SIZE } from './hooks/useAllReviews';
export type { AllReviews, AllReviewsState, MoreReviews } from './hooks/useAllReviews';
export type { Failure, FailureReason, LatestReviews, ReviewsOverview, ReviewsOverviewState } from './hooks/useReviewsOverview';
export type * from './types';
