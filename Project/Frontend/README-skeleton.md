# Frontend skeleton: Property profile (SRS 2.3)

**Stack:** React 19 + TypeScript (`strict: true`) + Vite + React Router 7, tested with Vitest + Testing Library + jsdom.
Plain CSS with design tokens in `src/styles/tokens.css` (no Tailwind or UI kit). No global store yet.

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
| `npm run lint` | ESLint (typescript-eslint, react-hooks, react-refresh) plus the layer import rules below |
| `npm run preview` | Serve the built `dist/` |

Tests sit next to the code they test (`useChoiceGroup.test.tsx` beside `useChoiceGroup.ts`).
Shared test setup is in `src/test/setup.ts`, and the Vitest settings are under `test` in `vite.config.ts`.

## Configuration

Set these in `.env.local` for `npm run dev`, or as Docker build args. They are read once in `src/config/env.ts`.

| Variable | Default | Meaning |
|---|---|---|
| `VITE_USE_MOCK_API` | `true` | `false` calls the backend instead of the in-browser mocks |
| `VITE_API_BASE_URL` | empty (same origin) | Prefix for REST calls, e.g. `http://localhost:8080` for the gateway |

## Signing in while developing

Every portal page needs a sign-in. The session is only kept in memory, so reloading the page signs you out.

- **Sample data** (default): press "Fill in the demo account" on `/sign-in`.
- **Real services** (`VITE_USE_MOCK_API=false`): set `ACCOUNT_REGISTRATION_KEY`, `ACCOUNT_ACCESS_TOKEN_KEY` and
  `ACCOUNT_REFRESH_TOKEN_KEY` in `Project/Infra/.env`, then register and activate an account. Registration answers `503`
  while the first is blank, and sign-in while one of the other two is.
- **Development Gateway** (`docker-compose.dev.yml`): the web app still asks for a sign-in, but the Gateway checks no token.
  The pages show the data of `DEV_PROVIDER_ID`, not of the account that signed in.

## Routes

Every page except the signed-out ones (`/register`, `/activate`, `/sign-in`, `/sign-in/google`) renders inside `app/AppLayout.tsx`: the header (burger menu on phones), the page, and the phone
tab bar (Figma 63:149). Routes are in `app/routes.tsx`; the header and tab bar items are in `app/navigation.ts`.

| Path | Page | Feature |
|---|---|---|
| `/` | redirects to `/bookings` | |
| `/bookings` | `BookingsPage` (placeholder) | 2.6 Booking |
| `/guest-view` | `GuestViewPage` (search as a guest, `features/search`) | 2.5 Search |
| `/guest-view/rooms/:roomId` | `GuestRoomPage` (one room as guests see it) | 2.5 Search |
| `/rooms` | `RoomsPage` (placeholder) | 2.4 Rooms |
| `/search` | `SearchPage` (redirects to `/guest-view`) | 2.5 Search |
| `/reviews` | `ReviewsPage` (placeholder) | 2.7 Ratings |
| `/promotions` | `PromotionsPage` (placeholder) | 2.8 Discounts |
| `/events` | `EventsPage` (placeholder) | 2.10 Regional events |
| `/profile` | `ProfilePage` → `features/profile` | 2.3 Profile |
| `/register`, `/activate`, `/sign-in`, `/sign-in/google` | `features/account`, in their own `AccountLayout` without the portal header | 2.1 Registration, 2.2 Sign in |
| `/more` | `MorePage`: phone list of the pages not in the tab bar | |
| anything else | `NotFoundPage` | |

Account Service sends the browser to `/sign-in/google` after Google, with a one-time code or an error behind the `#`. With sample data, that
page lists the possible answers instead of opening Google. To use the real one, set `VITE_USE_MOCK_API=false` and follow "Google sign-in" in
the Account Service README. The callback address there must be on the address the web app is opened with.

To build a feature page, replace its placeholder in `src/pages/` with the feature's page component
(as `ProfilePage` does) and add child routes such as `bookings/:bookingId` in `app/routes.tsx`.

## Folder map (M2-03)

