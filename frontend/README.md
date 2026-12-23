# FBO Manager frontend

The MVP frontend is an authenticated React and TypeScript single-page application for airport operations. It is designed but not built yet: this directory holds only this guide until the scaffold issue (#52) lands.

The HTTP contract, idempotency, and dashboard polling are in the [API contract](../docs/api-contract.md). The session, CSRF, capability, and browser-storage rules are in [security](../docs/security.md). Frontend test layers are in [testing](../docs/testing.md).

## Technology

The frontend is a client-rendered SPA built into static assets that talks to the backend over JSON. There is no server-side rendering, no React Server Components, and no frontend application server.

| Concern | Selection |
| --- | --- |
| Build runtime and package manager | Node.js 24 LTS; pnpm 11 pinned through `packageManager`, with `pnpm-lock.yaml` committed |
| UI and language | React 19.2 (at least 19.2.7); TypeScript 6 in strict mode |
| Build tool | Vite 8.1 in client SPA mode |
| Routing | React Router 8 Data Mode, browser-history routing, lazy feature route modules |
| Server state | TanStack Query 5 |
| Forms | React Hook Form plus Zod |
| Components and grids | Material UI 9; MUI X Data Grid Community (MIT features only) |
| API client | `openapi-typescript` generated types plus `openapi-fetch` |
| Tests | Vitest, Testing Library, user-event, MSW; Playwright with axe on Chromium, Firefox, and WebKit |

Production dependencies are exact-pinned and CI installs from a frozen lockfile. Supported browsers are Chrome 117+, Edge 121+, Firefox 121+, and Safari 17+ (macOS and iOS); there is no legacy or non-module browser support.

## Source boundaries

Code is grouped into `app/` (bootstrap, providers, router, layouts), `api/` (the generated contract and typed client), `features/`, and `shared/` (domain-neutral UI, formatting, validation, and test utilities). The feature directories are `ramp-operations`, `aircraft-customers`, `parking`, `services`, `fleet-fuel`, `workforce`, `tasks`, and `administration`.

Dependencies point `app -> feature public entry points -> api client and shared`. Features do not import each other's internal files; cross-feature pages compose features' public entry points. `shared` never collects feature logic, and generated API files are never edited by hand.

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

- Types are generated from `contracts/openapi/v1.yaml` (#24) into `frontend/src/api/generated/v1.d.ts` and committed. `pnpm api:generate` needs no running backend. CI regenerates the types, fails on any difference, and type-checks with `tsc --noEmit`.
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
