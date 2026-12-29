// Page for SRS 2.5 "Room as guests see it" (M2-55e; Figma 9:554, phone 66:865): a read-only preview of one room for the
// searched dates and guests. The URL carries the search, so the back link opens the same results.
//
// Differences from the design, on purpose:
//  - no "Premium members get 10% off": the room details (PP-03) have no discount;
//  - phones also show the bed, which the design has on wide screens only;
//  - the card has the dates and the guests on two lines, because one line is too short for a longer stay.
import { useRef, type ReactNode } from 'react';
import { Link, useParams, useSearchParams } from 'react-router';
import { Button } from '../../../components/common/Button';
import { EmptyState } from '../../../components/common/EmptyState';
import { formatMoney } from '../../../utils/money';
import { AMENITIES, useCities } from '../../rooms';
import { checkStay, localToday, nightsOf, readStay } from '../criteria';
import { useGuestRoom } from '../hooks/useGuestRoom';
import { useMediaQuery } from '../hooks/useMediaQuery';
import type { GuestRoom, Stay } from '../types';
import { datesText, freeText, partyText, plural, ratingText, roomMetaText } from './searchText';
import '../../../components/common/ui.css';
import './guest-room.css';

export function GuestRoomPage({ today = localToday() }: { today?: string }) {
  const { roomId = '' } = useParams();
  const [params] = useSearchParams();
  const cities = useCities();
  const pageRef = useRef<HTMLElement>(null);
  const linked = readStay(params);
  const stay = linked && Object.keys(checkStay(linked, today)).length === 0 ? linked : null;
  const state = useGuestRoom(roomId, stay);
  const city = cities.status === 'ready' && cities.cities.find((c) => c.cityCode === linked?.city)?.name;

  const results = `/guest-view?${params}`;

  let content: ReactNode;
  if (!stay) {
    content = <Message title="Choose dates first" text="The search in this link is incomplete, or its dates can’t be searched. Search in Guest view, then open the room." to={results} />;
  } else if (state.status === 'loading') {
    content = <p role="status">Loading room…</p>;
  } else if (state.status === 'not-found') {
    content = <Message title="We can’t find this room" text="It may be archived, or the link is wrong." to={results} />;
  } else if (state.status === 'error') {
    content = (
      <div role="alert">
        <EmptyState
          title="We couldn’t load this room"
          text="Try again in a moment."
          action={
            <Button
              onClick={() => {
                pageRef.current?.focus({ preventScroll: true }); // the button goes away
                state.retry();
              }}
            >
              Try again
            </Button>
          }
        />
      </div>
    );
  } else {
    content = <Preview room={state.room} stay={stay} />;
  }

  return (
    <section className="ui-page gr-page" ref={pageRef} tabIndex={-1} aria-busy={stay !== null && state.status === 'loading'}>
      <div className="gr-top">
        <Link className="gr-back" to={results}>
          <span aria-hidden="true">‹ </span>
          {city ? `Results in ${city}` : 'Guest view'}
        </Link>
        {stay && (state.status === 'loading' || state.status === 'ready') && <p className="gr-badge">Preview: this is how guests see the room</p>}
      </div>
      {!(stay && state.status === 'ready') && <h1 className="ui-visually-hidden">Room as guests see it</h1>}
      {content}
    </section>
  );
}

function Message({ title, text, to }: { title: string; text: string; to: string }) {
  return (
    <EmptyState
      title={title}
      text={text}
      action={
        <Link className="ui-btn ui-btn--secondary gr-link" to={to}>
          Go to Guest view
        </Link>
      }
    />
  );
}

function Preview({ room, stay }: { room: GuestRoom; stay: Stay }) {
  const services = AMENITIES.filter((a) => room.amenities.includes(a.code));
  return (
    <>
      <Photos room={room} />
      <div className="gr-info">
        <div>
          <h1 className="gr-title">
            {room.name}
            {room.providerName && <span className="gr-title__property"> · {room.providerName}</span>}
          </h1>
          <p className="gr-meta">
            {room.providerName && <span className="gr-meta__property">{room.providerName} · </span>}
            {[roomMetaText(room), room.branchAddress, ratingText(room)].filter(Boolean).join(' · ')}
          </p>
          {room.description && <p className="gr-description">{room.description}</p>}
          {services.length > 0 && (
            <ul className="gr-services" aria-label="Services">
              {services.map((a) => (
                <li key={a.code} className="ui-chip ui-chip--option ui-chip--static">
                  {a.label}
                </li>
              ))}
            </ul>
          )}
        </div>
        <div className="gr-card">
          <dl className="gr-facts">
            <div className="gr-fact gr-fact--price">
              <dt>Price</dt>
              <dd>
                <span className="gr-price">{formatMoney(room.pricePerNight)}</span> <span className="gr-per">per night</span>
              </dd>
            </div>
            <div className="gr-fact">
              <dt>Dates</dt>
              <dd>
                {datesText(stay)} · {plural(nightsOf(stay), 'night', 'nights')}
              </dd>
            </div>
            <div className="gr-fact">
              <dt>Guests</dt>
              <dd>{partyText(stay)}</dd>
            </div>
            <div className="gr-fact">
              <dt>Free</dt>
              <dd className={room.availableQuantity > 0 ? 'gr-free' : undefined}>{freeText(room.availableQuantity)}</dd>
            </div>
          </dl>
          <p className="gr-notice">Guests book this on RoomScanner</p>
        </div>
      </div>
    </>
  );
}

/** Every photo, the cover first and largest. On phones they stand in one row to swipe through. */
function Photos({ room }: { room: GuestRoom }) {
  const phone = useMediaQuery('(max-width: 767px)');
  if (room.images.length === 0) return <div className="gr-photos gr-photos--none">No photos yet</div>;
  return (
    // Safari lets the keyboard scroll the row only if the row can take focus. From 768px it is a grid that never scrolls.
    <ul className="gr-photos" aria-label="Photos" tabIndex={phone && room.images.length > 1 ? 0 : undefined}>
      {room.images.map((url, i) => (
        <li key={i} className="gr-photo">
          <img src={url} alt={`${room.name}, photo ${i + 1} of ${room.images.length}`} />
        </li>
      ))}
    </ul>
  );
}
