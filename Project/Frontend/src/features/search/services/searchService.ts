// Service layer (FE-L04): all backend communication for 2.5 Search. Hooks depend on the SearchService interface only, so
// the mock and the HTTP version are interchangeable.
import type { HttpClient } from '../../../services/http/httpClient';
import type { GuestRoom, ProviderPage, RoomListing, SearchCriteria, Stay } from '../types';

export interface SearchService {
  /** One page of the providers that match, best first (PP-01). Leave cursor out for the first page. */
  searchProviders(criteria: SearchCriteria, cursor?: string, signal?: AbortSignal): Promise<ProviderPage>;
  /** The rooms of one provider that match the same criteria (PP-02). */
  listRooms(providerId: string, criteria: SearchCriteria, signal?: AbortSignal): Promise<RoomListing[]>;
  /** One room with its free quantity for the dates (PP-03). 404 ROOM_NOT_FOUND when it is unknown or archived. */
  getRoom(roomId: string, dates: Pick<Stay, 'checkIn' | 'checkOut'>, signal?: AbortSignal): Promise<GuestRoom>;
}

// The client is accepted so the wiring stays the same when the endpoints exist; nothing uses it yet.
export function createHttpSearchService(http: HttpClient): SearchService {
  void http;
  // The Search Service has no endpoints yet (Sprint 3). Failing shows "Search isn't answering", never an empty result.
  const missing = () => Promise.reject(new Error('The search API does not exist yet'));
  return { searchProviders: missing, listRooms: missing, getRoom: missing };
}
