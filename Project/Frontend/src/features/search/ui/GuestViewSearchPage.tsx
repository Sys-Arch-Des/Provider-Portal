// Page for SRS 2.5 "Guest view" (M2-55d; Figma 9:453, 60:1575, 60:1633; phones 66:773, 66:920, 66:980): the provider runs
// the search a guest runs. The URL holds the search, so Back and a shared link open the same results.
//
// Differences from the design, on purpose:
//  - the count is exact only on the last page, because PP-01 sends no total;
//  - the filters are chips on wide screens too: Figma shows only their names there, with no way to change them;
//  - the "Name or keyword" box is not in the design: PP-SEARCH-S01 asks for a search by property name.
//
// Coming back from a room loads the first page of results only. A property from a later page is not opened again.
import { useEffect, useRef } from 'react';
import { useSearchParams } from 'react-router';
import { Button } from '../../../components/common/Button';
import { EmptyState } from '../../../components/common/EmptyState';
import { AMENITIES, useCities, type CityView } from '../../rooms';
import { checkStay, localToday, readFilters, readStay, toParams } from '../criteria';
import { useProviderSearch } from '../hooks/useProviderSearch';
import { useStayDraft } from '../hooks/useStayDraft';
import type { Filters, SearchCriteria, Stay } from '../types';
import { ProviderResults } from './ProviderResults';
import { SearchForm } from './SearchForm';
import { noMatchText } from './searchText';
import '../../../components/common/ui.css';
import './guest-view.css';

const AMENITY_CODES = AMENITIES.map((a) => a.code);
const NO_FILTERS: Filters = { categories: [], amenities: [] };

export function GuestViewSearchPage({ today = localToday() }: { today?: string }) {
  const cities = useCities();

  if (cities.status === 'ready') return <GuestSearch cities={cities.cities} today={today} />;
  return (
    <section className="ui-page gv-page" aria-busy={cities.status === 'loading'}>
      <h1 className="ui-page__title">Guest view</h1>
      {cities.status === 'loading' ? (
        <p role="status">Loading…</p>
      ) : (
        <Unavailable onRetry={cities.retry} />
      )}
    </section>
  );
}

function GuestSearch({ cities, today }: { cities: readonly CityView[]; today: string }) {
  const [params, setParams] = useSearchParams();
  const bodyRef = useRef<HTMLDivElement>(null);

  const linked = readStay(params);
  const city = cities.find((c) => c.cityCode === linked?.city);
  // A city we don't have any more reads as "no city chosen".
  const stay: Stay | null = linked && { ...linked, city: city?.cityCode ?? '' };
  const filters = readFilters(params, AMENITY_CODES);
  const valid = stay !== null && Object.keys(checkStay(stay, today)).length === 0;
  const criteria: SearchCriteria | null = valid && city ? { ...stay, ...filters, country: city.countryCode } : null;
  const { state, retry, loadMore } = useProviderSearch(criteria);
  const draft = useStayDraft(stay, today);

  // Coming back from a room, the results arrive after the router has restored the scroll position, so the open property
  // is brought into view here. Only for the first results of a visit: later ones follow a filter or a new search.
  const returnedTo = useRef(params.get('property'));
  const items = state.status === 'ready' ? state.items : null;
  useEffect(() => {
    if (!items) return;
    if (items.some((p) => p.providerId === returnedTo.current)) {
      bodyRef.current?.querySelector('.gv-result[aria-pressed="true"]')?.scrollIntoView?.({ block: 'center' });
    }
    returnedTo.current = null;
  }, [items]);

  // A filter works in place: the page stays where it is scrolled, and the chosen property stays open if it still matches.
  // It searches with the values in the form, so the results belong to what the page shows. While those have an error, the
  // form says so and the last search is used. Before the first search it only remembers the filter.
  const setFilters = (next: Filters) => {
    const nextParams = toParams(linked && (draft.ready ?? linked), next);
    const property = params.get('property');
    if (property) nextParams.set('property', property);
    setParams(nextParams, { preventScrollReset: true });
  };
  // "Try again" and "Clear filters" disappear with their message, so focus moves to the area where the results come.
  const focusBody = () => bodyRef.current?.focus({ preventScroll: true });
  // The open property is in the URL too, so coming back from one of its rooms opens it again. It is not a step for Back.
  const withProperty = (providerId: string) => {
    const next = new URLSearchParams(params);
    next.set('property', providerId);
    return next;
  };
  const search = (next: Stay) => {
    const nextParams = toParams(next, filters);
    // The same search again asks again, instead of doing nothing.
    if (nextParams.toString() === toParams(linked, filters).toString()) retry();
    else setParams(nextParams);
  };

  return (
    <section className="gv-page" aria-busy={state.status === 'loading'}>
      <SearchForm draft={draft} cities={cities} filters={filters} onSearch={search} onFilters={setFilters} />
      <div className="gv-body" ref={bodyRef} tabIndex={-1}>
        {state.status === 'idle' && <p className="gv-message">Choose a place, dates and guests, then search.</p>}
        {state.status === 'loading' && (
          <p className="gv-message" role="status">
            Searching…
          </p>
        )}
        {state.status === 'error' && (
          <Unavailable
            onRetry={() => {
              focusBody();
              retry();
            }}
          />
        )}
        {state.status === 'ready' && criteria && city && (
          state.items.length > 0 ? (
            <ProviderResults
              results={state}
              criteria={criteria}
              cityName={city.name}
              selectedId={params.get('property')}
              onSelect={(id) => setParams(withProperty(id), { replace: true, preventScrollReset: true })}
              roomLink={(id, roomId) => `/guest-view/rooms/${encodeURIComponent(roomId)}?${withProperty(id)}`}
              onMore={loadMore}
            />
          ) : (
            <div role="status">
              <EmptyState
                title="No places match these dates"
                text={noMatchText(criteria, filters, city.name)}
                action={
                  filters.categories.length + filters.amenities.length > 0 && (
                    <Button
                      onClick={() => {
                        focusBody();
                        setFilters(NO_FILTERS);
                      }}
                    >
                      Clear filters
                    </Button>
                  )
                }
              />
            </div>
          )
        )}
      </div>
    </section>
  );
}

function Unavailable({ onRetry }: { onRetry: () => void }) {
  return (
    <div role="alert">
      <EmptyState
        title="Search isn’t answering right now"
        text="We didn’t get results back, so this is not an empty search. Your dates and filters are kept. Try again in a moment."
        action={<Button onClick={onRetry}>Try again</Button>}
      />
    </div>
  );
}
