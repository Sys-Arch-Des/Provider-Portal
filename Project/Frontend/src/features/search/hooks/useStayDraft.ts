// What the provider has typed in the search form. The page needs it too: a filter searches with these values (M2-79).
import { useState } from 'react';
import { checkStay, defaultStay } from '../criteria';
import type { Stay } from '../types';

interface Draft {
  /** The stay in the URL this draft started from. */
  from: string;
  stay: Stay;
  /** Errors show after the first Search, or at once for a link whose dates have passed. */
  checked: boolean;
}

export function useStayDraft(searched: Stay | null, today: string) {
  const from = JSON.stringify(searched);
  const [draft, setDraft] = useState<Draft | null>(null);
  // A draft counts only for the stay it started from. Once the URL has another stay it is thrown away for good, so Back
  // and Forward to another stay show the one in the URL.
  if (draft && draft.from !== from) setDraft(null);
  const fresh: Draft = { from, stay: searched ?? defaultStay(today), checked: searched !== null };
  const { stay, checked } = draft?.from === from ? draft : fresh;
  const edit = (change: (d: Draft) => Partial<Draft>) =>
    setDraft((d) => {
      const base = d?.from === from ? d : fresh;
      return { ...base, ...change(base) };
    });
  const found = checkStay(stay, today);

  return {
    stay,
    errors: checked ? found : {},
    /** The stay to search with, or null while a value is missing or wrong. */
    ready: Object.keys(found).length === 0 ? { ...stay, q: stay.q.trim() } : null,
    setStay: (change: (s: Stay) => Stay) => edit((d) => ({ stay: change(d.stay) })),
    showErrors: () => edit(() => ({ checked: true })),
  };
}

export type StayDraft = ReturnType<typeof useStayDraft>;
