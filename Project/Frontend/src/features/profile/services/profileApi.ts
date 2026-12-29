// Service layer (FE-L04): all backend communication for the profile page.
// Hooks depend on the ProfileApi interface only, so the mock and the real
// HTTP implementation are interchangeable.

import { HttpError, type HttpClient } from '../../../services/http/httpClient';
import type { RatingSummary } from '../../reviews/types';
import { AMENITIES, type BranchView, type RoomView } from '../../rooms/types';
import type {
  Country,
  GuestPreviewReviews,
  GuestPreviewRooms,
  GuestPreviewStats,
  LogoView,
  PartnerSharing,
  ProfileApiError,
  ProfilePatchRequest,
  ProfileView,
} from '../types';

export interface UpdateProfileOptions {
  /** Sent as If-Match. */
  version: number;
  /** Reuse when retrying the same edit. */
  idempotencyKey: string;
}

/**
 * The contract both the mock and the HTTP implementation follow.
 * Hooks only ever call these methods.
 */
export interface ProfileApi {
  getProfile(signal?: AbortSignal): Promise<ProfileView>;
  /**
   * Saves permitted fields. If countryOfResidence moves the account to another shard,
   * the backend migrates it synchronously and still answers 200 with the saved
   * ProfileView (design §6, decision G6).
   */
  updateProfile(patch: ProfilePatchRequest, opts: UpdateProfileOptions): Promise<ProfileView>;
  uploadLogo(file: File): Promise<LogoView>;
  getCountries(signal?: AbortSignal): Promise<Country[]>;
  getGuestPreview(signal?: AbortSignal): Promise<GuestPreviewStats>;
  /** The provider's rating and review count. Can take 30 seconds while the Customer Portal does not answer. */
  getGuestPreviewReviews(signal?: AbortSignal): Promise<GuestPreviewReviews>;
  /** The lowest price, facilities and cover photo of the rooms that guests can book. */
  getGuestPreviewRooms(signal?: AbortSignal): Promise<GuestPreviewRooms>;
  getPartnerSharing(signal?: AbortSignal): Promise<PartnerSharing | null>;
}

export function toProfileApiError(err: unknown): ProfileApiError {
  if (err instanceof HttpError) {
    return {
      status: err.status,
      code: err.body?.code ?? 'HTTP_ERROR',
      message: err.body?.message ?? err.message,
      retryable: err.body?.retryable ?? err.status >= 500,
      fieldErrors: err.body?.fieldErrors ?? [],
    };
  }
  if (isProfileApiError(err)) return err;
  return {
    status: 0,
    code: 'NETWORK_ERROR',
    message: 'Could not reach the server.',
    retryable: true,
    fieldErrors: [],
  };
}

export function isProfileApiError(err: unknown): err is ProfileApiError {
  return typeof err === 'object' && err !== null && 'code' in err && 'status' in err;
}

/** The card's figures, from the rooms that guests can still book. */
function previewOf(rooms: RoomView[]): GuestPreviewRooms {
  // Yesterday in UTC, so a room on its last day is not left out in any time zone.
  const yesterday = new Date(Date.now() - 24 * 60 * 60 * 1000).toISOString().slice(0, 10);
  const open = rooms.filter((r) => r.bookable && (r.availableUntil === null || r.availableUntil >= yesterday));
  // Prices in dong and dollars can't be compared: with properties in both countries, the newest one decides.
  const prices = open.map((r) => r.pricePerNight).filter((p) => p.currency === open[0].pricePerNight.currency);
  const cover = open.flatMap((r) => r.images).find((image) => image.sortOrder === 0);
  return {
    photoUrl: cover?.url ?? null,
    amenities: AMENITIES.filter((a) => open.some((r) => r.amenities.includes(a.code))).map((a) => a.label),
    fromPrice: prices.length > 0 ? prices.reduce((low, p) => (p.amount < low.amount ? p : low)) : null,
  };
}

export function createHttpProfileApi(http: HttpClient): ProfileApi {
  return {
    getProfile: (signal) => http.get<ProfileView>('/api/v1/providers/me/profile', { signal }),

    updateProfile: (patch, { version, idempotencyKey }) =>
      http.patch<ProfileView>('/api/v1/providers/me/profile', {
        body: patch,
        headers: { 'If-Match': String(version), 'Idempotency-Key': idempotencyKey },
      }),

    uploadLogo: (file) => {
      const form = new FormData();
      form.append('file', file);
      return http.put<LogoView>('/api/v1/providers/me/logo', { body: form });
    },

    getCountries: (signal) => http.get<Country[]>('/api/v1/reference/countries', { signal }),

    // [GUESS] not in the design's endpoint table yet; see README.
    getGuestPreview: (signal) => http.get<GuestPreviewStats>('/api/v1/providers/me/guest-preview', { signal }),

    // No service has an endpoint for the preview card, so it is put together from Rating and Room Service (#346).
    getGuestPreviewReviews: async (signal) => {
      const { overall } = await http.get<RatingSummary>('/api/v1/ratings/summary', { signal });
      return { rating: overall.average, reviewCount: overall.count };
    },

    getGuestPreviewRooms: async (signal) => {
      const branches = await http.get<BranchView[]>('/api/v1/branches', { signal });
      const rooms = await Promise.all(branches.map((b) =>
        http.get<RoomView[]>(`/api/v1/branches/${encodeURIComponent(b.branchId)}/rooms`, { signal })));
      return previewOf(rooms.flat());
    },

    // [GUESS] owned by the partner-sharing feature; see README.
    getPartnerSharing: (signal) =>
      http.get<PartnerSharing | null>('/api/v1/providers/me/partner-sharing', { signal }),
  };
}