```
src/
  main.tsx                  # mounts app/App
  app/                      # app shell: App (router), AppProviders (feature APIs), AppLayout, routes, navigation
  config/env.ts             # VITE_* settings (outside the layers)
  pages/                    # one page per route; composes features, holds no logic
  utils/money.ts            # Money type, formatMoney (shared formatters)
  styles/tokens.css         # design tokens; loaded first in main.tsx
  components/
    common/                 # FE-M01 reusable styled components, built on components/headless
      Button.tsx  TextField.tsx  SelectField.tsx  ChoiceChips.tsx  ui.css
      PortalHeader.tsx      #   header nav + phone burger menu; active link from the route
      MobileTabBar.tsx      #   phone tab bar
      PageHeading.tsx       #   page title, and PagePlaceholder for pages not built yet
      ConfirmDialog.tsx     #   confirm dialog (+ .test.tsx), renders useConfirmDialog
      Toast.tsx             #   ToastProvider (in app/AppProviders) + useToast() (+ .test.tsx)
    headless/               # FE-U01 common headless: behaviour + ARIA, no markup
      useTextField.ts       #   label/input/error ids and aria wiring
      useChoiceGroup.ts     #   radiogroup with roving tabindex + arrow keys (+ .test.tsx)
      useFilePicker.ts      #   hidden file input, type/size checks, open()
      useConfirmDialog.ts   #   open/close, focus trap, optional reason, returns a promise (+ .test.tsx)
      useToastQueue.ts      #   toast ids, auto-dismiss timers, max shown at once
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
  test/setup.ts             # Vitest setup (Testing Library cleanup, scrollTo stub)
```

## Confirm dialog and toasts (M2-16)

Shared by "End a promotion" (2.8), cancel booking (2.6) and archive room (2.4):

```tsx
import { useConfirmDialog } from '../components/headless/useConfirmDialog';
import { ConfirmDialog } from '../components/common/ConfirmDialog';
import { useToast } from '../components/common/Toast';

const dialog = useConfirmDialog();
const toast = useToast();

async function onEnd() {
  const result = await dialog.confirm({
    title: 'End this promotion?',
    message: 'Rooms lose the discount for new quotes. Quotes already made keep it.',
    confirmLabel: 'End promotion',
    tone: 'danger',                                  // alertdialog + danger button
    reason: { label: 'Reason', required: false },    // optional text box; comes back trimmed as result.reason
  });
  if (!result.confirmed) return;
  await endPromotion(result.reason);
  toast.show({ message: 'Promotion ended', tone: 'ok' });
}

return <><button onClick={onEnd}>End</button><ConfirmDialog dialog={dialog} /></>;
```

- Focus moves to the reason box, or to Cancel; Tab stays inside; Escape, Cancel or a click on the backdrop resolve `{ confirmed: false }`; focus returns to the button that opened it.
- `reason: { label, required, hint }`: a required box shows "(required)" in red, the hint sits under it (Figma 2.6 Cancel booking). Extra content, such as the "When" chips of 2.8 End a promotion, goes in as children: `<ConfirmDialog dialog={dialog}>…</ConfirmDialog>`.
- `toast.show({ message, tone: 'info' | 'ok' | 'danger', durationMs, action })`: closes after 5 s; `durationMs: 0` keeps it and adds an "OK" link; at most 3 at once. A danger toast is announced as an alert.
- Styles follow Figma "Style E/Dialog" (4:72) and "Style E/Toast" (4:69): `components/common/ui.css` (`.ui-dialog*`, `.ui-toast*`).

Import rules (2.5/2.6 design doc §5), enforced by `no-restricted-imports` in `eslint.config.js`, test files included:

| Files | May not import |
|---|---|
| `features/*/ui/**` | `services/`, `stores/`: go through `hooks/` or `headless/` |
| `components/common/**` | `services/`, `stores/`, `features/`, `pages/`, `app/` |
| `features/*/services/**`, `services/**` | `ui/`, `hooks/`, `headless/`, `stores/`, `components/`, `pages/`, `app/` |

A new feature (e.g. `features/room/` for SRS 2.4) follows the same `ui / hooks / headless / services / types.ts / index.ts` split.
Its API is created in `app/AppProviders.tsx`, mock or HTTP depending on `VITE_USE_MOCK_API`.

## Docker

`Dockerfile` builds the bundle with Node 24 and serves it with Nginx (`nginx/default.conf.template`):

```bash
docker build -t provider-portal/web .                               # mocks on
docker build --build-arg VITE_USE_MOCK_API=false -t provider-portal/web .   # real backend
docker run -p 3000:80 -e API_UPSTREAM=http://host.docker.internal:8080 provider-portal/web
```

- **SPA fallback:** any path that isn't a file gets `index.html`, so `/bookings` can be opened or reloaded directly.
- **API:** `/api/*` is proxied to `API_UPSTREAM` (default `http://gateway:8080`, the gateway in `Project/Infra`), so the app calls the same origin.
- **Caching:** `/assets/*` (hashed) is cached for a year; `index.html` is never cached.
- **Health:** `GET /healthz` returns `ok`; the image's `HEALTHCHECK` uses it.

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

* `GET /api/v1/providers/me/partner-sharing` is not in the design's endpoint table. The preview card reads its rating and review count from `GET /api/v1/ratings/summary`, and its price, photo and facilities from the provider's rooms (#346).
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
