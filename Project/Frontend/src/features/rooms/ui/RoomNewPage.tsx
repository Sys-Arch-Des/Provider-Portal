// Add a room (SRS 2.4). There is no Figma frame for it: it follows "2.4 Add a property" (layout, actions, side
// column) and uses the fields of "2.4 Edit a room". Desktop: the form on the left, facilities and a note on the
// right, actions top right. Phone: one column, actions last.
// The price is typed in the property's currency (from its city) and sent in that currency's minor units.
// Photos (as on Edit a room) stay in the browser until the room is saved, then upload one by one. If one fails,
// the room exists already, so the page opens Edit a room to add it again instead of saving a second room.
import { useState, type FormEvent } from 'react';
import { Link, useNavigate, useSearchParams } from 'react-router';
import { Button } from '../../../components/common/Button';
import { Chip } from '../../../components/common/Chip';
import { PageHeading } from '../../../components/common/PageHeading';
import { SelectField } from '../../../components/common/SelectField';
import { Switch } from '../../../components/common/Switch';
import { TextField } from '../../../components/common/TextField';
import { formatMoney, minorDigitsOf, parseMinorUnits } from '../../../utils/money';
import { useBranches } from '../hooks/useBranches';
import { useCities } from '../hooks/useCities';
import { useCreateRoom } from '../hooks/useCreateRoom';
import { usePendingPhotos } from '../hooks/useRoomPhotos';
import { AMENITIES, ROOM_TYPE_LABELS, type RoomType } from '../types';
import '../../../components/common/ui.css';
import { RoomPhotos } from './RoomPhotos';
import './add-form.css';

const FORM_ID = 'af-room-form';

const ROOM_TYPE_OPTIONS = (Object.keys(ROOM_TYPE_LABELS) as RoomType[]).map((value) => ({
  value,
  label: ROOM_TYPE_LABELS[value],
}));

// The limit of Room Service, in minor units.
const MAX_PRICE_MINOR = 10_000_000_000;

const WHOLE_NUMBER = /^[1-9]\d*$/;

