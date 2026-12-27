// Deleted rooms of one property. Read-only: an archived room can be viewed but not changed (PP-ROOM-S04).
// "View details" opens the room as it was when archived.
import { useId } from 'react';
import { Link } from 'react-router';
import { formatMoney } from '../../../utils/money';
import { ROOM_TYPE_LABELS, type ArchivedRoomView } from '../types';
import { formatDate } from './roomText';

export function ArchivedRooms({ rooms }: { rooms: ArchivedRoomView[] | null }) {
  const titleId = useId();
  return (
    <section className="rm-archive" aria-labelledby={titleId}>
      <h2 id={titleId} className="rm-archive__title">
        Archived rooms
      </h2>
      {!rooms && <p className="rm-archive__note">Archived rooms are not available right now.</p>}
      {rooms?.length === 0 && <p className="rm-archive__note">No archived rooms in this property.</p>}
      {rooms && rooms.length > 0 && (
        <ul className="rm-archive__rows">
          {rooms.map((room) => (
            <li key={room.roomId}>
              <span className="rm-archive__name">{room.name}</span>
              <span className="rm-archive__note">
                {ROOM_TYPE_LABELS[room.roomType]} · {formatMoney(room.pricePerNight)} per night · archived{' '}
                {formatDate(room.archivedAt)}
              </span>
              <Link className="ui-btn ui-btn--secondary rm-archive__view" to={`/rooms/archived/${encodeURIComponent(room.roomId)}`}
                aria-label={`View details of ${room.name}`}>
                View details
              </Link>
            </li>
          ))}
        </ul>
      )}
    </section>
  );
}
