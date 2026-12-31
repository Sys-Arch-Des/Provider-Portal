// Saves a new room (POST /api/v1/branches/{branchId}/rooms) and turns a failure into a sentence for the form.
import { useCallback, useState } from 'react';
import { HttpError } from '../../../services/http/httpClient';
import { useRoomService } from '../services/RoomServiceContext';
import type { RoomRequest, RoomView } from '../types';

export type CreateRoomState = { status: 'idle' } | { status: 'saving' } | { status: 'error'; message: string };

export function useCreateRoom(): CreateRoomState & {
  save: (branchId: string, request: RoomRequest) => Promise<RoomView | null>;
} {
  const service = useRoomService();
  const [state, setState] = useState<CreateRoomState>({ status: 'idle' });

  const save = useCallback(
    async (branchId: string, request: RoomRequest) => {
      setState({ status: 'saving' });
      try {
        const created = await service.createRoom(branchId, request);
        setState({ status: 'idle' });
        return created;
      } catch (e) {
        setState({ status: 'error', message: messageFor(e) });
        return null;
      }
    },
    [service],
  );

  return { ...state, save };
}

function messageFor(error: unknown): string {
  if (error instanceof HttpError) {
    if (error.status === 404 || error.status === 403) return 'This property is no longer yours or no longer exists.';
    if (error.status === 400) return 'Some details are not valid. Check the fields and try again.';
    // No answer in time: the room may still have been saved, and saving again would add it twice.
    if (error.status === 503 || error.status === 504) {
      return 'The room may have been saved. Check the rooms of this property before you try again.';
    }
  }
  return 'The room could not be saved. Try again.';
}
