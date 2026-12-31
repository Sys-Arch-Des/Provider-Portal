// Archives a room (POST /api/v1/rooms/{roomId}/archive) and turns a refusal into a sentence for the page.
import { useCallback, useState } from 'react';
import { HttpError } from '../../../services/http/httpClient';
import { useRoomService } from '../services/RoomServiceContext';

export type ArchiveRoomState = { status: 'idle' } | { status: 'archiving' } | { status: 'error'; message: string };

export function useArchiveRoom(roomId: string): ArchiveRoomState & {
  /** True when the room is archived. */
  archive: () => Promise<boolean>;
} {
  const service = useRoomService();
  const [state, setState] = useState<ArchiveRoomState>({ status: 'idle' });

  const archive = useCallback(async () => {
    setState({ status: 'archiving' });
    try {
      await service.archiveRoom(roomId);
      setState({ status: 'idle' });
      return true;
    } catch (e) {
      setState({ status: 'error', message: messageFor(e) });
      return false;
    }
  }, [service, roomId]);

  return { ...state, archive };
}

function messageFor(error: unknown): string {
  if (error instanceof HttpError) {
    switch (error.code) {
      case 'ROOM_HAS_BOOKINGS':
        return 'This room was not archived: it has bookings that have not ended. Archive it after the stay, or cancel '
          + 'those bookings first.';
      case 'ROOM_BEING_BOOKED':
        return 'This room was not archived: a guest is booking it right now. Try again in about ten minutes.';
      case 'ARCHIVE_IN_PROGRESS':
        return 'This room is already being archived. Check your room list in a minute.';
      case 'SESSION_NOT_RENEWED':
        return 'This room was not archived: your session could not be renewed. Try again in a moment.';
      case 'VERSION_CONFLICT':
        return 'This room was not archived: someone changed it at the same moment. Try again.';
    }
    if (error.status === 404 || error.status === 403) return 'This room is no longer yours or no longer exists.';
    if (error.status === 503) {
      return 'This room was not archived: its bookings can’t be checked right now. Try again in a moment.';
    }
  }
  // The answer can be lost after the room was archived. Archiving it again is safe.
  return 'We don’t know if the room was archived. Check your room list, or try again.';
}
