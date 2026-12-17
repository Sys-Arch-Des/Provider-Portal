// Public surface of the rooms module.
export { RoomsOverviewPage } from './ui/RoomsOverviewPage';
export { RoomServiceProvider } from './services/RoomServiceContext';
export { createHttpRoomService } from './services/roomService';
export { createMockRoomService } from './services/roomService.mock';
export type { RoomService } from './services/roomService';
export type * from './types';
