# FBO Manager frontend

The MVP frontend is an authenticated React and TypeScript single-page application for airport operations. What exists today is the scaffold (#52) and the app shell (#53): the toolchain, the source boundaries, the navigation shell with ten placeholder route families, the shared primitives, tests, and CI. The rest of this guide is the design that later issues build.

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

`pnpm dev` starts the frontend only; the placeholder pages need no backend. The development server forwards `/api` and `/auth` to `http://127.0.0.1:8080`, so to use them, [start the backend](../README.md#start-the-backend) as well. Returning to the frontend after sign-in is not built yet (#55).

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
| `pnpm coverage` | Runs the tests and prints a coverage report; no threshold is enforced |

CI runs `typecheck`, `lint`, `format:check`, `coverage` and `build` after a frozen-lockfile install; see [CI and release promotion](../docs/ci-promotion.md).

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
| Tests | Vitest with axe-core, Testing Library, user-event; MSW and Playwright with axe on Chromium, Firefox, and WebKit are planned |

Material UI with Emotion, the Geist fonts, user-event, axe-core (run from Vitest), and Zod are installed. TanStack Query, React Hook Form, the API client, MSW, MUI X Data Grid, and Playwright arrive with the issues that first need them. [`package.json`](package.json) has the exact versions.

Production dependencies are exact-pinned and CI installs from a frozen lockfile. Supported browsers are Chrome 117+, Edge 121+, Firefox 121+, and Safari 17+ (macOS and iOS); there is no legacy or non-module browser support.

## Source boundaries

Code is grouped into `app/` (bootstrap, providers, router, layouts), `api/` (the generated contract and typed client, empty until #54), `features/`, and `shared/` (domain-neutral UI, formatting, validation, and test utilities). The feature directories are `ramp-operations`, `aircraft-customers`, `parking`, `services`, `fleet-fuel`, `workforce`, `tasks`, and `administration`.

Dependencies point `app -> feature public entry points -> api client and shared`. A feature never imports another feature, not even its public entry point; a page that needs several features lives in `app/` and composes their entry points. `api` may import `shared`, and `shared` imports only itself. `pnpm lint` enforces these directions. `shared` never collects feature logic, and generated API files are never edited by hand.

Each feature owns its screens but not the rules behind them. Parking keeps no hidden occupancy flag, fleet and fuel display server-calculated balances instead of computing their own, and administration does not duplicate screens that belong to another feature.

## State ownership

| State | Owner |
| --- | --- |
| Server state (records, lists, current-state views, histories, returned capabilities) | TanStack Query; never copied into a general client store |
| URL state (selected date, record, tab, filters, sort, page) | React Router params and validated search parameters |
| Form drafts and client validation | React Hook Form with Zod; reset from the confirmed server result |
| Authentication (identity, session status, CSRF value, capabilities) | An auth provider behind an adapter; the session cookie is `HttpOnly` and unreadable by the SPA |
| Transient UI state | Component-local `useState` or `useReducer` |
| Theme and app chrome | Narrow React contexts |

There is no Redux, Zustand, or other global store. Browser storage may hold only non-sensitive presentation preferences, never fuel transactions, visit drafts, authorization claims, tokens, the session, or an offline write queue.

## API client, caching, and mutations

- Generated API types arrive with #54; there is no generator or drift check yet. They will be generated from `contracts/openapi/v1.yaml` (#24) into `frontend/src/api/generated/v1.d.ts` and committed, without needing a running backend, and CI will regenerate them and fail on any difference.
- `openapi-fetch` is the only HTTP client. It is configured once with session credentials, CSRF on unsafe requests, request IDs, error normalization, and idempotency headers. Components never call `fetch` directly; features wrap typed paths in query and mutation option factories with their own query-key factories.
- The active ramp board and work queues have a 5-second stale time, poll every 10 seconds while the page is visible, and refresh on focus and reconnect. Detail views use 15 seconds, reference catalogs 5 minutes, and history 1 minute with no polling. Server-sent events and WebSockets are not used.
- Mutations update the exact detail entry from the response and invalidate only the affected collections and current-state keys, never the whole cache.
- Reads retry at most twice on transient failures (network, 408, 429, 5xx) with capped, jittered backoff that honors `Retry-After`. Mutations never retry automatically. A user retry reuses the idempotency key only when the endpoint is idempotent and the earlier outcome is unknown.
- Operational writes are server-confirmed. Visit transitions, parking assignments, task and service transitions, and fuel movements never show optimistic success.

## Presentation rules

- Route families are `/operations`, `/aircraft`, `/customers`, `/parking`, `/services`, `/fleet`, `/fuel`, `/workforce`, `/tasks`, and `/administration`, with no hash routing. Shareable view state goes in validated search parameters; sensitive values and unsaved form data stay out of the URL. Route guards explain unavailable capabilities, but the backend authorizes.
- Loading, empty, filtered-empty, forbidden, stale, conflict, and error are distinct states. Background refresh keeps confirmed content visible, a conflict keeps the user's context and offers a refresh, and a missing permission is never shown as an empty list. Client-visible errors never contain SQL, tokens, stack traces, or raw response bodies.
- Accessibility targets WCAG 2.2 AA, tested with axe plus manual keyboard and screen-reader review.
- The layout is responsive at MUI's breakpoints and verified at 390, 768, and 1280 px.
- Operational times display in the configured airport IANA timezone and travel as RFC 3339 UTC instants. Date-only values stay `YYYY-MM-DD`. Quantities stay decimal strings with an explicit unit; they are never converted to JavaScript `number`, unit-converted, or clamped when out of nominal range.

## Shell, routes, and shared primitives

### Shell and routes

[`src/app/router.tsx`](src/app/router.tsx) defines the routes. [`src/app/shell/navigation.ts`](src/app/shell/navigation.ts) lists the ten route families in menu order, and each entry becomes a route that renders a placeholder page. Add a route family there.

- `/` replaces itself with `/operations`. It sits outside the shell, so the shell first mounts on the destination.
- `AppShell` is the layout for every route family and for the sign-in-required, forbidden, and not-found pages (`*`).
- A page's error is caught by `PageErrorPage` inside the shell, so the navigation stays usable. An error in the shell itself is caught by `RootErrorPage`, which replaces the shell and brings its own `main`. `PageErrorPage` never reads the error, so nothing from it reaches the screen.
- `/sign-in-required` and `/forbidden` are screens and routes only. The sign-in and capability checks that send users there are #55.
- At 1200 px and wider (MUI `lg`), navigation is a permanent 240 px sidebar. Below that, a Menu button opens it as an overlay drawer, which closes when a link is followed.
- The skip link moves focus to `main` without changing the URL.
- When the path changes, focus moves to the page's heading, or to `main` when the page has none. The first load does not move focus, so the skip link stays first. Pages take their heading from `PageHeading` or `PageLayout`.
- `PageHeading` sets the document title to `<title> - FBO Manager`.

### Shared primitives

Features and `app/` import every primitive from [`src/shared/index.ts`](src/shared/index.ts). The primitives take plain props and know nothing of the API client or the session; #54 maps API outcomes onto the states below.

Layout and theme:

| Export | Use it for |
| --- | --- |
| `PageLayout` | The top of each page: the heading, an optional `description`, and optional `actions`, which wrap below the title on narrow screens. |
| `PageHeading` | Only the page heading, when a page has no header area. It is the element focus moves to. |
| `StatusChip` | A short status label. `tone` (`StatusTone`: `neutral`, `info`, `success`, `warning`, `error`) reinforces the label, which carries the meaning. |
| `theme` | The dark theme: zinc palette, orange accent, and Geist fonts. Change the look here, not in components. |
| `AppTheme` | Wraps the app once, in [`App.tsx`](src/app/App.tsx), with the theme, the CSS baseline, and the fonts. |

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

Pass these states messages written for people, never a raw error or response body.

Formatters, in [`src/shared/format`](src/shared/format):

| Export | Use it for |
| --- | --- |
| `formatCalendarDate` | A `YYYY-MM-DD` date as the same calendar day in any zone, such as `Aug 9, 2026`. |
| `formatInstant` | An RFC 3339 UTC instant as airport time with its zone, and Zulu beside it, such as `14:05 EST / 19:05Z`. It adds `(+1 day)` or `(-1 day)` when the dates differ. Pass the airport's IANA zone in; the frontend cannot fetch it until #54. |
| `formatQuantity` | A quantity string with unit `US_GALLON`, grouped with three decimals, such as `12,500.000 gal`. Any other unit throws. |
| `formatIdentifier` | A generated ID or natural identifier, such as a tail number, exactly as received. |

The date formatters and `formatQuantity` throw a `RangeError` on input outside the contract, rather than rolling a date over or showing a guess.

Tests: `findAxeViolations` in [`src/shared/testing/axe.ts`](src/shared/testing/axe.ts) runs axe-core under Vitest. It disables color contrast, because jsdom does no layout, so contrast needs a browser check.
