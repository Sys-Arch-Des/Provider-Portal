// Saves the details of a room (PUT /api/v1/rooms/{roomId}) without overwriting someone else's edit.
// Room Service refuses an edit of an old version (409 VERSION_CONFLICT). Adding or removing a photo also makes a new
// version, on this page or anywhere else, and that is no conflict: so after a 409 the room is read again, and if its
// details are still the ones this form started from, the edit is sent once more with the new version.
import { useCallback, useState } from 'react';
import { HttpError } from '../../../services/http/httpClient';
import { useRoomService } from '../services/RoomServiceContext';
import type { RoomService } from '../services/roomService';
import type { RoomUpdateRequest, RoomView } from '../types';

/** The fields of the form, by their name in the request. */
export type RoomField = keyof RoomUpdateRequest;
export type RoomFieldErrors = Partial<Record<RoomField, string>>;

export type UpdateRoomState =
  | { status: 'idle' }
  | { status: 'saving' }
  /** Someone else changed the room's details since this form was opened; nothing was saved. */
  | { status: 'conflict' }
  | { status: 'error'; message: string; fieldErrors: RoomFieldErrors };

const FIELDS: readonly RoomField[] = [
  'name', 'description', 'roomType', 'maxGuests', 'quantity', 'pricePerNightMinor', 'availableFrom', 'availableUntil',
  'bookable', 'amenities',
];

/** `original` is the room as the form was filled from it. */
export function useUpdateRoom(original: RoomView): UpdateRoomState & {
  /** The saved room, or null when it was not saved. */
  save: (request: RoomUpdateRequest) => Promise<RoomView | null>;
} {
  const service = useRoomService();
  const [state, setState] = useState<UpdateRoomState>({ status: 'idle' });

  const save = useCallback(
    async (request: RoomUpdateRequest) => {
      setState({ status: 'saving' });
      try {
        const saved = await update(service, original, request);
        setState({ status: 'idle' });
        return saved;
      } catch (e) {
        setState(isVersionConflict(e) ? { status: 'conflict' } : failureOf(e));
        return null;
      }
    },
    [service, original],
  );

  return { ...state, save };
}

async function update(service: RoomService, original: RoomView, request: RoomUpdateRequest): Promise<RoomView> {
  try {
    return await service.updateRoom(original.roomId, original.version, request);
  } catch (e) {
    if (!isVersionConflict(e)) throw e;
    const latest = await service.getRoom(original.roomId);
    if (detailsOf(latest) !== detailsOf(original)) throw e;
    return service.updateRoom(original.roomId, latest.version, request);
  }
}

/** Everything this form edits, as text to compare. Photos are left out: they are saved on their own. */
function detailsOf(room: RoomView): string {
  return JSON.stringify([
    room.name, room.description, room.roomType, room.maxGuests, room.quantity, room.pricePerNight.amount,
    room.pricePerNight.currency, room.availableFrom, room.availableUntil, room.bookable, [...room.amenities].sort(),
  ]);
}

const isVersionConflict = (e: unknown) => e instanceof HttpError && e.code === 'VERSION_CONFLICT';

function failureOf(error: unknown): UpdateRoomState {
  const fieldErrors: RoomFieldErrors = {};
  if (error instanceof HttpError) {
    for (const { field, message } of error.fieldErrors ?? []) {
      const known = FIELDS.find((f) => f === field);
      if (known) fieldErrors[known] ??= sentence(message);
    }
  }
  return { status: 'error', message: messageFor(error), fieldErrors };
}

/** Room Service writes "must be greater than 0", to read after the field's name; next to the field it stands alone. */
const sentence = (message: string) => `${message.charAt(0).toUpperCase()}${message.slice(1)}.`;

function messageFor(error: unknown): string {
  if (error instanceof HttpError) {
    if (error.status === 404 || error.status === 403) return 'This room is no longer yours or no longer exists.';
    if (error.status === 400) return 'Some details are not valid. Check the fields and try again.';
    if (error.status === 503) return 'The room can’t be saved right now. Try again in a moment.';
  }
  return 'The room could not be saved. Try again.';
}
