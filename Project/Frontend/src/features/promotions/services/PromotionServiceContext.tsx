// Dependency injection for the service layer: decides which PromotionService (mock or HTTP) the hooks use.
import { createContext, useContext, type ReactNode } from 'react';
import type { PromotionService } from './promotionService';

const PromotionServiceContext = createContext<PromotionService | null>(null);

export function PromotionServiceProvider({ service, children }: { service: PromotionService; children?: ReactNode }) {
  return <PromotionServiceContext.Provider value={service}>{children}</PromotionServiceContext.Provider>;
}

// eslint-disable-next-line react-refresh/only-export-components -- hook belongs with its provider
export function usePromotionService(): PromotionService {
  const service = useContext(PromotionServiceContext);
  if (!service) throw new Error('usePromotionService must be used inside <PromotionServiceProvider>');
  return service;
}
