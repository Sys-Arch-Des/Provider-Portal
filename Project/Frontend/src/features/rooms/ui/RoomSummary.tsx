// Photos and facilities of one room. Photos are added on the edit page, so "+ Add" links there. The facilities
// only show what the room has; clicking the room in the list opens its edit page.
import { Link } from 'react-router';
import { Chip } from '../../../components/common/Chip';
import { AMENITIES, type RoomView } from '../types';
import { editPath, sortedImages } from './roomText';

export function RoomSummary({ room }: { room: RoomView }) {
  const edit = editPath(room);
  return (
    <aside className="rm-summary" aria-label={`${room.name} summary`}>
      <h2 className="rm-summary__title">{room.name}</h2>
      <div className="rm-summary__photos">
        {sortedImages(room).map((image) => (
          <span key={image.sortOrder} className="rm-photo">
            <img src={image.thumbUrl} alt={image.altText ?? ''} />
          </span>
        ))}
        <Link className="rm-summary__add" to={edit} aria-label={`Add a photo to ${room.name}`}>
          + Add
        </Link>
      </div>
      <p className="rm-summary__hint">The first photo is the one guests see in search.</p>
      <h3 className="rm-summary__label">Facilities</h3>
      <ul className="rm-summary__facilities">
        {AMENITIES.map(({ code, label }) => (
          <li key={code}>
            <Chip selected={room.amenities.includes(code)}>
              {label}
            </Chip>
          </li>
        ))}
      </ul>
    </aside>
  );
}
