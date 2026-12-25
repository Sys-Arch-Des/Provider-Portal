// The search results (Figma "Result row" 3:197, "Mobile result card" 63:171) and the free rooms of the selected property
// (Figma "Room offer" 3:198). The rooms follow their property in the page, so they are read right after it; the
// stylesheet puts them in the right column on wide screens.
import { useEffect, useRef } from 'react';
import { Button } from '../../../components/common/Button';
import { useInfiniteList } from '../../../components/headless/useInfiniteList';
import { formatMoney } from '../../../utils/money';
import { useProviderRooms } from '../hooks/useProviderRooms';
import type { ProviderSearchState } from '../hooks/useProviderSearch';
import type { ProviderSummary, SearchCriteria } from '../types';
import { countText, datesText, leftText, metaText, roomMetaText } from './searchText';

export interface ProviderResultsProps {
  results: Extract<ProviderSearchState, { status: 'ready' }>;
  criteria: SearchCriteria;
  cityName: string;
  selectedId: string | null;
  onSelect: (providerId: string) => void;
  onMore: () => void;
}

export function ProviderResults({ results, criteria, cityName, selectedId, onSelect, onMore }: ProviderResultsProps) {
  const { items, hasMore, more } = results;
  // The first property is open until another one is chosen.
  const openId = items.some((p) => p.providerId === selectedId) ? selectedId : items[0]?.providerId;
  const listRef = useRef<HTMLUListElement>(null);
  const focusFrom = useRef<number | null>(null);
  const moreRef = useRef<HTMLDivElement>(null);
  // Scrolling loads the next page and leaves focus alone, unless it is on the button: that one goes away with the last
  // page, so it counts as pressed. After a failure only the button asks again.
  const endRef = useInfiniteList({
    enabled: hasMore && more === 'idle',
    onMore: () => {
      if (moreRef.current?.contains(document.activeElement)) focusFrom.current = items.length;
      onMore();
    },
  });

  // After "Show more", focus moves to the first new property.
  useEffect(() => {
    if (focusFrom.current === null || more !== 'idle') return;
    const target = Math.min(focusFrom.current, items.length - 1);
    focusFrom.current = null;
    listRef.current?.querySelectorAll<HTMLButtonElement>('.gv-result')[target]?.focus();
  }, [items, more]);

  const showMore = () => {
    focusFrom.current = items.length;
    if (more !== 'loading') onMore();
  };

  return (
    <div className="gv-results">
      <div role="status">
        <h2 className="gv-results__count">{countText(items.length, hasMore, cityName)}</h2>
      </div>
      <ul className="gv-results__list" ref={listRef}>
        {items.map((p, i) => (
          <li key={p.providerId}>
            <ResultRow provider={p} open={p.providerId === openId} tone={i % 3} onSelect={() => onSelect(p.providerId)} />
            {p.providerId === openId && <RoomPanel provider={p} criteria={criteria} />}
          </li>
        ))}
      </ul>
      {hasMore && (
        <div className="gv-more" ref={moreRef}>
          <div ref={endRef} />
          {more === 'error' && <p role="alert">We couldn’t load more properties.</p>}
          <Button aria-disabled={more === 'loading' || undefined} onClick={showMore}>
            {more === 'loading' ? 'Loading…' : more === 'error' ? 'Try again' : 'Show more'}
          </Button>
        </div>
      )}
    </div>
  );
}

function ResultRow({ provider: p, open, tone, onSelect }: { provider: ProviderSummary; open: boolean; tone: number; onSelect: () => void }) {
  return (
    <button type="button" className="gv-result" aria-pressed={open} onClick={onSelect}>
      {p.logoUrl ? (
        <img className="gv-result__photo" src={p.logoUrl} alt="" />
      ) : (
        <span className={`gv-result__photo gv-result__photo--${tone}`} aria-hidden="true">
          Photo
        </span>
      )}
      <span className="gv-result__name">{p.name}</span>
      <span className="gv-result__meta">{metaText(p)}</span>
      <span className="gv-result__left">{leftText(p.availableQuantity)}</span>
      <span className="gv-result__price">{formatMoney(p.minPricePerNight)}</span>
      <span className="gv-result__per">per night, from</span>
      <span className="gv-result__rating">
        {p.overallRating === null ? (
          'No reviews yet'
        ) : (
          <>
            <span className="ui-visually-hidden">Rated </span>
            {p.overallRating.toFixed(1)}
            <span aria-hidden="true"> ★</span>
            <span className="ui-visually-hidden"> out of 5</span>
          </>
        )}
      </span>
    </button>
  );
}

function RoomPanel({ provider, criteria }: { provider: ProviderSummary; criteria: SearchCriteria }) {
  const rooms = useProviderRooms(provider.providerId, criteria);
  const panelRef = useRef<HTMLElement>(null);
  return (
    <section className="gv-rooms" ref={panelRef} tabIndex={-1} aria-label={`Rooms at ${provider.name}`} aria-busy={rooms.status === 'loading'}>
      <h3 className="gv-rooms__title">
        {provider.name} · {datesText(criteria)}
      </h3>
      {rooms.status === 'loading' && <p className="gv-rooms__note">Loading rooms…</p>}
      {rooms.status === 'error' && (
        <div role="alert">
          <p className="gv-rooms__note">We couldn’t load the rooms.</p>
          <Button
            onClick={() => {
              panelRef.current?.focus({ preventScroll: true }); // the button goes away
              rooms.retry();
            }}
          >
            Try again
          </Button>
        </div>
      )}
      {rooms.status === 'ready' && (
        <>
          <ul className="gv-rooms__list">
            {rooms.rooms.map((r) => (
              <li key={r.roomId} className="gv-offer">
                <span className="gv-offer__name">{r.name}</span>
                <span className="gv-offer__price">{formatMoney(r.pricePerNight)}</span>
                <span className="gv-offer__meta">{roomMetaText(r)}</span>
                <span className="gv-offer__left">{leftText(r.availableQuantity)}</span>
              </li>
            ))}
          </ul>
          <p className="gv-rooms__note">Don’t see one of your rooms? Make sure it’s open for these dates and fits the number of guests.</p>
        </>
      )}
    </section>
  );
}
