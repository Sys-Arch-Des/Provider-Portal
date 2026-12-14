# Frontend skeleton: Property profile (SRS 2.3)

**Stack:** React 19 + TypeScript (`strict: true`) + Vite, tested with Vitest + Testing Library + jsdom.
Plain CSS (no Tailwind or UI kit), no router or global store yet.

**Node:** use Node **20.19+ or 22.12+**. Vite 8 and parts of the toolchain warn on older versions
(`EBADENGINE`). `jsdom` is pinned to 26 because jsdom 27 does not start on Node < 20.19.

## Scripts

Run them from `Project/Frontend/`, after running `npm install`.

| Script | What it does |
|---|---|
| `npm run dev` | Vite dev server with HMR |
| `npm run build` | `tsc --noEmit`, then `vite build` into `dist/`; a type error fails the build |
| `npm run typecheck` | `tsc --noEmit` only |
| `npm test` | `vitest run`, runs all `src/**/*.test.{ts,tsx}` once |
| `npm run test:watch` | Vitest in watch mode |
| `npm run lint` | ESLint (typescript-eslint, react-hooks, react-refresh) |
| `npm run preview` | Serve the built `dist/` |

Tests sit next to the code they test (`useChoiceGroup.test.tsx` beside `useChoiceGroup.ts`).
Shared test setup is in `src/test/setup.ts`, and the Vitest settings are under `test` in `vite.config.ts`.

## Folder map (M2-03)

```
src/
  main.tsx  App.tsx
  components/
    common/                 # FE-M01 reusable styled components, built on components/headless
      Button.tsx  TextField.tsx  SelectField.tsx  ChoiceChips.tsx  PortalHeader.tsx  ui.css
    headless/               # FE-U01 common headless: behaviour + ARIA, no markup
      useTextField.ts       #   label/input/error ids and aria wiring
      useChoiceGroup.ts     #   radiogroup with roving tabindex + arrow keys (+ .test.tsx)
      useFilePicker.ts      #   hidden file input, type/size checks, open()
  features/
    profile/                # SRS 2.3
      types.ts              # API shapes (ProfileView, ProfilePatchRequest, ...) and constants
      services/             # FE-L04: profileApi.ts (ProfileApi interface + HTTP), profileApi.mock.ts, ProfileApiContext.tsx
      headless/             # FE-U01 business headless: state + actions shared by several UI pieces
        useProfileEditor.ts #   load, validate, dirty, save (If-Match + Idempotency-Key), discard, error mapping
        useLogoUpload.ts    #   PP-PROFILE-M01, built on components/headless/useFilePicker
      hooks/                # FE-L03 data hooks for one card each
        useGuestPreview.ts  #   "How guests see you", updates live from unsaved edits
        usePartnerSharing.ts
      ui/                   # FE-L02 presentation only
        PropertyProfilePage.tsx  ProfileForm.tsx  LogoUploader.tsx  GuestPreviewCard.tsx  PartnerSharingCard.tsx  profile.css
      index.ts              # public surface of the feature: import from here, not from inner files
  services/
    http/httpClient.ts      # FE-S03 shared REST helper: get/post/put/patch/delete, token, HttpError
  stores/                   # FE-L05 global state; empty for now (profile needs none)
  test/setup.ts             # Vitest setup (Testing Library cleanup)
```

Import rules (from the 2.5/2.6 design doc, not lint-enforced yet): `ui/` may import `hooks/`, `headless/`
and `components/common/`; only `hooks/` and `headless/` may import `services/` and `stores/`;
`services/` imports only `services/http/httpClient`.

A new feature (e.g. `features/room/` for SRS 2.4) follows the same `ui / hooks / headless / services / types.ts / index.ts` split.

## Mounting it

```tsx
import { ProfileApiProvider, PropertyProfilePage, createMockProfileApi, createHttpProfileApi } from './features/profile';
import { HttpClient } from './services/http/httpClient';
import { PortalHeader } from './components/common/PortalHeader';

const useMock = import.meta.env.VITE_USE_MOCK !== 'false';
const http = new HttpClient({ baseUrl: import.meta.env.VITE_API_URL ?? '', getAccessToken: () => sessionStorage.getItem('accessToken') });
const profileApi = useMock ? createMockProfileApi() : createHttpProfileApi(http);

export default function App() {
  return (
    <ProfileApiProvider api={profileApi}>
      <PortalHeader active="Profile" propertyName="Lotus Riverside Hotel" />
      <PropertyProfilePage links={{ passwordAndSignIn: '/account/password', manageSharing: '/sharing' }} onSignOut={() => {}} />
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
| FE-U01 headless: 2+ common elements | `components/headless`: `useTextField`, `useChoiceGroup`, `useFilePicker` → TextField/SelectField, ChoiceChips, logo picker |
| FE-U01 headless: 2+ business components sharing templates/actions | `features/profile/headless`: `useProfileEditor` drives both `ProfileForm` and `GuestPreviewCard` (shared profile state); `useLogoUpload` reuses the upload action from `useFilePicker` |
| FE-U02 / FE-L01–L05 | UI files have no fetch; hooks call services; services use `HttpClient`; `stores/` is empty, contexts only inject the API |

## Guesses to confirm

* `GET /api/v1/providers/me/guest-preview` and `GET /api/v1/providers/me/partner-sharing` are not in the design's endpoint table. The preview card needs rating, review count, amenities and "from" price from somewhere.
* Mock shard map: VN → s1, TH → s2, others → s3 (design §3.1 uses "country A/B"). Mock logs `migrated acc_… s1 -> s3` in the console.
* Phone is one input ("+84 905 123 456"), split into `phoneCountryCode` + `phoneNumber` using the country list; under 13 digits after the code (PP-REG-M03).
* Save/Discard are disabled until something changes (the design shows them enabled).

## Trying the error paths with the mock

In the dev app the mock is on `window.profileApi`, so you can run these from the browser console.

```ts
const api = createMockProfileApi();
api.failNextSave('MIGRATION_TEMPORARILY_UNAVAILABLE'); // or 'ACCOUNT_MIGRATING'
api.simulateConcurrentEdit();                         // next save gets 409
// phone +84 900 000 000 is "taken" -> 409 PHONE_ALREADY_USED on the phone field
```
