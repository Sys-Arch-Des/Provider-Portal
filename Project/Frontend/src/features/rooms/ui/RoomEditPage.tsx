// Edit a room (SRS 2.4, Figma "2.4 Edit a room" and "M · 2.4 Edit a room").
// Desktop: the form on the left, photos and facilities on the right. Phone: one column, as in the mobile frame.
// The form is shown and checked here; saving needs PUT /api/v1/rooms/{roomId}, which Room Service does not have yet.
// Photos are the exception: each one is uploaded or removed at once (POST/DELETE /api/v1/rooms/{roomId}/images).
// Archive asks for confirmation (Figma "2.4 Archive a room"), then says it is waiting for Booking Service: Room may
// only archive after Booking confirms the room has no active bookings (PP-ROOM-S04), and Booking has no such check yet.
import { useState } from 'react';
import { Link, useLocation, useNavigate, useParams } from 'react-router';
import { Button } from '../../../components/common/Button';
import { ConfirmDialog } from '../../../components/common/ConfirmDialog';
import { Chip } from '../../../components/common/Chip';
import { SelectField } from '../../../components/common/SelectField';
import { TextField } from '../../../components/common/TextField';
import { useConfirmDialog } from '../../../components/headless/useConfirmDialog';
import { formatMoney } from '../../../utils/money';
import { AMENITIES, ROOM_TYPE_LABELS, type RoomType, type RoomView } from '../types';
import { useRoom } from '../hooks/useRoom';
import { useRoomPhotos } from '../hooks/useRoomPhotos';
import { RoomPhotos } from './RoomPhotos';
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
  const location = useLocation();
  // Set by Add a room when the room was saved but some of its photos were not.
  const notice = (location.state as { notice?: string } | null)?.notice;
  const dialog = useConfirmDialog();
  const photos = useRoomPhotos(room);
  const [archiveWaiting, setArchiveWaiting] = useState(false);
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

  async function onArchive() {
    const answer = await dialog.confirm({
      title: `Archive ${room.name}?`,
      message:
        'Guests won’t find it any more and it leaves your room list. Past bookings keep its name, price and photos. '
        + 'You’ll find it under Archived rooms.',
      confirmLabel: 'Archive room',
      cancelLabel: 'Keep room',
      tone: 'danger',
    });
    if (answer.confirmed) setArchiveWaiting(true);
  }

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
          <Button variant="secondary" className="re-archive" onClick={onArchive}>Archive room</Button>
          <Button variant="secondary" onClick={() => navigate('/rooms')}>Cancel</Button>
          <Button variant="primary" disabled={invalid} title="Saving needs a Room Service endpoint (not built yet)">
            Save room
          </Button>
        </div>
      </header>

      {notice && <p className="re-notice" role="alert">{notice}</p>}
      <p className="re-note" role="status">
        {archiveWaiting
          ? 'The room was not archived: archiving is waiting for Booking Service, which must first confirm the room '
            + 'has no active bookings.'
          : 'Photos are saved as soon as you add or remove them. Saving the other fields is not connected yet: '
            + 'Room Service has no update endpoint.'}
      </p>

      <div className="re-layout">
        <form className="re-form" onSubmit={(e) => e.preventDefault()} noValidate>
          <div className="re-grid">
            <TextField label="Room name" value={name} onChange={setName} error={nameError} required />
            <SelectField
              label="Bed"
              options={ROOM_TYPE_OPTIONS}
              value={roomType}
              onChange={(value) => setRoomType(value as RoomType)}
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
          <RoomPhotos {...photos} onRemove={photos.remove} labelClassName="re-label" />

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
      <ConfirmDialog dialog={dialog} />
    </main>
  );
}

function formatDay(iso: string): string {
  return new Date(iso).toLocaleDateString('en-GB', { day: 'numeric', month: 'short' });
}
