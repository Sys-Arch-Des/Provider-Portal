# Frontend skeleton: Property profile (SRS 2.3) + Rooms (SRS 2.4)

Copy `src/` into your `Frontend/` folder. Nothing here touches files you already have, except
that you may need to merge `ui.css` variables with your own theme.

**Assumptions** (tell me if any are wrong): React 18/19 + TypeScript + Vite, plain CSS (no Tailwind or
UI kit), no router or global store yet. Checked with `tsc --strict` and a Vite build on React 19.

## Layout

```
src/
  headless/                 # headless common UI (FE-U01): behaviour + ARIA, no markup
    useTextField.ts         #   label/input/error ids and aria wiring
    useChoiceGroup.ts       #   radiogroup with roving tabindex + arrow keys
    useFilePicker.ts        #   hidden file input, type/size checks, open()
  shared/
    http/httpClient.ts      # shared REST helper (FE-S03): get/post/put/patch/delete, token, errors
    ui/                     # reusable styled components (FE-M01), built on headless/
      Button.tsx  TextField.tsx  SelectField.tsx  ChoiceChips.tsx  PortalHeader.tsx  ui.css
  modules/
    profile/                # SRS 2.3, complete
      types.ts
      services/             # FE-L04: profileApi.ts (interface + HTTP), profileApi.mock.ts, ProfileApiContext.tsx
      hooks/                # FE-L03 headless business logic
        useProfileEditor.ts #   load, validate, dirty, save (If-Match + Idempotency-Key), discard, error mapping
        useLogoUpload.ts    #   PP-PROFILE-M01
        useGuestPreview.ts  #   "How guests see you", updates live from unsaved edits
        usePartnerSharing.ts
      ui/                   # FE-L02 presentation only
        PropertyProfilePage.tsx  ProfileForm.tsx  LogoUploader.tsx  GuestPreviewCard.tsx  PartnerSharingCard.tsx  profile.css
      index.ts
    room/                   # SRS 2.4, skeleton (working list + archive, TODOs for forms)
      types.ts
      services/             # roomApi.ts (all design §4.3 endpoints), roomApi.mock.ts, RoomApiContext.tsx
      hooks/                # useBranches, useRoomList, useRoomEditor, useRoomImages
      ui/                   # RoomsPage.tsx, RoomCard.tsx, room.css
      index.ts
```

## Mounting it

```tsx
import { ProfileApiProvider, PropertyProfilePage, createMockProfileApi, createHttpProfileApi } from './modules/profile';
import { RoomApiProvider, RoomsPage, createMockRoomApi } from './modules/room';
import { HttpClient } from './shared/http/httpClient';
import { PortalHeader } from './shared/ui/PortalHeader';

const useMock = import.meta.env.VITE_USE_MOCK !== 'false';
const http = new HttpClient({ baseUrl: import.meta.env.VITE_API_URL ?? '', getAccessToken: () => sessionStorage.getItem('accessToken') });
const profileApi = useMock ? createMockProfileApi() : createHttpProfileApi(http);

export default function App() {
  return (
    <ProfileApiProvider api={profileApi}>
      <RoomApiProvider api={createMockRoomApi()}>
        <PortalHeader active="Profile" propertyName="Lotus Riverside Hotel" />
        <PropertyProfilePage links={{ passwordAndSignIn: '/account/password', manageSharing: '/sharing' }} onSignOut={() => {}} />
      </RoomApiProvider>
    </ProfileApiProvider>
  );
}
```

## Requirement coverage (profile)

| Requirement | Where |
|---|---|
| PP-PROFILE-S01 view/edit incl. country, show saved values, SSO rule | `useProfileEditor` (values reset from the server reply), `ProfileForm`; SSO accounts get no "Password and sign-in" link and see where their email comes from |
| PP-PROFILE-M01 logo upload, resize/compress | `useLogoUpload` + `LogoUploader`; backend does the resize (256×256 WebP per design §5.2) |
| PP-PROFILE-U01 persisted, returned on next read | PATCH answer replaces local state; `If-Match` version, `409 VERSION_CONFLICT` offers Reload |
| PP-PROFILE-U02 shard migration on country change | `changesCountry` shows a hint and "Moving account…"; handles `423 ACCOUNT_MIGRATING` and `503 MIGRATION_TEMPORARILY_UNAVAILABLE` with Try again; same `Idempotency-Key` on retry |
| Email read-only (design decision) | Email is `readOnly` and never sent in the PATCH |
| FE-U01 headless: 2+ common elements | `useTextField`, `useChoiceGroup`, `useFilePicker` → TextField/SelectField, ChoiceChips, logo + room image pickers |
| FE-U01 headless: 2+ business components sharing templates/actions | `useProfileEditor` drives both `ProfileForm` and `GuestPreviewCard` (shared profile state); `useLogoUpload` and `useRoomImages` share the upload action via `useFilePicker` |
| FE-U02 / FE-L01–L05 | UI files have no fetch; hooks call services; services use `HttpClient`; no global store, contexts only inject the API |

## Guesses to confirm

* `GET /api/v1/providers/me/guest-preview` and `GET /api/v1/providers/me/partner-sharing` are not in the design's endpoint table. The preview card needs rating, review count, amenities and "from" price from somewhere.
* Mock shard map: VN → s1, TH → s2, others → s3 (design §3.1 uses "country A/B"). Mock logs `migrated acc_… s1 -> s3` in the console.
* Phone is one input ("+84 905 123 456"), split into `phoneCountryCode` + `phoneNumber` using the country list; under 13 digits after the code (PP-REG-M03).
* Save/Discard are disabled until something changes (the design shows them enabled).

## Trying the error paths with the mock

```ts
const api = createMockProfileApi();
api.failNextSave('MIGRATION_TEMPORARILY_UNAVAILABLE'); // or 'ACCOUNT_MIGRATING'
api.simulateConcurrentEdit();                         // next save gets 409
// phone +84 900 000 000 is "taken" -> 409 PHONE_ALREADY_USED on the phone field
```