export function RoomNewPage() {
  const navigate = useNavigate();
  const [params] = useSearchParams();
  const backTo = (id: string | undefined) => (id ? `/rooms?property=${encodeURIComponent(id)}` : '/rooms');
  const branches = useBranches();
  const cities = useCities();
  const creating = useCreateRoom();
  const photos = usePendingPhotos();
  const [uploadingPhotos, setUploadingPhotos] = useState(false);
  const saving = creating.status === 'saving' || uploadingPhotos;

  const branchList = branches.status === 'ready' ? branches.branches : [];
  // The property comes from the Rooms tab the user was on; with one property there is nothing to choose.
  const [chosenBranch, setChosenBranch] = useState(params.get('property') ?? '');
  const branchId = branchList.some((b) => b.branchId === chosenBranch)
    ? chosenBranch
    : branchList.length === 1 ? branchList[0].branchId : '';
  const branch = branchList.find((b) => b.branchId === branchId);

  const [name, setName] = useState('');
  const [roomType, setRoomType] = useState<RoomType | ''>('');
  const [maxGuests, setMaxGuests] = useState('');
  const [quantity, setQuantity] = useState('');
  const [price, setPrice] = useState('');
  const [from, setFrom] = useState('');
  const [until, setUntil] = useState('');
  const [bookable, setBookable] = useState(true);
  const [description, setDescription] = useState('');
  const [amenities, setAmenities] = useState<string[]>([]);
  const [submitted, setSubmitted] = useState(false);

  const currency = branch && cities.status === 'ready'
    ? cities.cities.find((c) => c.cityCode === branch.cityCode)?.currency
    : undefined;
  const digits = currency ? minorDigitsOf(currency) : 0;
  const priceMinor = currency ? parseMinorUnits(price, digits) : null;

  const errors = {
    branch: branch ? undefined : 'Choose a property.',
    name: name.trim() === '' ? 'Enter a room name.' : undefined,
    roomType: roomType ? undefined : 'Choose a bed.',
    maxGuests: WHOLE_NUMBER.test(maxGuests) ? undefined : 'Enter at least 1 guest.',
    quantity: WHOLE_NUMBER.test(quantity) ? undefined : 'Enter at least 1 room.',
    price: priceMinor !== null
      ? currency && priceMinor > MAX_PRICE_MINOR
        ? `Enter at most ${formatMoney({ amount: MAX_PRICE_MINOR, currency })}.`
        : undefined
      : digits === 0 ? 'Enter a whole amount above 0.' : `Enter an amount above 0, with at most ${digits} decimals.`,
    dates: from && until && until < from ? 'The end date is before the start date.' : undefined,
  };
  const invalid = Object.values(errors).some(Boolean) || !currency;
  const shown = (error: string | undefined) => (submitted ? error : undefined);

  const toggleAmenity = (code: string, on: boolean) =>
    setAmenities((current) => (on ? [...current, code] : current.filter((c) => c !== code)));

  async function onSubmit(e: FormEvent) {
    e.preventDefault();
    setSubmitted(true);
    if (invalid || !branch || !roomType || priceMinor === null || saving) return;
    const created = await creating.save(branch.branchId, {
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
    if (!created) return;
    if (photos.count === 0) {
      navigate(backTo(created.branchId));
      return;
    }
    setUploadingPhotos(true);
    const failed = await photos.uploadTo(created.roomId);
    setUploadingPhotos(false);
    if (failed === 0) {
      navigate(backTo(created.branchId));
      return;
    }
    const which = failed === photos.count ? 'its photos' : `${failed} of its ${photos.count} photos`;
    navigate(`/rooms/${encodeURIComponent(created.roomId)}/edit`, {
      state: { notice: `The room was added, but ${which} could not be uploaded. Add them again here.` },
    });
  }

  const priceHint = (() => {
    if (cities.status === 'error') return undefined;
    if (!branch) return 'Choose a property first: the price is in its currency.';
    if (!currency) return 'Loading the currency…';
    if (priceMinor !== null) return `${formatMoney({ amount: priceMinor, currency })} before any promotion.`;
    return `In ${currency}, before any promotion.`;
  })();

  return (
    <section className="ui-page af-page">
      <Link className="af-back" to={backTo(branch?.branchId)}>‹ Rooms</Link>

      <div className="af-head">
        <PageHeading title="Add a room" lede="A room is one kind of room in a property. Set how many of them you have." />
      </div>

      <div className="af-actions">
        <Button variant="secondary" onClick={() => navigate(backTo(branch?.branchId))}>Cancel</Button>
        <Button variant="primary" type="submit" form={FORM_ID} busy={saving}>
          Save room
        </Button>
      </div>

      <form id={FORM_ID} className="af-form" onSubmit={onSubmit} noValidate>
        {creating.status === 'error' && <p className="af-error" role="alert">{creating.message}</p>}
        {uploadingPhotos && <p className="af-after" role="status">Room saved. Uploading its photos…</p>}
        <div className="af-grid">
          <div className="af-retry">
            <SelectField
              label="Property"
              options={branchList.map((b) => ({ value: b.branchId, label: `${b.name}, ${b.cityName}` }))}
              placeholder={branches.status === 'loading' ? 'Loading properties…' : 'Choose a property'}
              value={branchId}
              onChange={setChosenBranch}
              disabled={branches.status !== 'ready'}
              error={branches.status === 'error' ? 'Your properties could not be loaded.' : shown(errors.branch)}
              required
            />
            {branches.status === 'error' && <Button variant="link" onClick={branches.retry}>Try again</Button>}
          </div>
          <TextField label="Room name" value={name} onChange={setName} error={shown(errors.name)} required />
          <SelectField
            label="Bed"
            options={ROOM_TYPE_OPTIONS}
            placeholder="Choose a bed"
            value={roomType}
            onChange={(value) => setRoomType(value as RoomType)}
            error={shown(errors.roomType)}
            required
          />
          <TextField label="Sleeps" value={maxGuests} onChange={setMaxGuests} inputMode="numeric"
            description="Guests in one room." error={shown(errors.maxGuests)} required />
          <TextField label="How many you have" value={quantity} onChange={setQuantity} inputMode="numeric"
            description="Guests can book up to this many on the same night." error={shown(errors.quantity)} required />
          <div className="af-retry">
            <TextField label="Price per night" value={price} onChange={setPrice}
              inputMode={digits === 0 ? 'numeric' : 'decimal'} disabled={!currency && cities.status !== 'error'}
              description={priceHint}
              error={cities.status === 'error' ? 'The currency could not be loaded.' : shown(errors.price)} required />
            {cities.status === 'error' && <Button variant="link" onClick={cities.retry}>Try again</Button>}
          </div>
          <div className="af-pair">
            <TextField label="Open for booking from" type="date" value={from} onChange={setFrom}
              description="Empty: from today." />
            <TextField label="Until" type="date" value={until} onChange={setUntil}
              description="Empty: no end." error={errors.dates} />
          </div>
          <div className="af-switch">
            <Switch checked={bookable} onChange={setBookable} aria-labelledby="af-bookable-label" />
            <p id="af-bookable-label" className="af-switch__text">Open for booking</p>
          </div>
          <TextField label="Description" value={description} onChange={setDescription}
            description="Shown to guests under the photos." className="af-wide" />
        </div>
      </form>

      <aside className="af-side">
        <RoomPhotos {...photos} onRemove={photos.remove} labelClassName="af-label" />
        <section aria-labelledby="af-facilities-label">
          <h2 id="af-facilities-label" className="af-label">Facilities</h2>
          <div className="af-chips">
            {AMENITIES.map((a) => (
              <Chip key={a.code} selected={amenities.includes(a.code)} onToggle={(on) => toggleAmenity(a.code, on)}>
                {a.label}
              </Chip>
            ))}
          </div>
        </section>
        <div className="af-note">
          <h2 className="af-note__title">When guests see this room</h2>
          <p className="af-note__text">
            While it is open for booking and today is between its dates. The price is in the currency of the
            property’s city.
          </p>
        </div>
      </aside>
    </section>
  );
}
