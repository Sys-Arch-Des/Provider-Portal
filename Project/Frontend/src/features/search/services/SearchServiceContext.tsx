// Dependency injection for the service layer: decides which SearchService (mock or HTTP) the hooks use.
import { createContext, useContext, type ReactNode } from 'react';
import type { SearchService } from './searchService';

const SearchServiceContext = createContext<SearchService | null>(null);

export function SearchServiceProvider({ service, children }: { service: SearchService; children?: ReactNode }) {
  return <SearchServiceContext.Provider value={service}>{children}</SearchServiceContext.Provider>;
}

// eslint-disable-next-line react-refresh/only-export-components -- hook belongs with its provider
export function useSearchService(): SearchService {
  const service = useContext(SearchServiceContext);
  if (!service) throw new Error('useSearchService must be used inside <SearchServiceProvider>');
  return service;
}
