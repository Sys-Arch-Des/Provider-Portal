// The room rows with price and the next nights. Each row links to the room's edit page.
import { Link } from 'react-router';
import { formatMoney } from '../../../utils/money';
import { ROOM_TYPE_LABELS, type NightStatus, type Occupancy, type RoomView } from '../types';
import { coverOf, editPath, formatNight, plural, tonightText } from './roomText';

const NIGHT_LABELS: Record<NightStatus, string> = { BOOKED: 'Booked', NEW_REQUEST: 'New request', FREE: 'Free' };
const NIGHT_STATUSES = Object.keys(NIGHT_LABELS) as NightStatus[];

const nightClass = (status: NightStatus) => `rm-night rm-night--${status.toLowerCase()}`;

function Nights({ nights }: { nights: NightStatus[] | undefined }) {
  if (!nights) return <span className="rm-row__no-nights">Bookings not available yet</span>;
  const counts = NIGHT_STATUSES.map((s) => `${NIGHT_LABELS[s]}: ${nights.filter((n) => n === s).length}`).join(', ');
  return (
    <span className="rm-nights" role="img" aria-label={`Next ${nights.length} nights. ${counts}`}>
      {nights.map((status, i) => (
        <span key={i} className={nightClass(status)} />
      ))}
    </span>
  );
}

export interface RoomListProps {
  rooms: RoomView[];
  occupancy: Occupancy | null;
  /** Called when a row is pointed at or focused. */
  onPreview: (roomId: string) => void;
}

export function RoomList({ rooms, occupancy, onPreview }: RoomListProps) {
  return (
    <div className="rm-list">
      <div className="rm-list__head" aria-hidden="true">
        <span className="rm-list__head-room">Room</span>
        <span className="rm-list__head-price">Per night</span>
        <span>{occupancy ? `Next 14 nights, from ${formatNight(occupancy.from)}` : 'Next 14 nights'}</span>
      </div>
      <ul className="rm-list__rows">
        {rooms.map((room) => {
          const cover = coverOf(room);
          const tonight = occupancy?.tonightByRoom[room.roomId];
          return (
            <li key={room.roomId}>
              <Link
                className="rm-row"
                to={editPath(room)}
                onPointerEnter={() => onPreview(room.roomId)}
                onFocus={() => onPreview(room.roomId)}
              >
                <span className="rm-row__photo rm-photo">
                  {cover ? <img src={cover.thumbUrl} alt="" /> : <span aria-hidden="true">Photo</span>}
                </span>
                <span className="rm-row__about">
                  <span className="rm-row__name">{room.name}</span>
                  <span className="rm-row__meta">
                    {ROOM_TYPE_LABELS[room.roomType]} · sleeps {room.maxGuests} · {plural(room.quantity, 'room', 'rooms')}
                    {/* Phones show this instead of the night strip. */}
                    {tonight && <span className="rm-phone-only"> · {tonightText(tonight)}</span>}
                  </span>
                </span>
                <span className="rm-row__price">
                  {formatMoney(room.pricePerNight)}
                  <span className="rm-phone-only"> per night</span>
                </span>
                <Nights nights={occupancy?.nightsByRoom[room.roomId]} />
              </Link>
            </li>
          );
        })}
      </ul>
      {occupancy && (
        <ul className="rm-legend" aria-label="Colours of the nights">
          {NIGHT_STATUSES.map((status) => (
            <li key={status}>
              <span className={nightClass(status)} />
              {NIGHT_LABELS[status]}
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}
