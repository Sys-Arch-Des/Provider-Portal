// Service layer (FE-L04): all backend communication for branches and rooms.
// Hooks depend on the RoomService interface only, so the mock and the HTTP version are interchangeable.
import type { HttpClient } from '../../../services/http/httpClient';
import type { ArchivedRoomView, BranchRequest, BranchView, CityView, Occupancy, RoomRequest, RoomView } from '../types';

export interface RoomService {
  /** The caller's branches, newest first. */
  listBranches(signal?: AbortSignal): Promise<BranchView[]>;
  /** Creates a property. POST /api/v1/branches */
  createBranch(request: BranchRequest, signal?: AbortSignal): Promise<BranchView>;
  /** The cities a property can be in. GET /api/v1/cities */
  listCities(signal?: AbortSignal): Promise<CityView[]>;
  /** The rooms of one branch, newest first. */
  listRooms(branchId: string, signal?: AbortSignal): Promise<RoomView[]>;
  /** Creates a room in one property. POST /api/v1/branches/{branchId}/rooms */
  createRoom(branchId: string, request: RoomRequest, signal?: AbortSignal): Promise<RoomView>;
  /** One room. GET /api/v1/rooms/{roomId} */
  getRoom(roomId: string, signal?: AbortSignal): Promise<RoomView>;
  /** Booked and requested nights per room; null while no backend provides them. */
  getOccupancy(branchId: string, signal?: AbortSignal): Promise<Occupancy | null>;
  /** The deleted rooms of one branch; null while no backend provides them. */
  listArchivedRooms(branchId: string, signal?: AbortSignal): Promise<ArchivedRoomView[] | null>;
}

export function createHttpRoomService(http: HttpClient): RoomService {
  return {
    listBranches: (signal) => http.get<BranchView[]>('/api/v1/branches', { signal }),
    createBranch: (request, signal) => http.post<BranchView>('/api/v1/branches', { body: request, signal }),
    listCities: (signal) => http.get<CityView[]>('/api/v1/cities', { signal }),
    listRooms: (branchId, signal) =>
      http.get<RoomView[]>(`/api/v1/branches/${encodeURIComponent(branchId)}/rooms`, { signal }),
    createRoom: (branchId, request, signal) =>
      http.post<RoomView>(`/api/v1/branches/${encodeURIComponent(branchId)}/rooms`, { body: request, signal }),
    getRoom: (roomId, signal) => http.get<RoomView>(`/api/v1/rooms/${encodeURIComponent(roomId)}`, { signal }),
    // Nights belong to Booking Service (2.6), which has no endpoint for them yet.
    getOccupancy: async () => null,
    // room-service has the room_archive table but no endpoint to read it yet (Sprint 2).
    listArchivedRooms: async () => null,
  };
}
