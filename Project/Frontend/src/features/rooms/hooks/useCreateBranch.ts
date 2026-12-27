// Saves a new property (POST /api/v1/branches) and turns a failure into a sentence for the form.
import { useCallback, useState } from 'react';
import { HttpError } from '../../../services/http/httpClient';
import { useRoomService } from '../services/RoomServiceContext';
import type { BranchRequest, BranchView } from '../types';

export type CreateBranchState = { status: 'idle' } | { status: 'saving' } | { status: 'error'; message: string };

export function useCreateBranch(): CreateBranchState & { save: (request: BranchRequest) => Promise<BranchView | null> } {
  const service = useRoomService();
  const [state, setState] = useState<CreateBranchState>({ status: 'idle' });

  const save = useCallback(
    async (request: BranchRequest) => {
      setState({ status: 'saving' });
      try {
        const created = await service.createBranch(request);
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
    // 422 CITY_OUTSIDE_SUBREGION: the list changed after the page loaded it.
    if (error.status === 422) return 'This city is not one RoomScanner lists. Choose another city.';
    if (error.status === 400) return 'Some details are not valid. Check the fields and try again.';
  }
  return 'The property could not be saved. Try again.';
}
