// Public surface of the search module (SRS 2.5 Search).
export { GuestRoomPage } from './ui/GuestRoomPage';
export { GuestViewSearchPage } from './ui/GuestViewSearchPage';
export { SearchServiceProvider } from './services/SearchServiceContext';
export { createHttpSearchService } from './services/searchService';
export { createMockSearchService } from './services/searchService.mock';
export type { SearchService } from './services/searchService';
export type * from './types';
