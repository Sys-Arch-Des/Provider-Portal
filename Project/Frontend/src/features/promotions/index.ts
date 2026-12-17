// Public surface of the promotions module (SRS 2.8 Discounts).
export { PromotionsOverviewPage } from './ui/PromotionsOverviewPage';
export { PromotionServiceProvider } from './services/PromotionServiceContext';
export { createHttpPromotionService } from './services/promotionService';
export { createMockPromotionService } from './services/promotionService.mock';
export type { PromotionService } from './services/promotionService';
export type * from './types';
