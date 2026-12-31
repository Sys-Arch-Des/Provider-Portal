import { HttpError, isNotFound } from '../../../services/http/httpClient';

/** Room Service answers 403 for another provider's room. The page says the same as for a missing one: retrying can't help. */
export const isRoomNotFound = (e: unknown) => isNotFound(e) || (e instanceof HttpError && e.status === 403);
