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

const SEARCH = '/api/v1/search';

/** The criteria as query parameters. A filter with several values is written `a,b`; an empty one is left out. */
function toQuery(c: SearchCriteria): URLSearchParams {
  const query = new URLSearchParams({
    country: c.country, city: c.city, checkIn: c.checkIn, checkOut: c.checkOut,
    adults: String(c.adults), children: String(c.children), rooms: String(c.rooms),
  });
  if (c.q) query.set('q', c.q);
  if (c.categories.length > 0) query.set('categories', c.categories.join(','));
  if (c.amenities.length > 0) query.set('amenities', c.amenities.join(','));
  return query;
}

export function createHttpSearchService(http: HttpClient): SearchService {
  return {
    searchProviders(criteria, cursor, signal) {
      const query = toQuery(criteria);
      if (cursor !== undefined) query.set('cursor', cursor);
      return http.get<ProviderPage>(`${SEARCH}/providers?${query}`, { signal });
    },
    async listRooms(providerId, criteria, signal) {
      const path = `${SEARCH}/providers/${encodeURIComponent(providerId)}/rooms?${toQuery(criteria)}`;
      return (await http.get<{ rooms: RoomListing[] }>(path, { signal })).rooms;
    },
    getRoom(roomId, { checkIn, checkOut }, signal) {
      const query = new URLSearchParams({ checkIn, checkOut });
      return http.get<GuestRoom>(`${SEARCH}/rooms/${encodeURIComponent(roomId)}?${query}`, { signal });
    },
  };
}
