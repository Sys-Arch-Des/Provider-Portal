// Add a property (SRS 2.4, Figma "2.4 Add a property" and "M · 2.4 Add a property").
// Desktop: the form on the left, where-you-can-add note on the right, actions top right. Phone: one column, with
// the actions under the note. The city comes from GET /api/v1/cities, and the country follows from the city.
import { useState, type FormEvent } from 'react';
import { Link, useNavigate } from 'react-router';
import { Button } from '../../../components/common/Button';
import { PageHeading } from '../../../components/common/PageHeading';
import { SelectField } from '../../../components/common/SelectField';
import { TextField } from '../../../components/common/TextField';
import { useCities } from '../hooks/useCities';
import { useCreateBranch } from '../hooks/useCreateBranch';
import '../../../components/common/ui.css';
import './add-form.css';

const FORM_ID = 'af-form';

const COUNTRY_NAMES: Record<string, string> = { VN: 'Vietnam', US: 'United States' };

export function PropertyNewPage() {
  const navigate = useNavigate();
  const cities = useCities();
  const creating = useCreateBranch();

  const [name, setName] = useState('');
  const [street, setStreet] = useState('');
  const [district, setDistrict] = useState('');
  const [cityCode, setCityCode] = useState('');
  // Errors show once the user has tried to save, not while they are still typing the first time.
  const [submitted, setSubmitted] = useState(false);

  const cityList = cities.status === 'ready' ? cities.cities : [];
  const city = cityList.find((c) => c.cityCode === cityCode);
  const country = city ? COUNTRY_NAMES[city.countryCode] ?? city.countryCode : '';

  const errors = {
    name: name.trim() === '' ? 'Enter the property name.' : undefined,
    street: street.trim() === '' ? 'Enter the street.' : undefined,
    city: city ? undefined : 'Choose a city.',
  };
  const invalid = Object.values(errors).some(Boolean);
  const shown = (error: string | undefined) => (submitted ? error : undefined);

  async function onSubmit(e: FormEvent) {
    e.preventDefault();
    setSubmitted(true);
    if (invalid || creating.status === 'saving') return;
    const created = await creating.save({
      name: name.trim(),
      addressLine: street.trim(),
      district: district.trim() || undefined,
      cityCode,
    });
    // Open the new property's tab on Rooms, where its rooms are added.
    if (created) navigate(`/rooms?property=${encodeURIComponent(created.branchId)}`);
  }

  return (
    <section className="ui-page af-page">
      <Link className="af-back" to="/rooms">‹ Rooms</Link>

      <div className="af-head">
        <PageHeading title="Add a property" lede="A property is one address. Add its rooms after you save." />
      </div>

      <div className="af-actions">
        <Button variant="secondary" onClick={() => navigate('/rooms')}>Cancel</Button>
        <Button variant="primary" type="submit" form={FORM_ID} busy={creating.status === 'saving'}>
          Save property
        </Button>
      </div>

      <form id={FORM_ID} className="af-form" onSubmit={onSubmit} noValidate>
        {creating.status === 'error' && <p className="af-error" role="alert">{creating.message}</p>}
        <div className="af-grid">
          <TextField label="Property name" value={name} onChange={setName} error={shown(errors.name)}
            autoComplete="organization" required />
          <TextField label="Street" value={street} onChange={setStreet} error={shown(errors.street)}
            autoComplete="address-line1" required />
          <TextField label="District" value={district} onChange={setDistrict} autoComplete="address-level3" />
          <div className="af-retry">
            <SelectField
              label="City"
              options={cityList.map((c) => ({ value: c.cityCode, label: c.name }))}
              placeholder={cities.status === 'loading' ? 'Loading cities…' : 'Choose a city'}
              value={cityCode}
              onChange={setCityCode}
              disabled={cities.status !== 'ready'}
              error={cities.status === 'error' ? 'The cities could not be loaded.' : shown(errors.city)}
              required
            />
            {cities.status === 'error' && (
              <Button variant="link" onClick={cities.retry}>Try again</Button>
            )}
          </div>
          <TextField label="Country" value={country} readOnly description={city ? undefined : 'Set by the city.'} />
        </div>
      </form>

      <aside className="af-side">
        <div className="af-note af-note--text-on-phone">
          <h2 className="af-note__title">Where you can add properties</h2>
          <p className="af-note__text">
            RoomScanner lists places in the countries of our region. A city outside them can’t be saved.
          </p>
        </div>
        <p className="af-after">
          After saving, add room types to this property. Guests see it once it has at least one room open for booking.
        </p>
      </aside>
    </section>
  );
}
