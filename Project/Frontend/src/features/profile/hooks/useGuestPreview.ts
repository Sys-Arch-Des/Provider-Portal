// Headless business component: "How guests see you".
// Combines read-only listing stats with the profile values being edited,
// so the card updates live before the user saves.

import { useCallback, useEffect, useMemo, useState } from 'react';
import { useProfileApi } from '../services/ProfileApiContext';
import { formatMoney } from '../../../utils/money';
import { PROVIDER_CATEGORIES, type ProviderCategory } from '../types';

/** Profile values the preview reads; null until the profile has loaded. */
export interface GuestPreviewInput {
  displayName: string;
  category: ProviderCategory | null;
  addressLine: string;
  city: string;
  logoUrl: string | null;
}

export type LoadState = 'loading' | 'ready' | 'error';

export interface GuestPreview {
  title: string;
  meta: string[];
  amenities: string[];
  rating: number | null;
  priceText: string | null;
  photoUrl: string | null;
  logoUrl: string | null;
  /** The reviews, and the price, photo and facilities of the rooms. They load apart: one can fail without the other. */
  reviewsState: LoadState;
  roomsState: LoadState;
  /** Loads what failed again ("Try again"). */
  reloadStats: () => void;
}

// Moved to utils/money; re-exported so existing imports keep working.
export { formatMoney };

/** Loads one part of the card. */
function usePart<T>(load: (signal?: AbortSignal) => Promise<T>) {
  const [data, setData] = useState<T | null>(null);
  const [state, setState] = useState<LoadState>('loading');
  const [attempt, setAttempt] = useState(0);

  useEffect(() => {
    const ctrl = new AbortController();
    load(ctrl.signal)
      .then((loaded) => {
        if (ctrl.signal.aborted) return;
        setData(loaded);
        setState('ready');
      })
      .catch(() => !ctrl.signal.aborted && setState('error'));
    return () => ctrl.abort();
  }, [load, attempt]);

  const reload = useCallback(() => {
    setState('loading');
    setAttempt((n) => n + 1);
  }, []);

  return { data, state, reload };
}

export function useGuestPreview(input: GuestPreviewInput | null): GuestPreview | null {
  const api = useProfileApi();
  const { data: reviews, state: reviewsState, reload: reloadReviews } = usePart(api.getGuestPreviewReviews);
  const { data: rooms, state: roomsState, reload: reloadRooms } = usePart(api.getGuestPreviewRooms);

  const reloadStats = useCallback(() => {
    if (reviewsState === 'error') reloadReviews();
    if (roomsState === 'error') reloadRooms();
  }, [reviewsState, roomsState, reloadReviews, reloadRooms]);

  return useMemo(() => {
    if (!input) return null;
    const categoryLabel = PROVIDER_CATEGORIES.find((c) => c.value === input.category)?.label ?? '';
    // Area = last part of the street address ("Bach Dang Street, Hai Chau" -> "Hai Chau").
    const area = input.addressLine
      .split(',')
      .map((s) => s.trim())
      .filter(Boolean)
      .slice(1)
      .pop();
    const location = [area, input.city].filter(Boolean).join(', ');
    const reviewCount = reviews ? `${reviews.reviewCount} review${reviews.reviewCount === 1 ? '' : 's'}` : null;
    return {
      title: input.displayName,
      meta: [categoryLabel, location, reviewCount].filter((s): s is string => Boolean(s)),
      amenities: rooms?.amenities ?? [],
      rating: reviews?.rating ?? null,
      priceText: rooms?.fromPrice ? formatMoney(rooms.fromPrice) : null,
      photoUrl: rooms?.photoUrl ?? null,
      logoUrl: input.logoUrl,
      reviewsState,
      roomsState,
      reloadStats,
    };
  }, [input, reviews, rooms, reviewsState, roomsState, reloadStats]);
}
