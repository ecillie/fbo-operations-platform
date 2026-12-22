# ADR 0001: Frontend application architecture and state boundaries

- **Status:** Accepted
- **Date:** 2026-08-09
- **Decision owners:** FBO Manager architecture contributors
- **Tracking issue:** [#30](https://github.com/ecillie/FBO_Manager/issues/30)
- **Related issues:** [#12](https://github.com/ecillie/FBO_Manager/issues/12), [#24](https://github.com/ecillie/FBO_Manager/issues/24), [#32](https://github.com/ecillie/FBO_Manager/issues/32), and [#33](https://github.com/ecillie/FBO_Manager/issues/33)

## Context

FBO Manager needs a browser application for data-dense airport operations used by administrators, dispatchers, CSRs, line-service workers, fuelers, managers, and read-only users. The frontend must not become a second source of operational truth. The [MVP architecture](../../architecture.md) sets the constraints:

- PostgreSQL and the backend API are authoritative. The frontend may validate for usability; the backend repeats authorization, validation, and concurrency checks.
- Parking, visit, task, dispatch, and fuel mutations have not succeeded until the backend transaction commits.
- The ramp board must reflect committed state within 15 seconds.
- Core browser workflows must meet WCAG 2.2 AA.
- A future native client will reuse the backend contract but is out of scope here.

[ADR 0003](0003-api-contracts-and-operational-data-flows.md) defines the HTTP contract and data flows. This ADR defines the frontend side of that boundary.

## Decision

### Runtime and technology

The MVP frontend is a client-rendered single-page application built into static assets that talks to the backend over HTTPS/JSON. There is no server-side rendering, no React Server Components, and no frontend application server.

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

Production dependencies are exact-pinned and CI installs from a frozen lockfile. Major-version changes need review against this ADR. The supported browsers are Chrome 117+, Edge 121+, Firefox 121+, and Safari 17+ (macOS and iOS); there is no legacy or non-module browser support.

### Source organization and feature boundaries

Code is organized by operational feature under `frontend/src/features/` (ramp operations, aircraft and customers, parking, services, fleet and fuel, workforce, tasks, administration), with `app/` for bootstrap, providers, router, and layouts; `api/` for the generated contract and typed client; and `shared/` for domain-neutral UI, formatting, validation, and test utilities. Dependencies point `app -> feature public entry points -> api client and shared`. Features do not import each other's internal files; cross-feature pages compose features, for example the ramp board shows parking and task summaries from a dashboard endpoint while parking and tasks own their detailed interactions and cache keys. `shared` must not collect feature logic, and the client must not reimplement backend transaction rules as authoritative domain services.

Each feature owns its screens and interactions but not the authoritative rules behind them: parking does not own the visit lifecycle or keep a hidden occupancy flag, fleet and fuel display server-calculated balances rather than computing replacements, and administration does not duplicate CRUD screens that belong to another feature.

### State ownership

| State class | Owner |
| --- | --- |
| Server state (records, lists, current-state views, histories, returned permissions) | TanStack Query; never copied into a general client store |
| URL state (selected date, record, tab, filters, sort, page) | React Router params and validated search parameters |
| Form drafts and client validation | React Hook Form with Zod; reset from the confirmed server result |
| Authentication (identity, session status, CSRF value, capabilities) | An auth provider behind an adapter that follows [ADR 0004](0004-delegated-identity-and-capability-authorization.md); the session cookie is `Secure`, `HttpOnly`, and unreadable by the SPA |
| Transient UI state | Component-local `useState` or `useReducer` |
| Theme and app chrome | Narrow React contexts |

Redux, Zustand, and other global stores are excluded until a documented client-owned workflow cannot fit the classes above. Browser storage may hold only non-sensitive presentation preferences. It never holds fuel transactions, visit drafts, authorization claims, tokens, the session, or an offline write queue.

### API client, caching, and mutations

- The canonical contract is `contracts/openapi/v1.yaml` (issue #24). Generated types go to `frontend/src/api/generated/v1.d.ts` and are committed. `pnpm api:generate` uses the pinned local generator and needs no running backend. CI regenerates the types and fails on any difference, then type-checks with `tsc --noEmit`.
- `openapi-fetch` is the only HTTP client. It is configured once with the middleware ADRs 0003 and 0004 require: session credentials, CSRF on unsafe requests, request IDs, error normalization, and idempotency headers. Components never call `fetch` directly; features wrap typed paths in query and mutation option factories.
- Breaking contract changes move to a new API version and a new generated namespace instead of replacing v1 types.
- Each feature owns typed, normalized query-key factories.
- The active ramp board and work queues have a 5-second stale time, poll every 10 seconds while the document is visible, and refresh on focus and reconnect. Detail views use 15 seconds, reference catalogs 5 minutes, and history 1 minute with no polling. Polling pauses for hidden documents. Server-sent events and WebSockets are deferred.
- Mutations update the exact detail entry from the response and invalidate only the affected collections and current-state keys. Invalidating the whole cache is prohibited.
- Reads retry at most twice on transient failures (network, 408, 429, 5xx) with capped, jittered backoff that honors `Retry-After`. Mutations never retry automatically. A user retry reuses the idempotency key only when the endpoint is idempotent under ADR 0003 and the earlier outcome is unknown.
- Operational writes are server-confirmed. Visit transitions, parking assignments, task starts, completions and claims, service transitions, and fuel movements never show optimistic success. Optimistic updates are limited to reversible presentation preferences.

### Presentation rules

- Route families are `/operations`, `/aircraft`, `/customers`, `/parking`, `/services`, `/fleet`, `/fuel`, `/workforce`, `/tasks`, and `/administration`, with no hash routing. Shareable view state goes in validated search parameters; sensitive values and unsaved form data stay out of the URL. Client route guards explain unavailable capabilities, but the backend authorizes.
- Loading, empty, filtered-empty, forbidden, stale, conflict, and error are distinct states. Background refresh keeps confirmed content visible. A conflict keeps the user's context and offers a refresh, and lack of permission is never shown as an empty list. Client-visible errors never contain SQL, tokens, stack traces, or raw response bodies.
- Accessibility targets WCAG 2.2 AA, tested with axe plus manual keyboard and screen-reader review. MUI's built-in behavior does not prove that composed workflows conform.
- The layout is responsive at MUI's breakpoints and verified at 390, 768, and 1280 px. It is not a replacement for the deferred native app.
- Operational times display in the configured airport IANA timezone and travel as RFC 3339 UTC instants. Date-only values stay `YYYY-MM-DD`. Fixed-precision quantities stay decimal strings with an explicit unit, are never converted to JavaScript `number`, are never unit-converted, and are not clamped when out of nominal range.

## Consequences

### Benefits

- A static SPA keeps the backend as the only server-side component.
- Feature boundaries match operational responsibilities and allow route-level loading and testing.
- Explicit state ownership keeps remote records from drifting across several client stores.
- Generated OpenAPI types make backend contract changes visible at generation and type-check time.
- Server-confirmed mutations keep the UI consistent with transactional, concurrency-sensitive workflows.

### Costs and risks

- React is deliberately unopinionated, so this ADR and boundary checks must hold the patterns together.
- MUI adds bundle weight, which route splitting and bundle budgets must keep in check. The Community grid may lack features, and a commercial tier needs its own decision.
- Committed generated types add review noise.
- Polling generates repeated reads, so query scoping and indexes must keep the 10-second refresh cheap.
- There are no offline writes. That is an accepted MVP non-goal.

## Rejected alternatives

| Alternative | Reason not selected for the MVP |
| --- | --- |
| Next.js or React Router Framework Mode with SSR | SEO and server rendering are not requirements, and a frontend server adds a second trust boundary beside the backend. |
| Angular, Vue, or Svelte | Each could work. React has the selected component, query, routing, and testing ecosystem and fits the constraints at least as well. |
| Redux Toolkit or Zustand as the default store | Most shared state is server or URL state, and copying it into a store duplicates cache and invalidation work. |
| Server actions or direct database access | They blur the browser/backend boundary and bypass the API the native client will need. |
| Raw `fetch` in components, or generated SDKs and query hooks | Raw calls duplicate auth, error, and retry handling. Generated hooks take query-key and invalidation ownership away from features. |
| Tailwind with headless components; MUI X Pro or Premium | The first moves accessibility and grid work into the MVP. Nothing yet justifies a commercial license. |
| Offline-first storage, or WebSockets by default | Offline writes conflict with the authoritative backend. Polling meets the 15-second target, so push needs measured evidence and a new decision. |

## Compliance and revision

Frontend reviews check that dependencies are pinned, imports respect feature entry points, components reach the backend only through the typed API layer, operational mutations have no optimistic success or automatic retry, generated types are current, core routes handle loading, empty, unauthorized, conflict, and error states, and automated accessibility results are backed by manual review.

A later ADR may revise a technology or boundary when implementation evidence shows it fails a quality target. That ADR must state the migration impact, the affected contracts, and any change to the supported-browser baseline.
