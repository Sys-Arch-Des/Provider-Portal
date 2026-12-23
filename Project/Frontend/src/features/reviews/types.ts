// Shapes for the provider's ratings and reviews (SRS 2.7). They mirror rating-service's replies, which pass CP's
// figures through unchanged; see Project/Backend/services/rating-service/README.md (M2-51a, M2-51b).

/** The three topics guests score, in the order of the screen. */
export const TOPICS = ['SERVICE', 'FRIENDLINESS', 'ROOM'] as const;
export type Topic = (typeof TOPICS)[number];

/** An average with the number of ratings behind it. No ratings yet: count 0 and average null (never 0). */
export interface Score {
  average: number | null;
  count: number;
}

/** One preset answer guests can tick, with CP's own count and percentage for its star group. */
export interface PresetOption {
  optionId: string;
  label: string;
  /** Which guests were offered this answer, for example "4-5" or "1-2" stars. */
  starGroup: string;
  count: number;
  /** As CP sent it, for example 33.3. PP never works it out again. */
  percentage: number;
}

export interface TopicScore extends Score {
  presetOptions: PresetOption[];
}

/** GET /api/v1/ratings/summary (CP-02 through rating-service). */
export interface RatingSummary {
  providerId: string;
  overall: Score;
  subcategories: Record<Topic, TopicScore>;
}

/** One active review (CP-03). */
export interface ReviewItem {
  reviewId: string;
  customerName: string;
  /** Overall stars, 1 to 5. */
  overall: number;
  comment: string | null;
  createdAt: string;
}

/** GET /api/v1/ratings/reviews: one page as CP sent it. nextCursor null means the last page. */
export interface ReviewPage {
  items: ReviewItem[];
  nextCursor: string | null;
}
