// Headless business component: "How guests see you".
// Combines read-only listing stats with the profile values being edited,
// so the card updates live before the user saves.

import { useEffect, useMemo, useState } from 'react';
import { useProfileApi } from '../services/ProfileApiContext';
import { PROVIDER_CATEGORIES, type GuestPreviewStats, type Money, type ProviderCategory } from '../types';

/** Profile values the preview reads; null until the profile has loaded. */
export interface GuestPreviewInput {
  displayName: string;
  category: ProviderCategory;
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
  statsUnavailable: boolean;
}

export function formatMoney(m: Money): string {
  const minorDigits = m.currency === 'VND' ? 0 : 2;
  return new Intl.NumberFormat('en-US', {
    style: 'currency',
    currency: m.currency,
    currencyDisplay: 'narrowSymbol',
    maximumFractionDigits: minorDigits,
    minimumFractionDigits: 0,
  }).format(m.amount / 10 ** minorDigits);
}

export function useGuestPreview(input: GuestPreviewInput | null): GuestPreview | null {
  const api = useProfileApi();
  const [stats, setStats] = useState<GuestPreviewStats | null>(null);
  const [failed, setFailed] = useState(false);

  useEffect(() => {
    const ctrl = new AbortController();
    api
      .getGuestPreview(ctrl.signal)
      .then((s) => !ctrl.signal.aborted && setStats(s))
      .catch(() => !ctrl.signal.aborted && setFailed(true));
    return () => ctrl.abort();
  }, [api]);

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
      statsUnavailable: failed,
    };
  }, [input, stats, failed]);
}
