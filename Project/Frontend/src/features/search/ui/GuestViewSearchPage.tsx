// Page for SRS 2.5 "Guest view" (M2-55d; Figma 9:453, 60:1575, 60:1633; phones 66:773, 66:920, 66:980): the provider runs
// the search a guest runs. The URL holds the search, so Back and a shared link open the same results.
//
// Differences from the design, on purpose:
//  - the count is exact only on the last page, because PP-01 sends no total;
//  - the filters are chips on wide screens too: Figma shows only their names there, with no way to change them;
//  - the "Name or keyword" box is not in the design: PP-SEARCH-S01 asks for a search by property name.
import { useRef, useState } from 'react';
import { useSearchParams } from 'react-router';
import { Button } from '../../../components/common/Button';
import { EmptyState } from '../../../components/common/EmptyState';
import { AMENITIES, useCities, type CityView } from '../../rooms';
import { checkStay, localToday, readFilters, readStay, toParams } from '../criteria';
import { useProviderSearch } from '../hooks/useProviderSearch';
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
  const [selectedId, setSelectedId] = useState<string | null>(null);
  const bodyRef = useRef<HTMLDivElement>(null);

  const linked = readStay(params);
  const city = cities.find((c) => c.cityCode === linked?.city);
  // A city we don't have any more reads as "no city chosen".
  const stay: Stay | null = linked && { ...linked, city: city?.cityCode ?? '' };
  const filters = readFilters(params, AMENITY_CODES);
  const valid = stay !== null && Object.keys(checkStay(stay, today)).length === 0;
  const criteria: SearchCriteria | null = valid && city ? { ...stay, ...filters, country: city.countryCode } : null;
  const { state, retry, loadMore } = useProviderSearch(criteria);

  // A filter works in place, so the page stays where it is scrolled.
  const setFilters = (next: Filters) => setParams(toParams(linked, next), { preventScrollReset: true });
  // "Try again" and "Clear filters" disappear with their message, so focus moves to the area where the results come.
  const focusBody = () => bodyRef.current?.focus({ preventScroll: true });
  const search = (next: Stay) => {
    const nextParams = toParams(next, filters);
    // The same search again asks again, instead of doing nothing.
    if (nextParams.toString() === toParams(linked, filters).toString()) retry();
    else setParams(nextParams);
  };

  return (
    <section className="gv-page" aria-busy={state.status === 'loading'}>
      <SearchForm stay={stay} today={today} cities={cities} filters={filters} onSearch={search} onFilters={setFilters} />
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
            <ProviderResults results={state} criteria={criteria} cityName={city.name} selectedId={selectedId} onSelect={setSelectedId} onMore={loadMore} />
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
