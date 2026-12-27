// Dependency injection for the service layer: decides which DiscountService (mock or HTTP) the hooks use.
import { createContext, useContext, type ReactNode } from 'react';
import type { DiscountService } from './discountService';

const DiscountServiceContext = createContext<DiscountService | null>(null);

export function DiscountServiceProvider({ service, children }: { service: DiscountService; children?: ReactNode }) {
  return <DiscountServiceContext.Provider value={service}>{children}</DiscountServiceContext.Provider>;
}

// eslint-disable-next-line react-refresh/only-export-components -- hook belongs with its provider
export function useDiscountService(): DiscountService {
  const service = useContext(DiscountServiceContext);
  if (!service) throw new Error('useDiscountService must be used inside <DiscountServiceProvider>');
  return service;
}
