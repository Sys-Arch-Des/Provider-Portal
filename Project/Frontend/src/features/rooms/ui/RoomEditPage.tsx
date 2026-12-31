// Edit a room (SRS 2.4, Figma "2.4 Edit a room" and "M · 2.4 Edit a room").
// Desktop: the form on the left, photos and facilities on the right. Phone: one column, as in the mobile frame.
// Save room replaces the details (PUT /api/v1/rooms/{roomId}, M2-65) and returns to the property's rooms. When someone
// else changed them meanwhile, nothing is saved and the page offers the latest version (see useUpdateRoom).
// Photos are separate: each one is uploaded or removed at once (POST/DELETE /api/v1/rooms/{roomId}/images).
// "Open for booking" (bookable) is not in the Figma frame; it is the switch of Add a room.
// Archive asks for confirmation (Figma "2.4 Archive a room"), then archives the room and returns to the property's rooms.
// It is refused while the room has active bookings (PP-ROOM-S04, M2-66); the page then says why.
import { useEffect, useRef, useState, type FormEvent } from 'react';
import { Link, useLocation, useNavigate, useParams } from 'react-router';
import { Button } from '../../../components/common/Button';
import { ConfirmDialog } from '../../../components/common/ConfirmDialog';
import { Chip } from '../../../components/common/Chip';
import { SelectField } from '../../../components/common/SelectField';
import { Switch } from '../../../components/common/Switch';
import { TextField } from '../../../components/common/TextField';
import { useConfirmDialog } from '../../../components/headless/useConfirmDialog';
import { formatMoney, minorDigitsOf, parseMinorUnits, toAmountText } from '../../../utils/money';
import { AMENITIES, ROOM_TYPE_LABELS, type RoomType, type RoomView } from '../types';
import { useArchiveRoom } from '../hooks/useArchiveRoom';
import { useRoom } from '../hooks/useRoom';
import { useRoomPhotos } from '../hooks/useRoomPhotos';
import { useUpdateRoom, type RoomField } from '../hooks/useUpdateRoom';
import { RoomNotFound } from './RoomNotFound';
import { RoomPhotos } from './RoomPhotos';
import { priceLimitError } from './roomText';
import '../../../components/common/ui.css';
import './room-edit.css';

const FORM_ID = 're-room-form';
// The limits of Room Service.
const MAX_NAME = 200;
const MAX_DESCRIPTION = 5000;

const WHOLE_NUMBER = /^[1-9]\d*$/;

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
  if (state.status === 'not-found') {
    return <RoomNotFound>We can’t find a room at this address. It may have been archived.</RoomNotFound>;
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
  return <EditForm key={state.room.roomId} room={state.room} onReload={state.retry} />;
}

