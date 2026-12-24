// Headless: partner sharing (PMS) subscription summary. Read-only here;
// "Manage sharing" belongs to the sharing feature.

import { useCallback, useEffect, useState } from 'react';
import { useProfileApi } from '../services/ProfileApiContext';
import type { PartnerSharing } from '../types';

export type PartnerSharingLoadState = 'loading' | 'ready' | 'error';

export interface PartnerSharingSummary {
  state: PartnerSharingLoadState;
  isActive: boolean;
  headline: string;
  feeText: string | null;
  /** Loads the status again after an error ("Try again"). */
  reload: () => void;
}

const statusLabel: Record<PartnerSharing['status'], string> = {
  ACTIVE: 'Active',
  INACTIVE: 'Not active',
  EXPIRED: 'Expired',
};

const fmtDate = (iso: string) =>
  new Date(`${iso}T00:00:00Z`).toLocaleDateString('en-GB', {
    day: 'numeric',
    month: 'short',
    year: 'numeric',
    timeZone: 'UTC',
  });

export function usePartnerSharing(): PartnerSharingSummary {
  const api = useProfileApi();
  const [data, setData] = useState<PartnerSharing | null>(null);
  const [state, setState] = useState<PartnerSharingLoadState>('loading');
  const [attempt, setAttempt] = useState(0);

  useEffect(() => {
    const ctrl = new AbortController();
    api
      .getPartnerSharing(ctrl.signal)
      .then((d) => {
        if (!ctrl.signal.aborted) {
          setData(d);
          setState('ready');
        }
      })
      .catch(() => !ctrl.signal.aborted && setState('error'));
    return () => ctrl.abort();
  }, [api, attempt]);

  const reload = useCallback(() => {
    setState('loading');
    setAttempt((n) => n + 1);
  }, []);

  return {
    state,
    isActive: data?.status === 'ACTIVE',
    headline: data
      ? `${statusLabel[data.status]} · ${fmtDate(data.validFrom)} – ${fmtDate(data.validUntil)}`
      : 'Not active',
    feeText: data
      ? `${(data.annualFee.amount / (data.annualFee.currency === 'VND' ? 1 : 100)).toLocaleString('en-US')} ${data.annualFee.currency} a year`
      : null,
    reload,
  };
}
