// Headless business component: "How guests see you".
// Combines read-only listing stats with the profile values being edited,
// so the card updates live before the user saves.

import { useEffect, useMemo, useState } from 'react';
import { useProfileApi } from '../services/ProfileApiContext';
import { PROVIDER_CATEGORIES } from '../types';

export function formatMoney(m) {
  const minorDigits = m.currency === 'VND' ? 0 : 2;
  return new Intl.NumberFormat('en-US', {
    style: 'currency',
    currency: m.currency,
    currencyDisplay: 'narrowSymbol',
    maximumFractionDigits: minorDigits,
    minimumFractionDigits: 0,
  }).format(m.amount / 10 ** minorDigits);
}

export function useGuestPreview(input) {
  const api = useProfileApi();
  const [stats, setStats] = useState(null);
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
      meta: [categoryLabel, location, reviews].filter(Boolean),
      amenities: stats?.amenities ?? [],
      rating: stats?.rating ?? null,
      priceText: stats?.fromPrice ? formatMoney(stats.fromPrice) : null,
      photoUrl: stats?.photoUrl ?? null,
      logoUrl: input.logoUrl,
      statsUnavailable: failed,
    };
  }, [input, stats, failed]);
}
