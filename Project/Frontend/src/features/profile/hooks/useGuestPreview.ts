// Headless business component: "How guests see you".
// Combines read-only listing stats with the profile values being edited,
// so the card updates live before the user saves.

import { useCallback, useEffect, useMemo, useState } from 'react';
import { useProfileApi } from '../services/ProfileApiContext';
import { formatMoney } from '../../../utils/money';
import { PROVIDER_CATEGORIES, type GuestPreviewStats, type ProviderCategory } from '../types';

/** Profile values the preview reads; null until the profile has loaded. */
export interface GuestPreviewInput {
  displayName: string;
  category: ProviderCategory | null;
  addressLine: string;
  city: string;
  logoUrl: string | null;
}

export interface GuestPreview {
  title: string;
  meta: string[];
  amenities: string[];
  rating: number | null;
  priceText: string | null;
  photoUrl: string | null;
  logoUrl: string | null;
  /** Reviews, amenities, price and photo: loading, loaded, or failed to load. */
  statsState: 'loading' | 'ready' | 'error';
  /** Same as statsState === 'error'. */
  statsUnavailable: boolean;
  /** Loads the stats again after an error ("Try again"). */
  reloadStats: () => void;
}

// Moved to utils/money; re-exported so existing imports keep working.
export { formatMoney };

export function useGuestPreview(input: GuestPreviewInput | null): GuestPreview | null {
  const api = useProfileApi();
  const [stats, setStats] = useState<GuestPreviewStats | null>(null);
  const [statsState, setStatsState] = useState<GuestPreview['statsState']>('loading');
  const [attempt, setAttempt] = useState(0);

  useEffect(() => {
    const ctrl = new AbortController();
    api
      .getGuestPreview(ctrl.signal)
      .then((s) => {
        if (ctrl.signal.aborted) return;
        setStats(s);
        setStatsState('ready');
      })
      .catch(() => !ctrl.signal.aborted && setStatsState('error'));
    return () => ctrl.abort();
  }, [api, attempt]);

  const reloadStats = useCallback(() => {
    setStatsState('loading');
    setAttempt((n) => n + 1);
  }, []);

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
    const reviews = stats ? `${stats.reviewCount} review${stats.reviewCount === 1 ? '' : 's'}` : null;
    return {
      title: input.displayName,
      meta: [categoryLabel, location, reviews].filter((s): s is string => Boolean(s)),
      amenities: stats?.amenities ?? [],
      rating: stats?.rating ?? null,
      priceText: stats?.fromPrice ? formatMoney(stats.fromPrice) : null,
      photoUrl: stats?.photoUrl ?? null,
      logoUrl: input.logoUrl,
      statsState,
      statsUnavailable: statsState === 'error',
      reloadStats,
    };
  }, [input, stats, statsState, reloadStats]);
}
