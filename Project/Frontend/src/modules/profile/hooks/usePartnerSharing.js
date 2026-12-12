// Headless: partner sharing (PMS) subscription summary. Read-only here;
// "Manage sharing" belongs to the sharing feature.

import { useEffect, useState } from 'react';
import { useProfileApi } from '../services/ProfileApiContext';

const fmtDate = (iso) =>
  new Date(`${iso}T00:00:00Z`).toLocaleDateString('en-GB', {
    day: 'numeric',
    month: 'short',
    year: 'numeric',
    timeZone: 'UTC',
  });

export function usePartnerSharing() {
  const api = useProfileApi();
  const [data, setData] = useState(null);
  const [state, setState] = useState('loading');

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
  }, [api]);

  const statusLabel = { ACTIVE: 'Active', INACTIVE: 'Not active', EXPIRED: 'Expired' };

  return {
    state,
    isActive: data?.status === 'ACTIVE',
    headline: data
      ? `${statusLabel[data.status]} · ${fmtDate(data.validFrom)} – ${fmtDate(data.validUntil)}`
      : 'Not active',
    feeText: data
      ? `${(data.annualFee.amount / (data.annualFee.currency === 'VND' ? 1 : 100)).toLocaleString('en-US')} ${data.annualFee.currency} a year`
      : null,
  };
}
