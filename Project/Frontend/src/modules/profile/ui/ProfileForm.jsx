// UI for the account/contact fields. All state and rules come from the
// ProfileEditor (headless) passed in, so the same editor can drive another layout.
import { TextField } from '../../../shared/ui/TextField';
import { SelectField } from '../../../shared/ui/SelectField';
import { ChoiceChips } from '../../../shared/ui/ChoiceChips';

import { PROVIDER_CATEGORIES } from '../types';

export function ProfileForm({ editor }) {
  const { values, errors, profile, countries, canEdit, setField, changesCountry, isSaving, isSso } = editor;
  if (!values || !profile) return null;
  const lock = (f) => !canEdit(f) || isSaving;

  return (
    <div className="pp-form">
      <div className="pp-form__grid">
        <TextField
          label="Company name"
          value={values.companyName}
          onChange={(v) => setField('companyName', v)}
          error={errors.companyName}
          readOnly={lock('companyName')}
          autoComplete="organization"
        />
        <TextField
          label="Email"
          type="email"
          value={profile.email}
          readOnly
          description={
            isSso
              ? `Comes from your ${profile.ssoProvider?.toLowerCase() ?? 'SSO'} sign-in.`
              : 'Used to sign in. It cannot be changed here.'
          }
        />
        <TextField
          label="Phone"
          type="tel"
          inputMode="tel"
          value={values.phone}
          onChange={(v) => setField('phone', v)}
          error={errors.phone}
          readOnly={lock('phone')}
          autoComplete="tel"
        />
        <SelectField
          label="Country of residence"
          value={values.countryOfResidence}
          onChange={(v) => setField('countryOfResidence', v)}
          options={countries.map((c) => ({ value: c.code, label: c.name }))}
          error={errors.countryOfResidence}
          readOnly={lock('countryOfResidence')}
          description={
            changesCountry
              ? 'Saving moves your account data to the region for this country. It takes a few seconds and you stay signed in.'
              : null
          }
        />
        <TextField
          label="Address"
          value={values.addressLine}
          onChange={(v) => setField('addressLine', v)}
          error={errors.addressLine}
          readOnly={lock('addressLine')}
          autoComplete="street-address"
        />
        <TextField
          label="City"
          value={values.city}
          onChange={(v) => setField('city', v)}
          error={errors.city}
          readOnly={lock('city')}
          autoComplete="address-level2"
        />
      </div>

      <ChoiceChips
        className="pp-form__category"
        label="Type of property"
        options={PROVIDER_CATEGORIES}
        value={values.category}
        onChange={(v) => setField('category', v)}
        disabled={lock('category')}
      />
    </div>
  );
}
