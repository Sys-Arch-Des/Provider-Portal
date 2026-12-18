// Edit a room (SRS 2.4, Figma "2.4 Edit a room" and "M · 2.4 Edit a room").
// Desktop: the form on the left, photos and facilities on the right. Phone: one column, as in the mobile frame.
// The form is shown and checked here; saving and archiving need Room Service endpoints that do not exist yet
// (PUT /api/v1/rooms/{roomId} and an archive call), so those buttons stay disabled and say why.
import { useState } from 'react';
import { Link, useNavigate, useParams } from 'react-router';
import { Button } from '../../../components/common/Button';
import { Chip } from '../../../components/common/Chip';
import { Select } from '../../../components/common/Select';
import { TextField } from '../../../components/common/TextField';
import { formatMoney } from '../../../utils/money';
import { AMENITIES, ROOM_TYPE_LABELS, type RoomType, type RoomView } from '../types';
import { useRoom } from '../hooks/useRoom';
import '../../../components/common/ui.css';
import './room-edit.css';

const ROOM_TYPE_OPTIONS = (Object.keys(ROOM_TYPE_LABELS) as RoomType[]).map((value) => ({
  value,
  label: ROOM_TYPE_LABELS[value],
}));

export function RoomEditPage() {
  const { roomId = '' } = useParams();
  const state = useRoom(roomId);

  if (state.status === 'loading') {
    return <main className="re-page"><p className="re-message">Loading the room…</p></main>;
  }
  if (state.status === 'error') {
    return (
      <main className="re-page">
        <Link className="re-back" to="/rooms">‹ Rooms</Link>
        <p className="re-message" role="alert">This room could not be loaded.</p>
        <Button onClick={state.retry}>Try again</Button>
      </main>
    );
  }
  // Keyed by room so a different room starts from its own values.
  return <EditForm key={state.room.roomId} room={state.room} />;
}

function EditForm({ room }: { room: RoomView }) {
  const navigate = useNavigate();
  const [name, setName] = useState(room.name);
  const [roomType, setRoomType] = useState<RoomType>(room.roomType);
  const [maxGuests, setMaxGuests] = useState(String(room.maxGuests));
  const [quantity, setQuantity] = useState(String(room.quantity));
  const [price, setPrice] = useState(String(room.pricePerNight.amount));
  const [from, setFrom] = useState(room.availableFrom ?? '');
  const [until, setUntil] = useState(room.availableUntil ?? '');
  const [description, setDescription] = useState(room.description);
  const [amenities, setAmenities] = useState<string[]>(room.amenities);

  const priceAmount = Number(price);
  const priceError = price !== '' && (!Number.isInteger(priceAmount) || priceAmount <= 0)
    ? 'Enter a whole number of dong.'
    : undefined;
  const guestsError = !/^[1-9]\d*$/.test(maxGuests) ? 'Enter at least 1 guest.' : undefined;
  const quantityError = !/^[1-9]\d*$/.test(quantity) ? 'Enter at least 1 room.' : undefined;
  const nameError = name.trim() === '' ? 'Enter a room name.' : undefined;
  const datesError = from && until && until < from ? 'The end date is before the start date.' : undefined;
  const invalid = Boolean(priceError || guestsError || quantityError || nameError || datesError);

  const toggleAmenity = (code: string, on: boolean) =>
    setAmenities((current) => (on ? [...current, code] : current.filter((c) => c !== code)));

  return (
    <main className="re-page">
      <Link className="re-back" to="/rooms">‹ Rooms</Link>

      <header className="re-head">
        <div className="re-head__title">
          <h1 className="re-title">{room.name}</h1>
          <p className="re-sub">{room.quantity} rooms · last changed {formatDay(room.updatedAt)}</p>
        </div>
        <div className="re-actions">
          <Button variant="danger" disabled title="Archiving needs a Room Service endpoint (not built yet)">
            Archive room
          </Button>
          <Button variant="secondary" onClick={() => navigate('/rooms')}>Cancel</Button>
          <Button variant="primary" disabled={invalid} title="Saving needs a Room Service endpoint (not built yet)">
            Save room
          </Button>
        </div>
      </header>

      <p className="re-note" role="status">
        Saving and archiving are not connected yet: Room Service has no update or archive endpoint.
      </p>

      <div className="re-layout">
        <form className="re-form" onSubmit={(e) => e.preventDefault()} noValidate>
          <div className="re-grid">
            <TextField label="Room name" value={name} onChange={setName} error={nameError} required />
            <Select<RoomType>
              aria-label="Bed"
              options={ROOM_TYPE_OPTIONS}
              value={roomType}
              onChange={setRoomType}
              className="re-select"
            />
            <TextField label="Sleeps" value={maxGuests} onChange={setMaxGuests} inputMode="numeric"
              error={guestsError} />
            <TextField label="How many you have" value={quantity} onChange={setQuantity} inputMode="numeric"
              description="Guests can book up to this many on the same night." error={quantityError} />
            <TextField label="Price per night" value={price} onChange={setPrice} inputMode="numeric"
              description={priceAmount > 0 && !priceError ? `${formatMoney({ amount: priceAmount, currency: 'VND' })} before any promotion.` : 'Before any promotion.'}
              error={priceError} />
            <div className="re-dates">
              <TextField label="Open for booking from" type="date" value={from} onChange={setFrom} />
              <TextField label="Until" type="date" value={until} onChange={setUntil} error={datesError} />
            </div>
          </div>
          <TextField label="Description" value={description} onChange={setDescription}
            description="Shown to guests under the photos." className="re-description" />
        </form>

        <aside className="re-side">
          <section aria-labelledby="re-photos-label">
            <h2 id="re-photos-label" className="re-label">Photos</h2>
            <ul className="re-photos">
              {room.images.map((image) => (
                <li key={image.sortOrder} className="re-photo">
                  <img src={image.thumbUrl} alt={image.altText ?? ''} />
                </li>
              ))}
              <li className="re-photo re-photo--add" aria-disabled="true">+ Add</li>
            </ul>
            <p className="re-hint">JPG or PNG, at least 1600 px wide. The first photo shows in search.</p>
          </section>

          <section aria-labelledby="re-facilities-label">
            <h2 id="re-facilities-label" className="re-label">Facilities</h2>
            <div className="re-chips">
              {AMENITIES.map((a) => (
                <Chip key={a.code} selected={amenities.includes(a.code)}
                  onToggle={(on) => toggleAmenity(a.code, on)}>
                  {a.label}
                </Chip>
              ))}
            </div>
          </section>
        </aside>
      </div>
    </main>
  );
}

function formatDay(iso: string): string {
  return new Date(iso).toLocaleDateString('en-GB', { day: 'numeric', month: 'short' });
}