function EditForm({ room, onReload }: { room: RoomView; onReload: () => void }) {
  const navigate = useNavigate();
  const location = useLocation();
  // Set by Add a room when the room was saved but some of its photos were not.
  const notice = (location.state as { notice?: string } | null)?.notice;
  const dialog = useConfirmDialog();
  const photos = useRoomPhotos(room);
  const updating = useUpdateRoom(room);
  const saving = updating.status === 'saving';
  const archiving = useArchiveRoom(room.roomId);
  const busyArchiving = archiving.status === 'archiving';
  const backTo = `/rooms?property=${encodeURIComponent(room.branchId)}`;
  // Archiving takes seconds, and the provider may open another page meanwhile. The answer must not take them away from it.
  const open = useRef(false);
  useEffect(() => {
    open.current = true;
    return () => { open.current = false; };
  }, []);
  const [name, setName] = useState(room.name);
  const [roomType, setRoomType] = useState<RoomType>(room.roomType);
  const [maxGuests, setMaxGuests] = useState(String(room.maxGuests));
  const [quantity, setQuantity] = useState(String(room.quantity));
  const [price, setPrice] = useState(() => toAmountText(room.pricePerNight));
  const [from, setFrom] = useState(room.availableFrom ?? '');
  const [until, setUntil] = useState(room.availableUntil ?? '');
  const [bookable, setBookable] = useState(room.bookable);
  const [description, setDescription] = useState(room.description);
  const [amenities, setAmenities] = useState<string[]>(room.amenities);

  const { currency } = room.pricePerNight;
  const digits = minorDigitsOf(currency);
  const priceMinor = parseMinorUnits(price, digits);

  const problems: Partial<Record<RoomField, string>> = {
    name: name.trim() === ''
      ? 'Enter a room name.'
      : name.trim().length > MAX_NAME ? `Use at most ${MAX_NAME} characters.` : undefined,
    maxGuests: WHOLE_NUMBER.test(maxGuests) ? undefined : 'Enter at least 1 guest.',
    quantity: WHOLE_NUMBER.test(quantity) ? undefined : 'Enter at least 1 room.',
    pricePerNightMinor: priceMinor !== null
      ? priceLimitError(priceMinor, currency)
      : digits === 0 ? 'Enter a whole amount above 0.' : `Enter an amount above 0, with at most ${digits} decimals.`,
    availableUntil: from && until && until < from ? 'The end date is before the start date.' : undefined,
    description: description.trim().length > MAX_DESCRIPTION ? `Use at most ${MAX_DESCRIPTION} characters.` : undefined,
  };
  const invalid = Object.values(problems).some(Boolean);
  // What Room Service refused stays at its field until the next save.
  const refused = updating.status === 'error' ? updating.fieldErrors : {};
  const errorOf = (field: RoomField) => problems[field] ?? refused[field];

  async function onSubmit(e: FormEvent) {
    e.preventDefault();
    if (invalid || priceMinor === null || saving || busyArchiving || photos.busy) return;
    const saved = await updating.save({
      name: name.trim(),
      description: description.trim() || undefined,
      roomType,
      maxGuests: Number(maxGuests),
      quantity: Number(quantity),
      pricePerNightMinor: priceMinor,
      availableFrom: from || undefined,
      availableUntil: until || undefined,
      bookable,
      amenities,
    });
    if (saved) navigate(backTo);
  }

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
    if (answer.confirmed && await archiving.archive() && open.current) navigate(backTo);
  }

  const toggleAmenity = (code: string, on: boolean) =>
    setAmenities((current) => (on ? [...current, code] : current.filter((c) => c !== code)));

  return (
    <main className="re-page">
      <Link className="re-back" to={backTo}>‹ Rooms</Link>

      <header className="re-head">
        <div className="re-head__title">
          <h1 className="re-title">{room.name}</h1>
          <p className="re-sub">{room.quantity} rooms · last changed {formatDay(room.updatedAt)}</p>
        </div>
        <div className="re-actions">
          <Button variant="secondary" className="re-archive" onClick={onArchive} busy={busyArchiving}
            disabled={saving || photos.busy}>Archive room</Button>
          <Button variant="secondary" onClick={() => navigate(backTo)}>Cancel</Button>
          <Button variant="primary" type="submit" form={FORM_ID} busy={saving}
            disabled={invalid || busyArchiving || photos.busy}>
            Save room
          </Button>
        </div>
      </header>

      {notice && <p className="re-notice" role="alert">{notice}</p>}
      {archiving.status === 'error' && <p className="re-notice" role="alert">{archiving.message}</p>}
      {updating.status === 'error' && <p className="re-notice" role="alert">{updating.message}</p>}
      {updating.status === 'conflict' && (
        <div className="re-conflict" role="alert">
          <p className="re-conflict__text">
            Someone else changed this room while you were editing it, so your changes were not saved. Load the latest
            version to see theirs, then make your changes again.
          </p>
          <Button variant="secondary" onClick={onReload}>Load the latest version</Button>
        </div>
      )}
      <p className="re-note" role="status">
        {busyArchiving
          ? 'Checking the room’s bookings, then archiving it. This can take a few seconds.'
          : 'Photos are saved as soon as you add or remove them. A lower number of rooms or a new price does not change '
            + 'existing quotes and bookings.'}
      </p>

      <div className="re-layout">
        <form id={FORM_ID} className="re-form" onSubmit={onSubmit} noValidate>
          <div className="re-grid">
            <TextField label="Room name" value={name} onChange={setName} error={errorOf('name')} required />
            <SelectField
              label="Bed"
              options={ROOM_TYPE_OPTIONS}
              value={roomType}
              onChange={(value) => setRoomType(value as RoomType)}
              error={errorOf('roomType')}
            />
            <TextField label="Sleeps" value={maxGuests} onChange={setMaxGuests} inputMode="numeric"
              error={errorOf('maxGuests')} />
            <TextField label="How many you have" value={quantity} onChange={setQuantity} inputMode="numeric"
              description="Guests can book up to this many on the same night." error={errorOf('quantity')} />
            <TextField label="Price per night" value={price} onChange={setPrice}
              inputMode={digits === 0 ? 'numeric' : 'decimal'}
              description={priceMinor !== null
                ? `${formatMoney({ amount: priceMinor, currency })} before any promotion.`
                : `In ${currency}, before any promotion.`}
              error={errorOf('pricePerNightMinor')} />
            <div className="re-dates">
              <TextField label="Open for booking from" type="date" value={from} onChange={setFrom}
                error={errorOf('availableFrom')} />
              <TextField label="Until" type="date" value={until} onChange={setUntil}
                error={errorOf('availableUntil')} />
            </div>
            <div className="re-switch">
              <Switch checked={bookable} onChange={setBookable} aria-labelledby="re-bookable-label" />
              <p id="re-bookable-label" className="re-switch__text">Open for booking</p>
            </div>
          </div>
          <TextField label="Description" value={description} onChange={setDescription}
            description="Shown to guests under the photos." error={errorOf('description')} className="re-description" />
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
            {errorOf('amenities') && <p className="re-notice" role="alert">{errorOf('amenities')}</p>}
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
