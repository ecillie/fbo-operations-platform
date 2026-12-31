# FBO Manager frontend

The MVP frontend is an authenticated React and TypeScript single-page application for airport operations. What exists today is the scaffold (#52), the app shell (#53), the API client (#54), sign-in and the session (#55), airport settings (#56), and the visit and parking screens (#57): the toolchain, the source boundaries, the navigation shell with eleven sections, Visits among them and eight of them placeholders, the pages of the Visits and Parking sections, the airport settings screen under Administration, the shared primitives, the generated API types and typed client, the server-state defaults, the sign-in screen, capability gating, sign-out, tests, and CI. The rest of this guide is the design that later issues build.

The HTTP contract, idempotency, and dashboard polling are in the [API contract](../docs/api-contract.md). The session, CSRF, capability, and browser-storage rules are in [security](../docs/security.md). Frontend test layers are in [testing](../docs/testing.md).

## Quick start

You need Node.js 24; the install fails on any other major version. [`.node-version`](.node-version) holds the version CI uses. With Homebrew, which does not put `node@24` on your `PATH`:

```bash
brew install node@24
export PATH="$(brew --prefix node@24)/bin:$PATH"
```

pnpm needs no separate install: Corepack, which ships with Node 24, runs the version that `packageManager` in [`package.json`](package.json) pins, and may ask before it downloads it. From `frontend/`:

```bash
corepack enable pnpm
pnpm install --frozen-lockfile
pnpm dev
```

Open `http://localhost:5173`. The port is fixed, because the backend's default allowed origin names it. Another process on 5173 may not stop `pnpm dev`, so check the port if the page is not this app.

`pnpm dev` starts the frontend only. The app reads the session before it shows any page, so [start the backend](../README.md#start-the-backend) as well; without it the app shows "FBO Manager is unavailable". The development server forwards `/api`, `/auth`, and the sign-in callback path `/login/oauth2` to `http://127.0.0.1:8080`, so the browser stays on the app's origin through sign-in. To sign in locally, follow the [backend walkthrough](../backend/README.md#sign-in).

No environment file is needed. To change the backend address, set `FBO_DEV_API_TARGET` as shown in [`.env.example`](.env.example). Every `VITE_` variable is compiled into the public bundle, so each must be declared in [`build/env.ts`](build/env.ts) and on `ImportMetaEnv` in [`src/vite-env.d.ts`](src/vite-env.d.ts). `dev`, `build` and the tests fail on a variable that `build/env.ts` does not declare, and type-checking fails when `src/` reads one that `ImportMetaEnv` does not. None are declared today.

## Commands

Run these from `frontend/`:

| Command | Does |
| --- | --- |
| `pnpm dev` | Starts the development server on port 5173 |
| `pnpm build` | Type-checks, then builds the static assets into `dist/` |
| `pnpm preview` | Serves the built `dist/` locally |
| `pnpm typecheck` | Type-checks in strict mode |
| `pnpm lint` | Runs ESLint, including the import boundaries; warnings fail |
| `pnpm format` | Rewrites files with Prettier |
| `pnpm format:check` | Fails on unformatted files |
| `pnpm test` | Runs the Vitest tests once |
| `pnpm coverage` | Runs the tests with a coverage report, and fails below 80% line or 75% branch coverage |
| `pnpm e2e` | Runs the [browser tests](#browser-tests). **Deletes the local development database** |
| `pnpm verify` | Runs `pnpm coverage`, then `pnpm e2e` only if it passed. **Deletes the local development database** |
| `pnpm demo:data` | Fills the running local app with [demo data](#demo-data) |
| `pnpm api:generate` | Regenerates the API types from the contract |

After a frozen-lockfile install, CI regenerates the API types and fails if they differ from the committed ones (the drift check), then runs `typecheck`, `lint`, `format:check`, `coverage` and `build`. A separate workflow runs `pnpm e2e`; see [CI and release promotion](../docs/ci-promotion.md).

## Technology

The frontend is a client-rendered SPA built into static assets that talks to the backend over JSON. There is no server-side rendering, no React Server Components, and no frontend application server.

| Concern | Selection |
| --- | --- |
| Build runtime and package manager | Node.js 24 LTS; pnpm 12 pinned through `packageManager`, with `pnpm-lock.yaml` committed |
| UI and language | React 19.3; TypeScript 6.0 in strict mode (not 7, which the lint tooling does not accept) |
| Build tool | Vite 8.4 in client SPA mode |
| Routing | React Router 8 Data Mode, browser-history routing, lazy feature route modules |
| Server state | TanStack Query 5 |
| Forms | React Hook Form plus Zod |
| Components and grids | Material UI 9 with Emotion; MUI X Data Grid Community (MIT features only), planned and not installed |
| API client | `openapi-typescript` generated types plus `openapi-fetch` |
| Lint and format | ESLint with `eslint-plugin-boundaries`; Prettier |
| Tests | Vitest with axe-core, Testing Library, user-event; MSW fakes the API in tests; Playwright with axe for the browser tests, on Chromium only |

Material UI with Emotion, the Geist fonts, user-event, axe-core (run from Vitest), React Hook Form, Zod, TanStack Query, `openapi-typescript`, and `openapi-fetch` are installed. MUI X Data Grid arrives with the first issue that needs it. MSW fakes the API in tests (see [Faking the API in tests](#faking-the-api-in-tests)), and Playwright runs the [browser tests](#browser-tests). [`package.json`](package.json) has the exact versions.

Production dependencies are exact-pinned and CI installs from a frozen lockfile. Supported browsers are Chrome 117+, Edge 121+, Firefox 121+, and Safari 17+ (macOS and iOS); there is no legacy or non-module browser support. The browser tests run Chromium only.

## Source boundaries

Code is grouped into `app/` (bootstrap, providers, router, layouts), `api/` (the generated contract types, typed client, and server-state defaults), `features/`, and `shared/` (domain-neutral UI, formatting, validation, and test utilities). The feature directories are `ramp-operations`, `aircraft-customers`, `parking`, `services`, `fleet-fuel`, `workforce`, `tasks`, `administration`, and `airport-settings`.

Dependencies point `app -> feature public entry points -> api client and shared`. `app/` and features import `api/` only through [`src/api/index.ts`](src/api/index.ts), which also exports the contract's schema types as `Schemas`. A feature never imports another feature, not even its public entry point; a page that needs several features lives in `app/` and composes their entry points. `api` may import `shared`, and `shared` imports only itself. `pnpm lint` enforces these directions, with one exception: the contract test helper [`src/shared/testing/contract.ts`](src/shared/testing/contract.ts) may also import local files outside `app/`, `api/`, and `features/`, so that it can read `contracts/openapi/v1.yaml`. `shared` never collects feature logic, and generated API files are never edited by hand.

Each feature owns its screens but not the rules behind them. Parking keeps no hidden occupancy flag, fleet and fuel display server-calculated balances instead of computing their own, and administration does not duplicate screens that belong to another feature.

## State ownership

| State | Owner |
| --- | --- |
| Server state (records, lists, current-state views, histories, returned capabilities) | TanStack Query; never copied into a general client store |
| URL state (selected date, record, tab, filters, sort, page) | React Router params and validated search parameters |
| Form drafts and client validation | React Hook Form with Zod; reset from the confirmed server result |
| Authentication (identity, session status, CSRF value, capabilities) | `SessionGate` in [`src/app/session`](src/app/session), with the session read held in the query cache; the session cookie is `HttpOnly` and unreadable by the SPA |
| Transient UI state | Component-local `useState` or `useReducer` |
| Theme and app chrome | Narrow React contexts |

There is no Redux, Zustand, or other global store. Browser storage may hold only non-sensitive presentation preferences, never fuel transactions, visit drafts, authorization claims, tokens, the session, or an offline write queue.

## Sign-in and session

The code is in [`src/app/session`](src/app/session). The server side of these routes is in the [API contract](../docs/api-contract.md#54-authentication-sessions-and-csrf).

### Reading the session

[`SessionGate`](src/app/session/SessionGate.tsx) wraps the router and reads `GET /api/v1/session` before any page or navigation is shown. A 401 means signed out. Any other failure of the first read, after the [read retries](#retries-offline-and-idempotency), shows "FBO Manager is unavailable" with a Retry button. A later read that fails for another reason leaves the signed-in app up.

Below the gate, [`useSession()`](src/app/session/session.ts) gives the session (never the CSRF token), the API client, `refresh`, and `signOut`. A feature cannot import `app/`, so a component in `app/` passes the client to the feature's page, which gives it to the feature's query and mutation factories. [`AirportSettingsRoute`](src/app/AirportSettingsRoute.tsx) does this for the airport settings page.

The session is read again:

- after a request other than the session read is answered with 401 or 403;
- when the window regains focus or the tab becomes visible;
- on Retry, or `refresh`.

A new read cancels one already running, so that its answer is from after the request. Nothing polls the session on a timer.

### Sign-in and the return route

A signed-out visitor to any app route is sent by [`RequireSession`](src/app/session/RequireSession.tsx) to `/sign-in-required?returnTo=<path and query>`, a screen outside the shell. Nothing goes to the identity provider until the visitor follows its Sign in link, a full-page navigation to `/auth/login` with the same `returnTo`. The backend brings the browser back to that route. [`localRoute`](src/app/session/signIn.ts) applies the backend's rule for `returnTo` and leaves out a value the backend would ignore. A signed-in worker who opens the sign-in screen goes on to `returnTo`, or to `/`.

A sign-in that fails comes back to the same screen with a reason and no `returnTo`:

| Address | Message |
| --- | --- |
| `/sign-in-required?reason=failed` | Sign-in did not succeed. Try again, or ask an administrator to check your account. |
| `/sign-in-required?reason=unavailable` | Sign-in is unavailable right now. Try again in a moment. |

Any other reason shows the plain screen.

### A lost session and a stale CSRF token

When a page that was signed in finds no session, it goes to the sign-in screen with "Your session ended. Sign in again to continue." and keeps the current route as `returnTo`. The worker's cached queries and mutations are dropped. Expired, revoked, and inactive sessions look the same. They are dropped too when the page goes straight from one signed-in worker to another.

A save refused with 403 `CSRF_TOKEN_INVALID` is not sent again. The session is read again for a new token, and then, if the worker is still signed in, a warning says "Your change was not saved. Try again."

### Capabilities

The session's capabilities decide what the app shows; the backend authorizes. A section whose read capability is missing is left out of the navigation, and its address shows the forbidden screen. Customers needs none. `/` opens the first section the worker may open. [`navigation.ts`](src/app/shell/navigation.ts) holds each section's capability.

`app/` and features check a capability with `useCan` from [`src/shared`](src/shared/capabilities/capabilities.tsx), for example to show an action:

```tsx
const can = useCan();
return can('FUEL_WRITE') && <Button>Record receipt</Button>;
```

### Sign-out

The header shows the worker's role and a Sign out button, which sends `POST /auth/logout`. A confirmed sign-out removes the session and cached data and shows a "Signed out" screen, with no `returnTo`, that warns that the identity provider may still have the worker signed in. A 401 answer counts as confirmed only when a new read also finds no session. Any other outcome leaves the worker signed in, with "Sign out did not work. You are still signed in." and a Retry button.

Component tests cover these flows against [MSW handlers](#faking-the-api-in-tests) or a stubbed session. The [browser tests](#browser-tests) cover them against a real Keycloak and API.

## API client, caching, and mutations

The airport settings page is the first feature page to call the API; the app itself calls it to read the session and to sign out. `App` sets up the query client that holds the session, and `SessionGate` creates the API client with [`createSessionApiClient`](src/app/session/session.ts). The code is in [`src/api`](src/api), and features import it from [`src/api/index.ts`](src/api/index.ts).

### Generated types

[`src/api/generated/v1.d.ts`](src/api/generated/v1.d.ts) is generated from `contracts/openapi/v1.yaml` (#24) and committed. After a contract change, run `pnpm api:generate` and commit the result; it needs no running backend. CI runs the same command and fails on any difference under `src/api/generated`. Never edit the file by hand.

### Client and session

`openapi-fetch` is the only HTTP client, and `createApiClient` configures it. Components never call `fetch` directly; features wrap typed paths in query and mutation option factories with their own query-key factories.

The session owner passes a `SessionProvider` as `createApiClient({ session })`:

- `getCsrfToken()` is read for every unsafe request (any method but `GET`, `HEAD`, `OPTIONS`, or `TRACE`) and sent as `X-CSRF-Token`. Without a token the request is not sent and fails with `csrf-token-missing`.
- `getSender()` is optional and says who is sending. It is read once for every request, when it is sent.
- `onRefused(failure, schemaPath, sender)` is the 401 and 403 reaction. It is called on every such response with the `ApiFailure`, the contract path of the request, and what `getSender` gave when the request was sent (`undefined` without one), just before the failure is thrown, and it is not awaited. The session can be another worker's by the time the refusal arrives.

A session [rotation](../docs/api-contract.md#54-authentication-sessions-and-csrf) affects both. A parallel request still holding the old cookie gets a 401, so the app reads `GET /api/v1/session` again before treating the session as lost. `createSessionApiClient` does this in `onRefused`, for 403 too; see [Sign-in and session](#sign-in-and-session).

Requests go only to the app's own origin: one whose `baseUrl` names another is not sent and fails with `foreign-origin`. A write does not follow a redirect, so a redirect answer fails as `unknown-outcome`.

Requests carry same-origin credentials and a new `X-Request-Id` on every attempt. Each has a 30-second limit, response body included; change it for the client with the `timeoutMs` option of `createApiClient`, or for one request with the `timeoutMs` of that call.

### Failures

A response outside 2xx, a lost or unreadable answer, a passed time limit, and a request the client refuses to send are thrown as an `ApiFailure`. Its `kind` says what happened, and it carries the server's error envelope when there is one. A caller that aborts its own safe request gets the abort, not a failure. An unsafe request that may have taken effect fails as `unknown-outcome`: no usable answer, or a 500, 502, 503, or 504 that the server did not mark as not retryable.

Factories take the `data` of a success with `unwrapEnvelope(result, { unsafe })`. A success without the response envelope, such as `null` or `{}`, fails as `unexpected`, or as `unknown-outcome` when `unsafe` is true.

### Retries, offline, and idempotency

- Reads retry at most twice on transient failures (network loss, which includes a timeout; 408; 429; 5xx) with capped, jittered backoff that never waits less than `Retry-After`.
- Mutations never retry automatically. A save made offline is attempted and fails at once; it is not held and sent on reconnect.
- The client sends `Idempotency-Key` only to operations the contract marks idempotent, and refuses it on any other with `idempotency-key-not-allowed`. The contract marks six, all of them visit operations: create, inbound, arrival, change of the spot, departure, and cancellation. Changing the estimates takes no key. For the six, `createIdempotentAction` makes one key for one user intent, and a user's retry of an unknown outcome sends the same action again.

### Caching

- [`src/api/queryPresets.ts`](src/api/queryPresets.ts) holds the freshness rules. `activeWorkPreset`, for the ramp board and work queues, has a 5-second stale time, polls every 10 seconds while the page is visible, and refetches on focus and reconnect. `detailPreset` is stale after 15 seconds, `referencePreset` after 5 minutes, and `historyPreset` after 1 minute; none of these three polls. Server-sent events and WebSockets are not used.
- Each signed-in worker has a query cache of their own, which `SessionGate` gives to the pages; `useQueryClient` returns it. It is dropped when another worker signs in or the session is lost, so a save that finishes afterwards writes into a cache nothing reads. A later session read that fails, or finds the same worker, keeps it.
- Mutations update the exact detail entry from the response and invalidate only the affected collections and current-state keys, never the whole cache.
- Operational writes are server-confirmed. Visit transitions, parking assignments, task and service transitions, and fuel movements never show optimistic success.

[`src/features/airport-settings`](src/features/airport-settings/index.ts) has the first pair of factories, `airportSettingsQuery`, with the keys in `airportSettingsKeys`, and `updateAirportSettingsMutation`, and the page that uses them, `AirportSettingsPage`.

## Faking the API in tests

Tests fake the API with [MSW](https://mswjs.io) handlers, not by replacing `fetch`. [`src/shared/testing/setup.ts`](src/shared/testing/setup.ts) starts a server for each test file and drops a test's handlers after it. Add the handlers a test needs with `server.use`, using the helpers in [`src/shared/testing/server.ts`](src/shared/testing/server.ts). A later handler for the same operation replaces an earlier one.

```ts
import { settingsResponse } from '../../shared/testing/airportSettings';
import { contractHandler, receivedRequests, server } from '../../shared/testing/server';

server.use(contractHandler('/api/v1/airport-settings', 'get', 200, settingsResponse));
// Render, act, and assert on the screen. receivedRequests() lists what the handlers got.
```

| Helper | Use it for |
| --- | --- |
| `contractHandler(path, method, status, body?, headers?)` | The usual case. `path` is written as in the contract, such as `/api/v1/things/{id}`. A response that does not match the contract throws at once. |
| `offContractHandler(path, method, answer)` | An answer the contract does not allow, or one the test releases later. `answer` takes the `Request` and returns a `Response` or a promise of one, which is not checked. |
| `networkFailureHandler(path, method)` | A lost connection. |
| `receivedRequests()` | Asserting on the method, URL, headers, and body text of what was sent. |

A request without a handler, or a request body that breaks the contract, fails the test. To render the app around the session gate, use `renderServedGate` or `renderServedRoutes` from [`src/app/testing/renderApp.tsx`](src/app/testing/renderApp.tsx), after a handler for `GET /api/v1/session`; [`src/shared/testing/session.ts`](src/shared/testing/session.ts) has example session data and refusals. To record the calls a client makes, give it a spy that passes through to the real `fetch`, as [`src/api/client.test.ts`](src/api/client.test.ts) does.

## Browser tests

The specs in [`e2e/`](e2e) run Playwright on Chromium against the built app and the built API: sign-in, expiry, sign-out, forbidden access, role change, revocation, airport settings, keyboard use, and axe scans with color contrast. Every one of them runs on every PR that changes the frontend, the backend, or the contract.

> **A local run of `pnpm e2e` or `pnpm verify` destroys and recreates this repository's development database**, the one of the `fbo-manager-backend` compose project. Everything in it is lost.

It needs Docker, JDK 25, Node 24 first on `PATH` (see [Quick start](#quick-start)), the installed dependencies, and Chromium, which you install once:

```bash
pnpm exec playwright install chromium
pnpm verify
```

[`e2e/stack.sh`](e2e/stack.sh) builds the API and the app, recreates the database and Keycloak containers from [`backend/compose.yaml`](../backend/compose.yaml), and serves the app on `http://localhost:5173`. It takes its settings from the environment, then `backend/.env`, or `backend/.env.example` when there is no `.env`. When another process holds the database port, set another one in `backend/.env` or in the environment:

```bash
FBO_DATABASE_PORT=5433 pnpm verify
```

The script stops without changing anything when a port it needs is in use by something else, so stop `pnpm dev` and a locally running API first. After the run the API and the preview stop, and the containers keep running. A failed browser test leaves a report in `playwright-report/`. A failed test is not retried.

## Demo data

`pnpm demo:data` fills the running local app with demo customers, a manufacturer and its models, aircraft, parking areas, spots and preferences, and visits in every status. It writes through the API, signed in as the administrator in a Chromium browser. Unlike the [browser tests](#browser-tests), it starts nothing and deletes nothing.

It needs:

- the local app running: the backend, Keycloak (the sign-in service), and the frontend's `pnpm dev`, as in [Quick start](#quick-start) and the [backend guide](../backend/README.md#start-locally);
- the local test administrator, `fbo-test-user`, [created as the first administrator](../backend/README.md#create-the-first-administrator);
- Chromium for Playwright, installed once with `pnpm exec playwright install chromium`.

Then, from `frontend/`:

```bash
pnpm demo:data
```

It goes to `http://localhost:5173`. `FBO_DEMO_URL` names another local address (`localhost`, `127.0.0.1`, or `[::1]`; any other host is refused). It has to be the same as the server's `FBO_ALLOWED_ORIGIN`, or the server refuses the first write.

It creates only what is missing and leaves everything else as it is, so it can be run again. An aircraft that already has a visit, in any status, gets no other. A visit is skipped, and the output says so, when its aircraft is not active or it needs a spot and no demo spot is free.

## Presentation rules

- Route families are `/operations`, `/visits`, `/aircraft`, `/customers`, `/parking`, `/services`, `/fleet`, `/fuel`, `/workforce`, `/tasks`, and `/administration`, with no hash routing. Shareable view state goes in validated search parameters; sensitive values and unsaved form data stay out of the URL. Route guards explain unavailable capabilities, but the backend authorizes.
- Loading, empty, filtered-empty, forbidden, stale, conflict, and error are distinct states. Background refresh keeps confirmed content visible, a conflict keeps the user's context and offers a refresh, and a missing permission is never shown as an empty list. Client-visible errors never contain SQL, tokens, stack traces, or raw response bodies.
- Accessibility targets WCAG 2.2 AA, tested with axe plus manual keyboard and screen-reader review.
- The layout is responsive at MUI's breakpoints and verified at 390, 768, and 1280 px.
- Operational times display in the configured airport IANA timezone and travel as RFC 3339 UTC instants. Date-only values stay `YYYY-MM-DD`. Quantities stay decimal strings with an explicit unit; they are never converted to JavaScript `number`, unit-converted, or clamped when out of nominal range.

## Shell, routes, and shared primitives

### Shell and routes

[`src/app/router.tsx`](src/app/router.tsx) defines the routes. [`src/app/shell/navigation.ts`](src/app/shell/navigation.ts) lists the eleven route families in menu order, and each entry becomes a route. Add a route family there. A route renders a placeholder page unless the router names something else for its path, in `sectionRoutes` or `sectionPages`. `sectionRoutes` gives `/visits` and `/parking` pages of their own, at the section's address and the addresses below it. `sectionPages` has an entry for `/administration` only: it replaces itself with `/administration/airport-settings`, the airport settings page, which needs `ADMINISTRATION_READ`.

- `/` replaces itself with the first section the worker may open, or asks a signed-out visitor to sign in with `/` as the return route. It sits outside the shell, so the shell first mounts on the destination.
- `AppShell` is the layout for every route family and for the forbidden and not-found pages (`*`). All of them need a session. `/sign-in-required` is outside the shell and brings its own `main`.
- A page's error is caught by `PageErrorPage` inside the shell, so the navigation stays usable. An error in the shell itself is caught by `RootErrorPage`, which replaces the shell and brings its own `main`. `PageErrorPage` never reads the error, so nothing from it reaches the screen.
- A missing capability shows the forbidden screen at the section's own address; `/forbidden` is also a route. See [Sign-in and session](#sign-in-and-session).
- At 1200 px and wider (MUI `lg`), navigation is a permanent 240 px sidebar. Below that, a Menu button opens it as an overlay drawer, which closes when a link is followed.
- The skip link moves focus to `main` without changing the URL.
- When the path changes, focus moves to the page's heading, or to `main` when the page has none. The first load does not move focus, so the skip link stays first. Pages take their heading from `PageHeading` or `PageLayout`.
- `PageHeading` sets the document title to `<title> - FBO Manager`.

### Shared primitives

Features and `app/` import every primitive from [`src/shared/index.ts`](src/shared/index.ts). The primitives take plain props and know nothing of the API client or the session; a page chooses one of the states below from the outcome, such as the `kind` of an `ApiFailure`.

Layout and theme:

| Export | Use it for |
| --- | --- |
| `PageLayout` | The top of each page: the heading, an optional `description`, and optional `actions`, which wrap below the title on narrow screens. |
| `PageHeading` | Only the page heading, when a page has no header area. It is the element focus moves to. |
| `StatusChip` | A short status label. `tone` (`StatusTone`: `neutral`, `info`, `success`, `warning`, `error`) reinforces the label, which carries the meaning. |
| `theme` | The dark theme: zinc palette, orange accent, and Geist fonts. Change the look here, not in components. |
| `AppTheme` | Wraps the app once, in [`App.tsx`](src/app/App.tsx), with the theme, the CSS baseline, and the fonts. |
| `useCan` | Whether the worker has a `Capability`; see [capabilities](#capabilities). `CapabilitiesProvider` supplies it, and `app/` has already set it up. |

Forms:

| Export | Use it for |
| --- | --- |
| `FormField` | A text, date, or select input with a required `id` and `label`. Its `error` text replaces the helper text and marks the field invalid. `FormFieldProps` is its props type. |
| `ErrorSummary` | The error list at the top of a form. Each `FormError` (`fieldId?`, `message`) links to its field; an entry without a `fieldId` is a problem no single field can fix. `attempt` is a counter that the form raises on each submit. The summary takes focus only when `attempt` changes, so editing a field does not pull focus to it. A summary that mounts with errors already present leaves focus where it is while `attempt` is 0, and takes focus when `attempt` is 1 or higher. Errors must arrive in the same update that raises `attempt`. It renders nothing when `errors` is empty. |

Tables and dialogs:

| Export | Use it for |
| --- | --- |
| `DataTable` | Read-only rows in MUI core `Table`, with a required `caption` above them. Columns (`DataTableColumn`: `id`, `header`, `align`, `render`) and `rowKey` come from the caller. The region takes keyboard focus so that it can scroll. It has no sorting, paging, or selection; MUI X Data Grid is planned, not installed. |
| `AppDialog` | A full-width modal with a title, a Close button, and optional `actions` in the footer. |

States:

| Export | Use it for |
| --- | --- |
| `LoadingState` | A request in progress. Its message is announced when it appears. |
| `EmptyState` | A confirmed empty result. A missing permission is not an empty list; it goes to the forbidden page. |
| `UnavailableState` | A read that failed. `onRetry` adds a Retry button, and `requestId` is shown for support. |
| `ConflictState` | A save rejected because the record changed. `onReload` offers Reload. |
| `StaleDataState` | Confirmed content that may be out of date, with `lastUpdated` text and `onRefresh`. |
| `UnknownOutcomeState` | A write whose result is unknown. Its message says to check the record; `onRetry` is optional. |
| `SavedState` | A confirmed save: the success notice "Saved". |

Pass these states messages written for people, never a raw error or response body.

Formatters, in [`src/shared/format`](src/shared/format):

| Export | Use it for |
| --- | --- |
| `formatCalendarDate` | A `YYYY-MM-DD` date as the same calendar day in any zone, such as `Aug 9, 2026`. |
| `formatInstant` | An RFC 3339 UTC instant as airport time with its zone, and Zulu beside it, such as `14:05 EST / 19:05Z`. It adds `(+1 day)` or `(-1 day)` when the dates differ. Pass the airport's IANA zone in: `app/` gives the visit and parking pages the session's `airportTimezone`, while the airport settings page uses the zone saved in the settings. |
| `formatDatedInstant` | `formatInstant` with the airport date first, for a time that may be days old, such as `Aug 9, 2026, 22:03 EDT / 02:03Z (+1 day)`. |
| `formatQuantity` | A quantity string with unit `US_GALLON`, grouped with three decimals, such as `12,500.000 gal`. Any other unit throws. |
| `formatIdentifier` | A generated ID or natural identifier, such as a tail number, exactly as received. |

The date formatters and `formatQuantity` throw a `RangeError` on input outside the contract, rather than rolling a date over or showing a guess.

Tests: `findAxeViolations` in [`src/shared/testing/axe.ts`](src/shared/testing/axe.ts) runs axe-core under Vitest. It disables color contrast, because jsdom does no layout; the [browser tests](#browser-tests) check contrast. [Faking the API in tests](#faking-the-api-in-tests) covers the API.
