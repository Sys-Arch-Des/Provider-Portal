// Dependency injection for the service layer: decides which RatingService (mock or HTTP) the hooks use.
import { createContext, useContext, type ReactNode } from 'react';
import type { RatingService } from './ratingService';

const RatingServiceContext = createContext<RatingService | null>(null);

export function RatingServiceProvider({ service, children }: { service: RatingService; children?: ReactNode }) {
  return <RatingServiceContext.Provider value={service}>{children}</RatingServiceContext.Provider>;
}

// eslint-disable-next-line react-refresh/only-export-components -- hook belongs with its provider
export function useRatingService(): RatingService {
  const service = useContext(RatingServiceContext);
  if (!service) throw new Error('useRatingService must be used inside <RatingServiceProvider>');
  return service;
}
