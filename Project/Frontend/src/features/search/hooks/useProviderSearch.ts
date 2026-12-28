// Headless search results (FE-U01, SEARCH-M02): the providers that match, a page at a time with the service's cursor.
// Each answer remembers the search it belongs to, so a slow answer for an older search is never shown.
import { useCallback, useEffect, useRef, useState } from 'react';
import { useSearchService } from '../services/SearchServiceContext';
import type { ProviderSummary, SearchCriteria } from '../types';

export type ProviderSearchState =
  /** Nothing to search for yet. */
  | { status: 'idle' }
  | { status: 'loading' }
  /** No answer. Never the same as "no matches". */
  | { status: 'error' }
  | { status: 'ready'; items: ProviderSummary[]; hasMore: boolean; more: 'idle' | 'loading' | 'error' };

type Result = { status: 'error' } | { status: 'ready'; items: ProviderSummary[]; nextCursor: string | null; more: 'idle' | 'loading' | 'error' };

/** Adds a page under the rows already shown. A provider that comes twice, in one page or in two, is shown once. */
function append(items: ProviderSummary[], page: ProviderSummary[]) {
  const byId = new Map(items.map((p) => [p.providerId, p]));
  for (const p of page) if (!byId.has(p.providerId)) byId.set(p.providerId, p);
  return [...byId.values()];
}

export function useProviderSearch(criteria: SearchCriteria | null) {
  const service = useSearchService();
  const [attempt, setAttempt] = useState(0);
  const key = criteria && `${attempt} ${JSON.stringify(criteria)}`;
  const [answer, setAnswer] = useState<{ key: string; result: Result } | null>(null);
  const run = useRef<{ ctrl: AbortController; busy: boolean } | null>(null);

  useEffect(() => {
    if (!criteria || !key) return;
    const ctrl = new AbortController();
    run.current = { ctrl, busy: false };
    service.searchProviders(criteria, undefined, ctrl.signal).then(
      (page) => {
        if (!ctrl.signal.aborted) setAnswer({ key, result: { status: 'ready', items: append([], page.items), nextCursor: page.nextCursor, more: 'idle' } });
      },
      () => {
        if (!ctrl.signal.aborted) setAnswer({ key, result: { status: 'error' } });
      },
    );
    return () => {
      ctrl.abort();
      // Going back to this search starts at page 1 again; its old rows and cursor must not mix with the new ones.
      setAnswer(null);
    };
    // The key holds the criteria and the attempt.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [service, key]);

  const result = answer && answer.key === key ? answer.result : null;
  const cursor = result?.status === 'ready' ? result.nextCursor : null;

  const loadMore = () => {
    const current = run.current;
    if (!criteria || !current || current.busy || cursor === null) return;
    current.busy = true;
    const update = (change: (r: Extract<Result, { status: 'ready' }>) => Result) => {
      if (current.ctrl.signal.aborted) return;
      setAnswer((a) => (a && a.key === key && a.result.status === 'ready' ? { ...a, result: change(a.result) } : a));
    };
    update((r) => ({ ...r, more: 'loading' }));
    service.searchProviders(criteria, cursor, current.ctrl.signal).then(
      (page) => {
        current.busy = false;
        update((r) => ({ ...r, items: append(r.items, page.items), nextCursor: page.nextCursor, more: 'idle' }));
      },
      () => {
        current.busy = false;
        // The cursor stays, so the next try asks for the same page.
        update((r) => ({ ...r, more: 'error' }));
      },
    );
  };

  const retry = useCallback(() => setAttempt((n) => n + 1), []);

  let state: ProviderSearchState;
  if (!key) state = { status: 'idle' };
  else if (!result) state = { status: 'loading' };
  else if (result.status === 'error') state = result;
  else state = { status: 'ready', items: result.items, hasMore: result.nextCursor !== null, more: result.more };
  return { state, retry, loadMore };
}
