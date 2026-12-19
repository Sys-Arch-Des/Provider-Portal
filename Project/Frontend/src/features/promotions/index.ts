// Public surface of the promotions module (SRS 2.8 Discounts).
export { PromotionsOverviewPage } from './ui/PromotionsOverviewPage';
export { DiscountServiceProvider } from './services/DiscountServiceContext';
export { createHttpDiscountService } from './services/discountService';
export { createMockDiscountService } from './services/discountService.mock';
export type { DiscountService } from './services/discountService';
export type * from './types';
