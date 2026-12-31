// The search card and the filters of Guest view. The stay is a draft until Search is pressed or a filter changes: a
// filter works at once, with the values in the form.
import { useId } from 'react';
import { Button } from '../../../components/common/Button';
import { Chip } from '../../../components/common/Chip';
import { TextField } from '../../../components/common/TextField';
import { PROVIDER_CATEGORIES } from '../../profile';
import { AMENITIES, type CityView } from '../../rooms';
import { MAX_GUESTS, MAX_KEYWORD, addDays, withGuests } from '../criteria';
import type { StayDraft } from '../hooks/useStayDraft';
import type { Filters, Stay } from '../types';
import { CriterionMenu } from './CriterionMenu';
import { datesText, guestsText } from './searchText';

export interface SearchFormProps {
  draft: StayDraft;
  cities: readonly CityView[];
  filters: Filters;
  onSearch: (stay: Stay) => void;
  onFilters: (filters: Filters) => void;
}

export function SearchForm({ draft, cities, filters, onSearch, onFilters }: SearchFormProps) {
  const cityId = useId();
  const keywordId = useId();
  const { stay, errors, setStay } = draft;

  const submit = () => {
    draft.showErrors();
    if (draft.ready) onSearch(draft.ready);
  };

  // A check-out that no longer fits moves to the day after check-in.
  const setCheckIn = (checkIn: string) =>
    setStay((s) => ({ ...s, checkIn, checkOut: checkIn && s.checkOut <= checkIn ? addDays(checkIn, 1) : s.checkOut }));

  return (
    <form
      className="gv-form"
      role="search"
      noValidate
      onSubmit={(e) => {
        e.preventDefault();
        submit();
      }}
    >
      <div className="gv-hero">
        <div className="gv-card">
          <h1 className="gv-card__title">Guest view</h1>
          <p className="gv-card__lede">This is what guests see when they search</p>
          <div className="gv-card__row">
            <div className="gv-crit gv-crit--field">
              <div className="gv-crit__box">
                <label className="gv-crit__label" htmlFor={cityId}>
                  Where
                </label>
                <select
                  id={cityId}
                  className="gv-crit__value gv-crit__control"
                  value={stay.city}
                  aria-invalid={errors.city ? true : undefined}
                  aria-describedby={errors.city ? `${cityId}-error` : undefined}
                  onChange={(e) => setStay((s) => ({ ...s, city: e.target.value }))}
                >
                  <option value="" disabled>
                    Choose a place
                  </option>
                  {cities.map((c) => (
                    <option key={c.cityCode} value={c.cityCode}>
                      {c.name}
                    </option>
                  ))}
                </select>
              </div>
              {errors.city && (
                <p className="ui-field__error gv-crit__error" id={`${cityId}-error`} role="alert">
                  {errors.city}
                </p>
              )}
            </div>
            <CriterionMenu label="Dates" value={datesText(stay)} error={errors.dates}>
              <TextField label="Check-in" type="date" value={stay.checkIn} onChange={setCheckIn} />
              <TextField label="Check-out" type="date" value={stay.checkOut} onChange={(checkOut) => setStay((s) => ({ ...s, checkOut }))} />
            </CriterionMenu>
            <CriterionMenu label="Guests" value={guestsText(stay)} className="gv-crit--guests">
              <Stepper label="Adults" value={stay.adults} min={1} max={MAX_GUESTS - stay.children} onChange={(adults) => setStay((s) => withGuests(s, { adults }))} />
              <Stepper label="Children" value={stay.children} min={0} max={MAX_GUESTS - stay.adults} onChange={(children) => setStay((s) => withGuests(s, { children }))} />
              <Stepper label="Rooms" value={stay.rooms} min={1} max={stay.adults + stay.children} onChange={(rooms) => setStay((s) => withGuests(s, { rooms }))} />
            </CriterionMenu>
            <div className="gv-crit gv-crit--field gv-crit--keyword">
              <div className="gv-crit__box">
                <label className="gv-crit__label" htmlFor={keywordId}>
                  Name or keyword
                </label>
                <input
                  id={keywordId}
                  className="gv-crit__value gv-crit__control"
                  type="search"
                  maxLength={MAX_KEYWORD}
                  placeholder="Any property"
                  autoComplete="off"
                  value={stay.q}
                  onChange={(e) => setStay((s) => ({ ...s, q: e.target.value }))}
                />
              </div>
            </div>
            <Button type="submit" variant="primary" className="gv-submit">
              Search
            </Button>
          </div>
        </div>
      </div>
      <div className="gv-filters">
        <ChipRow
          label="Property type"
          options={PROVIDER_CATEGORIES.map((c) => ({ code: c.value, label: c.label }))}
          chosen={filters.categories}
          onChange={(categories) => onFilters({ ...filters, categories })}
        />
        <ChipRow label="Services" options={AMENITIES} chosen={filters.amenities} onChange={(amenities) => onFilters({ ...filters, amenities })} />
      </div>
    </form>
  );
}

function ChipRow<C extends string>({ label, options, chosen, onChange }: {
  label: string;
  options: readonly { code: C; label: string }[];
  chosen: readonly C[];
  onChange: (chosen: C[]) => void;
}) {
  return (
    <div className="gv-filters__row" role="group" aria-label={label}>
      {options.map(({ code, label: text }) => (
        <Chip key={code} selected={chosen.includes(code)} onToggle={(on) => onChange(on ? [...chosen, code] : chosen.filter((c) => c !== code))}>
          {text}
        </Chip>
      ))}
    </div>
  );
}

/** A number with minus and plus, so it can never be empty or out of range. */
function Stepper({ label, value, min, max, onChange }: { label: string; value: number; min: number; max: number; onChange: (value: number) => void }) {
  // aria-disabled instead of disabled, so focus stays on the button that reached the limit.
  const step = (by: number, name: string, sign: string) => {
    const blocked = by < 0 ? value <= min : value >= max;
    return (
      <Button className="gv-step__button" aria-label={name} aria-disabled={blocked || undefined} onClick={() => !blocked && onChange(value + by)}>
        {sign}
      </Button>
    );
  };
  return (
    <div className="gv-step" role="group" aria-label={label}>
      <span className="gv-step__label">{label}</span>
      {step(-1, `Fewer ${label.toLowerCase()}`, '−')}
      <output className="gv-step__value">{value}</output>
      {step(1, `More ${label.toLowerCase()}`, '+')}
    </div>
  );
}
