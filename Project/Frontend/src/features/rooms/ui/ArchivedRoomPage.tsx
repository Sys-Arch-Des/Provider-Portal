// One archived room, read-only (SRS 2.4, PP-ROOM-S04): the room as it was when it was archived. It cannot be
// changed or restored, so there are no actions. No Figma frame: it uses the layout of "2.4 Edit a room".
import { Link, useParams } from 'react-router';
import { Button } from '../../../components/common/Button';
import { Chip } from '../../../components/common/Chip';
import { formatMoney } from '../../../utils/money';
import { useArchivedRoom } from '../hooks/useArchivedRoom';
import { AMENITIES, ROOM_TYPE_LABELS, type ArchivedRoomDetail } from '../types';
import { RoomNotFound } from './RoomNotFound';
import { formatDate, plural, sortedImages } from './roomText';
import '../../../components/common/ui.css';
import './room-edit.css';

export function ArchivedRoomPage() {
  const { roomId = '' } = useParams();
  const state = useArchivedRoom(roomId);

  if (state.status === 'loading') {
    return <main className="re-page"><p className="re-message">Loading the archived room…</p></main>;
  }
  if (state.status === 'not-found') {
    return <RoomNotFound>We can’t find an archived room at this address.</RoomNotFound>;
  }
  if (state.status === 'error') {
    return (
      <main className="re-page">
        <Link className="re-back" to="/rooms">‹ Rooms</Link>
        <p className="re-message" role="alert">This archived room could not be loaded.</p>
        <Button onClick={state.retry}>Try again</Button>
      </main>
    );
  }
  return <Details detail={state.detail} />;
}

function Details({ detail }: { detail: ArchivedRoomDetail }) {
  const { room } = detail;
  const facilities = AMENITIES.filter((a) => room.amenities.includes(a.code));
  const images = sortedImages(room);

  return (
    <main className="re-page">
      <Link className="re-back" to={`/rooms?property=${encodeURIComponent(room.branchId)}`}>‹ Rooms</Link>

      <header className="re-head">
        <div className="re-head__title">
          <h1 className="re-title">{room.name}</h1>
          <p className="re-sub">Archived {formatDate(detail.archivedAt)} · {detail.reason}</p>
        </div>
      </header>

      <p className="re-note" role="note">
        Archived rooms can’t be changed or restored. This is the room as it was when it was archived.
      </p>

      <div className="re-layout">
        <dl className="re-details">
          <div><dt>Bed</dt><dd>{ROOM_TYPE_LABELS[room.roomType]}</dd></div>
          <div><dt>Sleeps</dt><dd>{plural(room.maxGuests, 'guest', 'guests')}</dd></div>
          <div><dt>How many you had</dt><dd>{plural(room.quantity, 'room', 'rooms')}</dd></div>
          <div><dt>Price per night</dt><dd>{formatMoney(room.pricePerNight)}</dd></div>
          <div><dt>Open for booking</dt><dd>{openText(room.bookable, room.availableFrom, room.availableUntil)}</dd></div>
          <div className="re-details__wide"><dt>Description</dt><dd>{room.description || 'No description.'}</dd></div>
        </dl>

        <aside className="re-side">
          <section aria-labelledby="ar-photos-label">
            <h2 id="ar-photos-label" className="re-label">Photos</h2>
            {images.length === 0 ? (
              <p className="re-hint">No photos.</p>
            ) : (
              <ul className="re-photos">
                {images.map((image) => (
                  <li key={image.sortOrder} className="re-photo">
                    <img src={image.thumbUrl} alt={image.altText ?? ''} />
                  </li>
                ))}
              </ul>
            )}
          </section>

          <section aria-labelledby="ar-facilities-label">
            <h2 id="ar-facilities-label" className="re-label">Facilities</h2>
            {facilities.length === 0 ? (
              <p className="re-hint">No facilities.</p>
            ) : (
              <div className="re-chips">
                {facilities.map((a) => <Chip key={a.code} selected>{a.label}</Chip>)}
              </div>
            )}
          </section>
        </aside>
      </div>
    </main>
  );
}

function openText(bookable: boolean, from: string | null, until: string | null): string {
  if (!bookable) return 'Closed';
  if (!from && !until) return 'Always';
  const day = (iso: string) => new Date(`${iso}T00:00:00`).toLocaleDateString('en-GB', { day: 'numeric', month: 'short', year: 'numeric' });
  if (from && until) return `${day(from)} – ${day(until)}`;
  if (from) return `From ${day(from)}`;
  return `Until ${day(until ?? '')}`;
}
