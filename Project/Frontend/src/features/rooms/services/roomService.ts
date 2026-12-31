// Service layer (FE-L04): all backend communication for branches and rooms.
// Hooks depend on the RoomService interface only, so the mock and the HTTP version are interchangeable.
import type { HttpClient } from '../../../services/http/httpClient';
import type { ArchivedRoomDetail, ArchivedRoomView, BranchNights, BranchRequest, BranchView, CityView, NightStatus, Occupancy, RoomRequest, RoomUpdateRequest, RoomView, TakenUnits } from '../types';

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
  /**
   * Replaces the room's details. PUT /api/v1/rooms/{roomId}, with `version` (the one that was edited) as If-Match.
   * Rejects with 409 VERSION_CONFLICT when the room has a newer version.
   */
  updateRoom(roomId: string, version: number, request: RoomUpdateRequest, signal?: AbortSignal): Promise<RoomView>;
  /** Adds a photo after the room's other photos. POST /api/v1/rooms/{roomId}/images (multipart, field "file") */
  uploadRoomImage(roomId: string, file: File, signal?: AbortSignal): Promise<RoomView>;
  /** Removes a photo; the next one moves up. DELETE /api/v1/rooms/{roomId}/images/{imageId} */
  removeRoomImage(roomId: string, imageId: string, signal?: AbortSignal): Promise<RoomView>;
  /**
   * Moves the room to the archive. POST /api/v1/rooms/{roomId}/archive. Can take 8 seconds: Room Service first asks
   * Booking Service. Rejects with 409 ROOM_HAS_BOOKINGS or ROOM_BEING_BOOKED while the room is in use.
   */
  archiveRoom(roomId: string, signal?: AbortSignal): Promise<ArchivedRoomDetail>;
  /** Booked and requested nights per room; null when Booking Service has no rooms of this branch. */
  getOccupancy(branchId: string, signal?: AbortSignal): Promise<Occupancy | null>;
  /** The archived rooms of one branch, most recently archived first; null while no backend provides them. */
  listArchivedRooms(branchId: string, signal?: AbortSignal): Promise<ArchivedRoomView[] | null>;
  /** One archived room as it was when archived. GET /api/v1/rooms/archived/{roomId} */
  getArchivedRoom(roomId: string, signal?: AbortSignal): Promise<ArchivedRoomDetail>;
}

const statusOf = ({ booked, newRequests }: TakenUnits): NightStatus =>
  booked > 0 ? 'BOOKED' : newRequests > 0 ? 'NEW_REQUEST' : 'FREE';

function toOccupancy({ from, rooms }: BranchNights): Occupancy | null {
  if (from === null) return null;
  return {
    from,
    nightsByRoom: Object.fromEntries(rooms.map((r) => [r.roomId, r.nights.map(statusOf)])),
    tonightByRoom: Object.fromEntries(rooms.map((r) => [r.roomId, r.nights[0]])),
  };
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
    updateRoom: (roomId, version, request, signal) =>
      http.put<RoomView>(`/api/v1/rooms/${encodeURIComponent(roomId)}`, {
        headers: { 'If-Match': String(version) }, body: request, signal,
      }),
    uploadRoomImage: (roomId, file, signal) => {
      const body = new FormData();
      body.append('file', file);
      return http.post<RoomView>(`/api/v1/rooms/${encodeURIComponent(roomId)}/images`, { body, signal });
    },
    removeRoomImage: (roomId, imageId, signal) =>
      http.delete<RoomView>(
        `/api/v1/rooms/${encodeURIComponent(roomId)}/images/${encodeURIComponent(imageId)}`, { signal }),
    archiveRoom: (roomId, signal) =>
      http.post<ArchivedRoomDetail>(`/api/v1/rooms/${encodeURIComponent(roomId)}/archive`, { signal }),
    getOccupancy: async (branchId, signal) =>
      toOccupancy(await http.get<BranchNights>(`/api/v1/bookings/nights?branchId=${encodeURIComponent(branchId)}`, { signal })),
    listArchivedRooms: (branchId, signal) =>
      http.get<ArchivedRoomView[]>(`/api/v1/branches/${encodeURIComponent(branchId)}/rooms/archived`, { signal }),
    getArchivedRoom: (roomId, signal) =>
      http.get<ArchivedRoomDetail>(`/api/v1/rooms/archived/${encodeURIComponent(roomId)}`, { signal }),
  };
}
