# API contract

## 1. Purpose and scope

This document defines the stable HTTP and JSON boundary between FBO Manager clients and the backend and shows how the most important operational commands cross frontend, application-module, and PostgreSQL boundaries. It was written for GitHub issue [#32](https://github.com/ecillie/FBO_Manager/issues/32).

The conventions are requirements for [issue #12](https://github.com/ecillie/FBO_Manager/issues/12), which implements the shared backend HTTP layer, and [issue #24](https://github.com/ecillie/FBO_Manager/issues/24), which publishes and validates the machine-readable OpenAPI contract. This document defines behavior and examples; the canonical route and schema inventory is [`contracts/openapi/v1.yaml`](../contracts/openapi/v1.yaml), which lists only what the running backend serves.

Identity and capability details are defined by the [security architecture](security.md). Every route described here is authenticated through the backend-owned session unless the security architecture explicitly marks it as a health or authentication endpoint.

## 2. HTTP API style and versioning

The MVP uses a synchronous, resource-oriented REST API over HTTPS with UTF-8 JSON. Ordinary create, read, and update operations use HTTP methods and resource URLs. State transitions that represent an operational command, such as arriving a visit or dispatching a task, use an explicit subordinate command resource rather than pretending the transition is an unrestricted record update.

| Concern | Convention |
| --- | --- |
| Base path | `/api/v1` |
| Transport | HTTPS; HTTP is permitted only for an isolated local developer environment |
| Media type | `application/json`; requests with a JSON body send `Content-Type: application/json` |
| Paths | Lowercase plural nouns in kebab-case; no trailing slash |
| JSON properties | lower camel case, for example `estimatedArrivalAt` |
| Query parameters | lower camel case, with repeated parameters only where documented |
| Enum values | Upper snake case, for example `ON_RAMP` and `JET_A` |
| Generated identifiers | Base-10 strings in JSON so JavaScript clients never lose `BIGINT` precision |
| Natural identifiers | Strings in their canonical database form; path values are percent-encoded |
| Command routes | `POST` to a named subordinate resource, for example `/aircraft-visits/{visitId}/arrival` |

The route prefix is a major contract version, not an implementation or deployment version. Backward-compatible additions stay in `v1`. A change requires `/api/v2` when it removes or renames a field or route, changes field meaning or type, tightens previously valid input, changes quantity or timestamp representation, or adds a value to a closed enum that generated clients are not required to tolerate. A new optional response property, optional query parameter, resource route, or documented error code is normally additive.

The OpenAPI diff in issue #24 is the enforcement point for breaking-change review. When a new major version is necessary, the old and new versions coexist for a documented migration window; a deployed `v1` contract is not silently replaced. Deprecation is recorded in OpenAPI and release documentation before removal.

## 3. JSON representation conventions

| Data kind | Wire representation | Rules |
| --- | --- | --- |
| Instant | String such as `2026-08-09T14:03:27.125Z` | RFC 3339/ISO 8601 UTC with a `Z` suffix and at most microsecond precision. Requests must also use UTC. |
| Calendar date | String such as `2026-08-09` | `YYYY-MM-DD`; never converted implicitly to an instant. |
| Airport-local input | Separate local date/time and IANA timezone only on a route that explicitly requires local scheduling | The backend rejects nonexistent local times and requires explicit disambiguation for repeated daylight-saving times. Authoritative instants are returned in UTC. |
| Fixed-precision quantity | Decimal string such as `"125.000"` | Exactly three fractional digits, no exponent or grouping separators, within PostgreSQL `NUMERIC(14,3)`. A controlled `quantityUnit` travels with the value. |
| Generated database ID | Decimal string such as `"9007199254740993"` | OpenAPI uses `type: string` with a digit pattern, even though the backend uses `long`. |
| Boolean | JSON `true` or `false` | Strings and numeric substitutes are invalid. |
| Optional value | Omitted unless the schema explicitly permits `null` | Omission and clearing are distinct on update requests. Unknown request properties are rejected. |

Quantities are parsed to `BigDecimal` in the backend and remain strings in the frontend. Binary floating-point types are not used for inventory, capacity, or requested quantities. The MVP performs no automatic unit conversion. An out-of-range estimated fuel balance remains visible with its actual signed decimal value.

## 4. Bounded collections, filtering, and sorting

Every collection is bounded. The shared page query is:

```http
GET /api/v1/aircraft-visits?page=0&size=50&status=INBOUND&sort=estimatedArrivalAt,asc&sort=visitId,asc
```

- `page` is zero-based and defaults to `0`.
- `size` defaults to `25`, must be between `1` and `100`, and is never silently raised above `100`.
- `sort` is repeatable and has the form `<documentedField>,asc|desc`. Each endpoint allowlists sortable API fields rather than accepting database column names.
- Resource-specific filters use documented camel-case query parameters. Different filter names combine with AND; repeated values for a documented multi-value filter combine with OR.
- Time ranges use inclusive `...From` and exclusive `...Before` UTC instants. The exception is the [visit date filters](#58-aircraft-visits) `arrivalDateFrom`, `arrivalDateTo`, `departureDateFrom`, and `departureDateTo`: they are airport dates (`YYYY-MM-DD`), and a window includes both of its ends. The backend's `FBO_AIRPORT_TIMEZONE` setting decides where an airport day starts and ends; the `timezone` saved with the [airport settings](#55-airport-settings-and-the-contract) does not. Text search, when provided, uses a documented `q` parameter and endpoint-specific fields.
- Unknown filters, unsupported sort fields or directions, invalid ranges, and malformed page values return `400 INVALID_QUERY`.
- Every endpoint documents a default order. The backend appends a stable unique identifier as a final tie-breaker so page ordering is deterministic.

The collection response uses the normal success envelope:

```json
{
  "data": [
    {
      "visitId": "1842",
      "tailNumber": "N123AB",
      "status": "INBOUND",
      "estimatedArrivalAt": "2026-08-09T14:15:00Z"
    }
  ],
  "page": {
    "number": 0,
    "size": 50,
    "totalElements": 1,
    "totalPages": 1,
    "sort": ["estimatedArrivalAt,asc", "visitId,asc"]
  },
  "meta": {
    "requestId": "0198a6ab-4688-7c80-9ddb-0242ac120002",
    "timestamp": "2026-08-09T14:03:27.125Z"
  }
}
```

Offset paging is selected for the MVP's modest, user-navigated operational tables. A future high-volume append-only feed may add a separately documented cursor mode, but it must not change an existing `v1` page contract in place.

## 5. Request validation and response envelopes

### 5.1 Validation boundary

Validation occurs before a command reaches authoritative state-changing logic and is repeated at the layer that owns each rule.

| Layer | Responsibility | Failure |
| --- | --- | --- |
| HTTP parsing | Media type, body-size limit, well-formed JSON, known properties, parameter syntax | `400 INVALID_REQUEST` or `413 REQUEST_TOO_LARGE` |
| Request DTO | Required fields, lengths, formats, exact enum spelling, quantity precision/positivity, timestamp shape, page bounds | `400 REQUEST_VALIDATION_FAILED` with field errors |
| Application service | Resource existence, lifecycle transition, fuel compatibility, cross-record rules, authorization inputs | `404`, `403`, or `422` with a stable domain code |
| Transaction and persistence adapters | Locked current state, uniqueness, foreign key, check constraint, deadlock/timeout classification | `409`, `422`, or `503`; never raw SQL or a driver message |

Client validation is for usability only. The backend never trusts client-supplied actor IDs, permissions, calculated balances, availability flags, or current-state assertions.

### 5.2 Success envelope

JSON successes contain `data` and `meta`. Creates return `201 Created` plus `Location`; reads, updates, and synchronous commands normally return `200 OK`. `204 No Content` is reserved for a route whose OpenAPI operation explicitly has no representation, such as deletion of an unused configuration junction.

```json
{
  "data": {
    "visitId": "1842",
    "status": "ON_RAMP",
    "parkingSpotCode": "RAMP_A_12",
    "actualArrivalAt": "2026-08-09T14:07:11.432Z"
  },
  "meta": {
    "requestId": "0198a6af-194d-7046-a30c-0242ac120002",
    "timestamp": "2026-08-09T14:07:11.441Z"
  }
}
```

The envelope is an API DTO, never a serialized JPA entity or Spring Data `Page`.

### 5.3 Error envelope

Every non-health error uses this shape. Optional `fieldErrors` and `details` are omitted when empty. Details are allowlisted safe values that help a client resolve the problem; they never contain SQL, stack traces, credentials, tokens, or unredacted request bodies.

```json
{
  "error": {
    "status": 409,
    "code": "PARKING_SPOT_OCCUPIED",
    "message": "Parking spot RAMP_A_12 is no longer available.",
    "requestId": "0198a6b2-4e86-7da9-8d76-0242ac120002",
    "timestamp": "2026-08-09T14:09:04.018Z",
    "retryable": false,
    "details": {
      "parkingSpotCode": "RAMP_A_12",
      "currentVisitId": "1841"
    }
  }
}
```

Validation errors additionally use a stable ordered array:

```json
{
  "error": {
    "status": 400,
    "code": "REQUEST_VALIDATION_FAILED",
    "message": "The request contains invalid fields.",
    "requestId": "0198a6b5-0adb-7757-a0a8-0242ac120002",
    "timestamp": "2026-08-09T14:11:58.702Z",
    "retryable": false,
    "fieldErrors": [
      {
        "field": "requestedQuantity",
        "code": "POSITIVE_DECIMAL_REQUIRED",
        "message": "Must be a positive decimal with three fractional digits."
      }
    ]
  }
}
```

Application codes are uppercase snake case and remain stable within an API major version. The shared status mapping is:

| HTTP status | Meaning |
| ---: | --- |
| `400` | Malformed request, DTO validation, or invalid query syntax |
| `401` | Missing, invalid, or expired authentication |
| `403` | Authenticated actor lacks the required capability or override authority; every missing-capability refusal is [audited](security.md#7-security-audit-events) |
| `404` | Resource does not exist or is not visible to the actor |
| `409` | Current state, uniqueness, idempotency, or concurrency prevents the command |
| `413` | Request body exceeds the configured limit |
| `422` | Structurally valid request violates a domain compatibility or transition rule |
| `429` | A documented request limit is exceeded; return `Retry-After` when known |
| `500` | Unexpected failure with a generic safe message |
| `503` | An approved required dependency is unavailable |

The backend accepts a syntactically valid `X-Request-Id` or creates one, places the authoritative value in logging context, returns it in the response header, and includes it in the envelope. A client-provided identifier is correlation input, not trusted audit identity.

### 5.4 Authentication, sessions, and CSRF

The backend owns the session. The browser holds only the `__Host-fbo_session` cookie (`Secure`, `HttpOnly`, `SameSite=Lax`, `Path=/`) and sends it with every request. Every request needs a session except `GET /auth/login`, the callback, and the health probes; a request without one gets `401` on any path, including a path that does not exist.

| Route | Success | Errors |
| --- | --- | --- |
| `GET /auth/login`, with an optional `returnTo` query parameter | `302` to the provider, with a 10-minute `__Host-fbo_sign_in` cookie | `302` to `/sign-in-required?reason=unavailable`: the provider cannot be discovered |
| `GET` on the path of `FBO_OIDC_REDIRECT_URI` (`/login/oauth2/code/fbo` locally), the callback | `302` to the `returnTo` route or `/`, with the session cookie | `302` to `/sign-in-required?reason=failed` or `/sign-in-required?reason=unavailable` |
| `GET /api/v1/session` | `200` with the worker's session | `401 AUTHENTICATION_REQUIRED`; `503 AUTHENTICATION_UNAVAILABLE` (retryable) |
| `POST /auth/logout` | `204` with no body; the session is revoked and the cookie cleared | `401 AUTHENTICATION_REQUIRED`; `403 CSRF_ORIGIN_DENIED` or `403 CSRF_TOKEN_INVALID`; `409 CONCURRENT_MODIFICATION` (retryable, with `Retry-After`) or `409 IDENTITY_CONFLICT`; `500 INTERNAL_ERROR` or `500 PERSISTENCE_FAILURE`; `503 AUTHENTICATION_UNAVAILABLE`, `503 DATABASE_UNAVAILABLE`, or `503 DATABASE_OPERATION_TIMEOUT` (retryable) |

The table lists each route's own errors. Under `/api/v1`, the session route and the routes in sections 5.5 to 5.8 can also answer `403 CORS_ORIGIN_DENIED`, `406 NOT_ACCEPTABLE`, `413 REQUEST_TOO_LARGE`, and `500` (`INTERNAL_ERROR` or `PERSISTENCE_FAILURE`); [`contracts/openapi/v1.yaml`](../contracts/openapi/v1.yaml) lists them for each operation.

Both sign-in routes are full-page navigations, so they answer a failure with a redirect and not with the error envelope:

- `/sign-in-required?reason=failed` is the single answer for every refused callback: unknown, expired, or replayed state, a callback in another browser, a provider error, a failed code exchange (including a 4xx answer from the provider), an invalid token, or a subject with no enabled link to an active worker.
- `/sign-in-required?reason=unavailable` means a later attempt may succeed: the provider cannot be discovered when signing in starts, or cannot be reached or answers 5xx while the code is exchanged, or the session or its audit event cannot be stored.

`returnTo` names the local route to open after signing in. It is used when it is at most 512 characters of visible ASCII that start with one `/`, not `//`, and hold no backslash. Any other value is ignored, without an error, and the sign-in returns to `/`. The route is held with the pending sign-in, which is in server memory, so a restart ends it.

If a logout cannot be stored, the response is a `409`, `500`, or `503` error envelope, and the session and cookie stay. Logout does not end the provider's own session.

```json
{
  "data": {
    "workerId": "1",
    "role": "ADMINISTRATOR",
    "capabilities": ["WORKFORCE_READ", "WORKFORCE_WRITE"],
    "csrfToken": "<64 hexadecimal characters>",
    "airportTimezone": "America/New_York"
  },
  "meta": {
    "requestId": "0198a6c1-2f31-7b0e-8a44-0242ac120002",
    "timestamp": "2026-08-09T14:18:02.511Z"
  }
}
```

`capabilities` comes in a fixed order and is shortened in this example. They are those the [role matrix](security.md#42-initial-rolecapability-matrix) gives the worker's current role, read on each request. The list never contains `SECURITY_WRITE`, `FUEL_ADJUST`, or `TASKS_EXECUTE`: the server enforces them, but the `v1` contract closes its capability list.

`airportTimezone` is the IANA name of the airport's time zone, taken from the backend's `FBO_AIRPORT_TIMEZONE` setting. The [visit date filters](#58-aircraft-visits) read their dates in the same zone. Neither uses the `timezone` saved with the [airport settings](#55-airport-settings-and-the-contract).

**CSRF rule.** Every method other than `GET`, `HEAD`, `OPTIONS`, and `TRACE` needs both:

- an `Origin` header equal to `FBO_ALLOWED_ORIGIN`, otherwise `403 CSRF_ORIGIN_DENIED`; and
- an `X-CSRF-Token` header holding the `csrfToken` of the same session, otherwise `403 CSRF_TOKEN_INVALID`.

The token is derived from the session value, so it is the same in every tab and changes when the session is rotated. The session is checked first, so a request without one gets `401`.

On `/api/v1` paths, a foreign `Origin` is refused earlier with `403 CORS_ORIGIN_DENIED`, and an oversized body with `413 REQUEST_TOO_LARGE`, with or without a session. The `/auth` paths send no CORS headers, so a browser frontend calls `POST /auth/logout` through its own origin.

**Rotation.** A response may set a new session cookie, including a `403`, because the session is checked before the request is. The old value stops working at once, so a parallel request still holding it gets `401`. After a rotation, fetch `GET /api/v1/session` again for the new token.

A request with an HTTP method the framework does not know, or a path its firewall rejects (for example one containing `;`), gets `400` with the framework's own body instead of the error envelope.

### 5.5 Airport settings and the contract

| Route | Success | Errors |
| --- | --- | --- |
| `GET /api/v1/airport-settings` | `200` with the airport settings in the success envelope | `401 AUTHENTICATION_REQUIRED`; `403 CAPABILITY_REQUIRED`; `404 AIRPORT_SETTINGS_NOT_FOUND`; `503 AUTHENTICATION_UNAVAILABLE`, `503 DATABASE_UNAVAILABLE`, or `503 DATABASE_OPERATION_TIMEOUT` (retryable) |
| `PUT /api/v1/airport-settings` | `200` with the saved airport settings in the success envelope, on the first save too | `400 REQUEST_VALIDATION_FAILED` or `400 INVALID_REQUEST`; `401 AUTHENTICATION_REQUIRED`; `403 CAPABILITY_REQUIRED`, `403 CSRF_ORIGIN_DENIED`, or `403 CSRF_TOKEN_INVALID`; `409 AIRPORT_ALREADY_CONFIGURED`, `409 ADMINISTRATION_CONFLICT`, or `409 CONCURRENT_MODIFICATION` (retryable, with `Retry-After`); `415 UNSUPPORTED_MEDIA_TYPE`; `422 AIRPORT_SETTINGS_INVALID` (with `details.field`); `503 AUTHENTICATION_UNAVAILABLE`, `503 DATABASE_UNAVAILABLE`, or `503 DATABASE_OPERATION_TIMEOUT` (retryable) |
| `GET /api/v1/openapi.yaml` | `200` with `contracts/openapi/v1.yaml` as packaged with the running backend, as `application/yaml` without the envelope | `401 AUTHENTICATION_REQUIRED`; `503 AUTHENTICATION_UNAVAILABLE` (retryable) |

The shared errors listed in section 5.4 apply to all three. Only the `PUT` needs the [CSRF rule](#54-authentication-sessions-and-csrf)'s `Origin` and `X-CSRF-Token` headers.

Reading the airport settings needs the `ADMINISTRATION_READ` capability, which only the `ADMINISTRATOR` role is seeded with. Any signed-in worker may read the contract. The settings are `icaoCode`, `name`, `iataCode`, `timezone`, `createdAt`, and `updatedAt`; `iataCode` is always present and is `null` when the airport has none.

Saving needs the `ADMINISTRATION_WRITE` capability, which only the `ADMINISTRATOR` role is seeded with. The body holds `icaoCode`, `name`, `iataCode`, `timezone`, and a `reason`; all five are required, and `iataCode` is sent as `null` when the airport has none. The field rules are under `updateAirportSettings` in [`contracts/openapi/v1.yaml`](../contracts/openapi/v1.yaml).

- The first save creates the settings; a later one replaces all of them.
- The ICAO code is permanent once saved. A save naming another one gets `409 AIRPORT_ALREADY_CONFIGURED`, and correcting it needs a direct database change.
- Saves are not versioned, so the last write wins. The route takes no `Idempotency-Key`.
- Every accepted save is [audited](security.md#7-security-audit-events) with its reason, including one that changes nothing.

### 5.6 Customers, aircraft, and reference catalogs

| Resource | Routes under `/api/v1` | Capability to read, to write |
| --- | --- | --- |
| Customers | `GET`, `POST /customers`; `GET`, `PUT /customers/{customerId}`; `POST .../deactivate`, `.../activate` | `ADMINISTRATION_READ`, `ADMINISTRATION_WRITE` |
| Aircraft categories | `GET`, `POST /aircraft-categories`; `GET`, `PUT /aircraft-categories/{code}` | `AIRCRAFT_READ`, `AIRCRAFT_WRITE` |
| Operation types | `GET`, `POST /aircraft-operation-types`; `GET`, `PUT /aircraft-operation-types/{code}`; `POST .../deactivate`, `.../activate` | `AIRCRAFT_READ`, `AIRCRAFT_WRITE` |
| Manufacturers | `GET`, `POST /aircraft-manufacturers`; `GET /aircraft-manufacturers/{manufacturer}` | `AIRCRAFT_READ`, `AIRCRAFT_WRITE` |
| Models | `GET`, `POST /aircraft-manufacturers/{manufacturer}/models`; `GET`, `PUT .../models/{model}`; `POST .../deactivate`, `.../activate` | `AIRCRAFT_READ`, `AIRCRAFT_WRITE` |
| Aircraft | `GET`, `POST /aircraft`; `GET`, `PUT /aircraft/{tailNumber}`; `POST .../deactivate`, `.../activate` | `AIRCRAFT_READ`, `AIRCRAFT_WRITE` |
| Fuel types | `GET /fuel-types` | `AIRCRAFT_READ`; read only |

[`contracts/openapi/v1.yaml`](../contracts/openapi/v1.yaml) holds the fields, examples, and errors of each operation. These rules apply across them:

- `POST` on a collection creates and answers `201` with `Location`. A duplicate is `409` (`ADMINISTRATION_CONFLICT` for customers, `AIRCRAFT_CONFLICT` otherwise) and changes nothing. Customer names are unique ignoring case.
- `PUT` replaces the record, except its natural key and its active state. A property that may be empty is still sent, as `null`. Saves are not versioned, so the last write wins.
- No route takes an `Idempotency-Key`, and nothing can be deleted except a [parking preference](#57-parking). Categories and manufacturers cannot be deactivated either, and a manufacturer cannot be updated.
- Deactivating a customer, operation type, or model that aircraft still use is allowed. An aircraft that is created with an inactive model, operation type, fuel type, owner, or operator, or changed to one, is refused with `422`; a reference it already holds survives later edits. A referenced record that does not exist is `404`.
- A manufacturer or model name cannot be `.` or `..`, or contain `/`, `;`, `%`, a backslash, or a control character (`422 AIRCRAFT_NAME_INVALID`), so that every name can be a percent-encoded path segment.
- `GET /aircraft/{tailNumber}` also returns the model, category, fuel type, owner, and operator. The owner and operator are shown as ID, name, and active flag only. Setting or changing either also needs `AIRCRAFT_READ`.
- Lists return active and inactive records unless `active` filters them. Customers also filter by name with `q`; aircraft by `operationTypeCode`, `categoryCode`, and `q`. Only one sort field is supported on customers and aircraft, optionally followed by the tie-breaker in ascending order.
- Unsafe methods need the [CSRF rule](#54-authentication-sessions-and-csrf)'s `Origin` and `X-CSRF-Token` headers.
- Every successful create, update, deactivation, and activation is [audited](security.md#7-security-audit-events).

### 5.7 Parking

| Resource | Routes under `/api/v1` | Capability to read, to write |
| --- | --- | --- |
| Areas | `GET`, `POST /parking-areas`; `GET`, `PUT /parking-areas/{areaCode}`; `POST .../deactivate`, `.../activate` | `PARKING_READ`, `PARKING_WRITE` |
| Area preferences | `GET /parking-areas/{areaCode}/preferences`; `PUT`, `DELETE .../preferences/{categoryCode}` | `PARKING_READ`, `PARKING_WRITE` |
| Spots | `GET`, `POST /parking-spots`; `GET`, `PUT /parking-spots/{spotCode}`; `POST .../take-out-of-service`, `.../return-to-service` | `PARKING_READ`, `PARKING_WRITE` |
| Spot preferences | `GET /parking-spots/{spotCode}/preferences`; `PUT`, `DELETE .../preferences/{categoryCode}` | `PARKING_READ`, `PARKING_WRITE` |

[`contracts/openapi/v1.yaml`](../contracts/openapi/v1.yaml) holds the fields, examples, and errors of each operation. These rules apply across them:

- `POST` on a collection creates and answers `201` with `Location`. Codes are stored in uppercase and never change. Area names are unique among areas with the same parent, and spot names within an area, both ignoring case.
- `PUT` on an area replaces everything but its code and active state, and on a spot everything but its code and status. A property that may be empty is still sent, as `null`. Saves are not versioned, so the last write wins.
- No route takes an `Idempotency-Key`. Unsafe methods need the [CSRF rule](#54-authentication-sessions-and-csrf)'s `Origin` and `X-CSRF-Token` headers.
- Areas nest. `GET /parking-areas` returns every root area with its descendants. Neither it nor the preference lists are paged.
- An area is open when it and every area above it are active. Deactivating an area closes it and everything beneath it, and leaves the spots' own status alone. An activated area stays closed while an area above it is inactive.
- A spot is available when it is in service (`operationalStatus` is `AVAILABLE`), not occupied, and in an open area. It is occupied while a visit on the ramp holds it.
- A change that would close an occupied spot is refused: deactivating an area or moving it under a closed one, or taking the spot out of service. An occupied spot also cannot move into another area that is closed, whether its present area is open or closed. An update that keeps its area is never refused for occupancy.
- The reason for deactivating an area or taking a spot out of service is optional and kept in the audit record.
- `GET /parking-spots` is [paged](#4-bounded-collections-filtering-and-sorting), by `spotCode` unless sorted otherwise. It filters by `areaCode` (that area and the areas beneath it), `operationalStatus`, `occupied`, `available`, and `preferredForCategory`.
- A preference ranks an aircraft category for an area or a spot, and a lower rank is stronger. The nearest preference wins: the spot's own, then its area's, then that of the closest area above. A preference list shows only what that area or spot itself holds.
- `preferredForCategory` lists only the spots preferred for that category, strongest first, and each names the rank and the spot or area that holds it. It refuses a `sort` with `400 INVALID_QUERY`.
- `PUT` on a preference creates it or changes its rank. `DELETE` removes it and answers `204`. An unknown category on a save is `404 AIRCRAFT_CATEGORY_NOT_FOUND`.
- Every successful change is [audited](security.md#7-security-audit-events).

| Code | Status | Meaning |
| --- | ---: | --- |
| `PARKING_AREA_NOT_FOUND` | `404` | No area has the code. |
| `PARKING_SPOT_NOT_FOUND` | `404` | No spot has the code. |
| `PARKING_PREFERENCE_NOT_FOUND` | `404` | A removal named a preference that does not exist. |
| `PARKING_CONFLICT` | `409` | The code or name is already used. |
| `PARKING_SPOT_OCCUPIED` | `409` | An occupied spot blocks the change. `details.parkingSpotCode` names it; a refused area change lists them in `details.parkingSpotCodes`, separated by commas. |
| `PARKING_AREA_CYCLE` | `422` | The new parent is the area itself or lies beneath it. |
| `PARKING_AREA_CLOSED` | `422` | A visit arrival or reassignment named a spot in a closed area; see [aircraft visits](#58-aircraft-visits). |
| `PARKING_SPOT_OUT_OF_SERVICE` | `422` | A visit arrival or reassignment named a spot that is out of service; see [aircraft visits](#58-aircraft-visits). |

### 5.8 Aircraft visits

| Route under `/api/v1` | Capability | `Idempotency-Key` | Success | Errors of its own |
| --- | --- | --- | --- | --- |
| `GET /aircraft-visits` | `VISITS_READ` | Not used | `200`, one page | `400 INVALID_QUERY` |
| `POST /aircraft-visits` | `VISITS_WRITE` | Required | `201` with `Location` | `404 AIRCRAFT_NOT_FOUND`; `409 AIRCRAFT_ALREADY_ACTIVE`; `422 AIRCRAFT_INACTIVE` or `422 VISIT_TIME_ORDER_INVALID` |
| `GET /aircraft-visits/{visitId}` | `VISITS_READ` | Not used | `200` | `404 VISIT_NOT_FOUND` |
| `PUT /aircraft-visits/{visitId}` | `VISITS_WRITE` | Not used | `200` | `404 VISIT_NOT_FOUND`; `409 VISIT_STATE_CONFLICT`; `422 VISIT_TIME_ORDER_INVALID` |
| `POST /aircraft-visits/{visitId}/inbound` | `VISITS_WRITE` | Required | `200` | `404 VISIT_NOT_FOUND`; `409 VISIT_STATE_CONFLICT` |
| `POST /aircraft-visits/{visitId}/arrival` | `VISITS_WRITE`, and `DISPATCH_OVERRIDE` for an override | Required | `200` | `404 VISIT_NOT_FOUND` or `404 PARKING_SPOT_NOT_FOUND`; `409 VISIT_STATE_CONFLICT` or `409 PARKING_SPOT_OCCUPIED`; `422 PARKING_SPOT_OUT_OF_SERVICE`, `422 PARKING_AREA_CLOSED`, `422 PARKING_OVERRIDE_REASON_REQUIRED`, or `422 ACTUAL_TIME_IN_FUTURE` |
| `POST /aircraft-visits/{visitId}/parking` | `VISITS_WRITE`, and `DISPATCH_OVERRIDE` for an override | Required | `200` | `404 VISIT_NOT_FOUND` or `404 PARKING_SPOT_NOT_FOUND`; `409 VISIT_STATE_CONFLICT` or `409 PARKING_SPOT_OCCUPIED`; `422 PARKING_SPOT_OUT_OF_SERVICE`, `422 PARKING_AREA_CLOSED`, or `422 PARKING_OVERRIDE_REASON_REQUIRED` |
| `POST /aircraft-visits/{visitId}/departure` | `VISITS_WRITE` | Required | `200` | `404 VISIT_NOT_FOUND`; `409 VISIT_STATE_CONFLICT`; `422 VISIT_TIME_ORDER_INVALID` or `422 ACTUAL_TIME_IN_FUTURE` |
| `POST /aircraft-visits/{visitId}/cancellation` | `VISITS_WRITE` | Required | `200` | `404 VISIT_NOT_FOUND`; `409 VISIT_STATE_CONFLICT` |

[`contracts/openapi/v1.yaml`](../contracts/openapi/v1.yaml) holds the fields, examples, and errors of each operation. Besides the errors in its row and the [shared ones](#54-authentication-sessions-and-csrf):

- Every route answers `401 AUTHENTICATION_REQUIRED`, `403 CAPABILITY_REQUIRED` (with `details.capability`), and the retryable `503 AUTHENTICATION_UNAVAILABLE`, `503 DATABASE_UNAVAILABLE`, or `503 DATABASE_OPERATION_TIMEOUT`.
- Every `POST` and `PUT` needs the [CSRF rule](#54-authentication-sessions-and-csrf)'s `Origin` and `X-CSRF-Token` headers, and answers `403 CSRF_ORIGIN_DENIED` or `403 CSRF_TOKEN_INVALID` without them. It can also answer `409 VISIT_CONFLICT` or the retryable `409 CONCURRENT_MODIFICATION`.
- Every route that takes a body (all but the `GET` routes and `/inbound`) answers `400 REQUEST_VALIDATION_FAILED` or `400 INVALID_REQUEST`, and `415 UNSUPPORTED_MEDIA_TYPE`.
- Every route that requires a [key](#6-idempotency-and-explicit-retries) answers `400 IDEMPOTENCY_KEY_REQUIRED` or `400 INVALID_IDEMPOTENCY_KEY`, `409 IDEMPOTENCY_KEY_REUSED`, or the retryable `409 IDEMPOTENCY_IN_PROGRESS`.

These rules apply across the routes:

- A visit is created as `EXPECTED`, without a spot. An aircraft has at most one active visit, one that is not `DEPARTED` or `CANCELLED`.
- `/inbound` moves a visit from `EXPECTED` to `INBOUND`, `/arrival` from `INBOUND` to `ON_RAMP` at a spot, and `/departure` from `ON_RAMP` to `DEPARTED`. `/cancellation` cancels an `EXPECTED` or `INBOUND` visit; its body and `reason` are optional.
- `/parking` moves an `ON_RAMP` visit to another spot. Naming the spot it already holds changes nothing.
- `PUT` replaces the estimated arrival, the estimated departure, and the notes of a visit that is not `DEPARTED` or `CANCELLED`. Saves are not versioned, so the last save wins.
- When a parking choice is an override is defined with the [core workflows](architecture.md#4-core-workflows). Moving an aircraft off a preferred spot to one that is not preferred is an override too. An override needs an `overrideReason`. Which roles hold `DISPATCH_OVERRIDE` is in the [role matrix](security.md#42-initial-rolecapability-matrix).
- Every successful change is [audited](security.md#7-security-audit-events).
- `GET /aircraft-visits` is [paged](#4-bounded-collections-filtering-and-sorting), by `estimatedArrivalAt` unless sorted otherwise. It filters by `status` (repeatable), `tailNumber`, `parkingSpotCode`, `parkingAreaCode` (that area and the areas beneath it), and the four [airport date](#4-bounded-collections-filtering-and-sorting) filters. Either end of a date window may be sent alone. The arrival window goes by the actual arrival, or the estimated one when there is no actual one, and the departure window does the same with the departure times.

### 5.9 Services

| Route under `/api/v1` | Capability | `Idempotency-Key` | Success | Errors of its own |
| --- | --- | --- | --- | --- |
| `GET /service-types` | `SERVICES_READ` | Not used | `200`, one page | `400 INVALID_QUERY` |
| `POST /service-types` | `SERVICES_WRITE` | Not used | `201` with `Location` | `409 SERVICE_TYPE_CONFLICT` |
| `GET /service-types/{code}` | `SERVICES_READ` | Not used | `200` | `404 SERVICE_TYPE_NOT_FOUND` |
| `PUT /service-types/{code}` | `SERVICES_WRITE` | Not used | `200` | `404 SERVICE_TYPE_NOT_FOUND`; `409 SERVICE_TYPE_IN_USE` |
| `POST /service-types/{code}/deactivate` | `SERVICES_WRITE` | Not used | `200` | `404 SERVICE_TYPE_NOT_FOUND` |
| `POST /service-types/{code}/activate` | `SERVICES_WRITE` | Not used | `200` | `404 SERVICE_TYPE_NOT_FOUND` |
| `GET /aircraft-visits/{visitId}/service-requests` | `SERVICES_READ` | Not used | `200`, one page | `400 INVALID_QUERY`; `404 VISIT_NOT_FOUND` |
| `POST /aircraft-visits/{visitId}/service-requests` | `SERVICES_WRITE` | Required | `201` with `Location` | `404 VISIT_NOT_FOUND`, `404 SERVICE_TYPE_NOT_FOUND`, or `404 FUEL_TYPE_NOT_FOUND`; `409 SERVICE_REQUEST_CONFLICT`; `422 VISIT_CANCELLED`, `422 SERVICE_TYPE_INACTIVE`, `422 FUEL_TYPE_INACTIVE`, `422 FUEL_TYPE_MISMATCH`, `422 FUEL_REQUEST_INVALID`, or `422 SERVICE_QUANTITY_INVALID` |
| `GET /service-requests` | `SERVICES_READ` | Not used | `200`, one page | `400 INVALID_QUERY` |
| `GET /service-requests/{serviceRequestId}` | `SERVICES_READ` | Not used | `200` | `404 SERVICE_REQUEST_NOT_FOUND` |
| `PUT /service-requests/{serviceRequestId}` | `SERVICES_WRITE` | Not used | `200` | `404 SERVICE_REQUEST_NOT_FOUND` or `404 FUEL_TYPE_NOT_FOUND`; `409 SERVICE_REQUEST_STATE_CONFLICT`, `409 SERVICE_REQUEST_FUEL_RECORDED`, or `409 SERVICE_REQUEST_CONFLICT`; `422 VISIT_CANCELLED`, `422 FUEL_TYPE_INACTIVE`, `422 FUEL_TYPE_MISMATCH`, `422 FUEL_REQUEST_INVALID`, or `422 SERVICE_QUANTITY_INVALID` |
| `POST /service-requests/{serviceRequestId}/start` | `SERVICES_WRITE` | Required | `200` | `404 SERVICE_REQUEST_NOT_FOUND`; `409 SERVICE_REQUEST_STATE_CONFLICT` or `409 SERVICE_REQUEST_CONFLICT`; `422 VISIT_CANCELLED` |
| `POST /service-requests/{serviceRequestId}/completion` | `SERVICES_WRITE` | Required | `200` | `404 SERVICE_REQUEST_NOT_FOUND`; `409 SERVICE_REQUEST_STATE_CONFLICT` or `409 SERVICE_REQUEST_CONFLICT`; `422 ACTUAL_TIME_IN_FUTURE` or `422 TASK_TIME_ORDER_INVALID` |
| `POST /service-requests/{serviceRequestId}/cancellation` | `SERVICES_WRITE` | Required | `200` | `404 SERVICE_REQUEST_NOT_FOUND`; `409 SERVICE_REQUEST_STATE_CONFLICT`, `409 SERVICE_REQUEST_FUEL_RECORDED`, or `409 SERVICE_REQUEST_CONFLICT` |

[`contracts/openapi/v1.yaml`](../contracts/openapi/v1.yaml) holds the fields, examples, and errors of each operation. Besides the errors in its row and the [shared ones](#54-authentication-sessions-and-csrf):

- Every route answers `401 AUTHENTICATION_REQUIRED`, `403 CAPABILITY_REQUIRED` (with `details.capability`), and the retryable `503 AUTHENTICATION_UNAVAILABLE`, `503 DATABASE_UNAVAILABLE`, or `503 DATABASE_OPERATION_TIMEOUT`.
- Every `POST` and `PUT` needs the [CSRF rule](#54-authentication-sessions-and-csrf)'s `Origin` and `X-CSRF-Token` headers, and answers `403 CSRF_ORIGIN_DENIED` or `403 CSRF_TOKEN_INVALID` without them. It can also answer the retryable `409 CONCURRENT_MODIFICATION`.
- Every route that takes a body (all but the `GET` routes, `/activate`, and `/start`) answers `400 REQUEST_VALIDATION_FAILED` or `400 INVALID_REQUEST`, and `415 UNSUPPORTED_MEDIA_TYPE`.
- Every route that requires a [key](#6-idempotency-and-explicit-retries) answers `400 IDEMPOTENCY_KEY_REQUIRED` or `400 INVALID_IDEMPOTENCY_KEY`, `409 IDEMPOTENCY_KEY_REUSED`, or the retryable `409 IDEMPOTENCY_IN_PROGRESS`.

These rules apply to service types:

- A new type is active. Its code is stored in uppercase and never changes.
- `PUT` replaces the name, the fuel flag (`fuelService`), and the default unit, which is sent as `null` when there is none. Saves are not versioned, so the last save wins. The fuel flag cannot change once a service request uses the type.
- A deactivated type is refused for a new request, and the requests that already have it keep it. The reason for deactivating is optional, and kept in the audit record when the type was active.
- Every successful change is [audited](security.md#7-security-audit-events). A `PUT` that changes nothing, `/deactivate` on an inactive type, and `/activate` on an active one answer the type as it is, and are neither saved nor audited.
- `GET /service-types` returns active and inactive types unless `active` filters them.

These rules apply to service requests:

- A request is created as `REQUESTED`, together with a `PENDING` task that holds the `dueAt`. The response holds the request alone. `/start` moves it from `REQUESTED` to `IN_PROGRESS`, `/completion` from `IN_PROGRESS` to `COMPLETED`, and `/cancellation` from either of the first two to `CANCELLED`.
- A fuel service needs the fuel type the aircraft takes, a quantity greater than zero, and a unit. The unit is [not compared with the aircraft's fuel](architecture.md#4-core-workflows) at this point. A fuel type is checked in this order: unknown, inactive, not the aircraft's.
- Another service takes no fuel type. Its quantity is optional, and a quantity without a unit takes the type's default unit.
- `PUT` replaces the fuel type, the quantity, the unit, and the notes of a request that is not `COMPLETED` or `CANCELLED`. The checks of a new request apply, except that the service type may now be inactive and an unchanged fuel type is accepted even if it is now inactive. The fuel type of a request `IN_PROGRESS` cannot change. Saves are not versioned, so the last save wins.
- **Late entry.** A request can be created, edited, or started, and a task dispatched for it, on a visit in any status but `CANCELLED`, so work can be entered after the aircraft has departed. `/completion` and `/cancellation` do not look at the visit.
- **Recorded fuel.** A request with fuel recorded against it in the ledger cannot be cancelled, and its fuel type and unit cannot change. Both refusals are `409 SERVICE_REQUEST_FUEL_RECORDED`, and a task cancellation that would cancel the request is refused the same way. Its quantity and notes can still change, and it can still be completed.
- **Linked tasks.** `/completion` completes a task in progress at the same time as the request and cancels a task not yet started. `/cancellation` cancels every unfinished task. `/start` leaves the tasks as they are. `actualCompletionAt` is optional and is the server's time when absent. It cannot be more than five minutes in the future, or precede the start of a task in progress.
- **Several tasks.** A request can have more than one task. [Task routes](#72-service-creation-and-task-dispatch) are planned; the rules the backend applies to them are these. Completing a task completes the request only when every other task of it is completed or cancelled. Cancelling a task cancels the request only when every other task of it is cancelled, so a request with a completed task stays as it is.
- Both lists are [paged](#4-bounded-collections-filtering-and-sorting), by `createdAt` unless sorted otherwise. They filter by `status` (repeatable) and `serviceTypeCode`, and `GET /service-requests` also by `aircraftVisitId`. Each item carries the visit's aircraft, status, and parking spot. A cancelled visit's requests are still listed.
- Every successful change is [audited](security.md#7-security-audit-events). A `PUT` that changes nothing answers the request as it is, and is neither saved nor audited.

## 6. Idempotency and explicit retries

The browser does not automatically retry mutations. A user may explicitly retry an unknown outcome only when OpenAPI marks the operation idempotent, reusing the original `Idempotency-Key`. A new user intent always gets a new key.

The header is required for operations that can create a duplicate operational or inventory effect:

| Operation family | Requirement | In the contract today |
| --- | --- | --- |
| Create an aircraft visit | Required | Takes the key: `createAircraftVisit` |
| Mark a visit inbound, arrive/depart/cancel it, or assign/reassign parking | Required | Takes the key: `markAircraftVisitInbound`, `arriveAircraftVisit`, `departAircraftVisit`, `cancelAircraftVisit`, `assignAircraftVisitParking` |
| Update an aircraft visit | Not used: the route takes no key, and the last save wins | Takes no key |
| Create a service request | Required | Takes the key: `createServiceRequest` |
| Start, complete, or cancel a service request | Required | Takes the key: `startServiceRequest`, `completeServiceRequest`, `cancelServiceRequest` |
| Update a service request | Not used: the route takes no key, and the last save wins | Takes no key |
| Create a task | Required | Planned |
| Dispatch, start, or complete a task | Required | Planned |
| Record a fuel receipt, tank-to-truck transfer, aircraft dispense, or adjustment | Required and retained with the ledger evidence | Planned |
| Ordinary idempotent read | Not used | Takes no key |
| Configuration update with an explicit target state | Optional unless its OpenAPI operation requires it | Takes no key |

The ten visit and service request operations named in the table are the only ones that take the key in [`contracts/openapi/v1.yaml`](../contracts/openapi/v1.yaml) today. The operations marked planned are not in the contract yet.

Keys are opaque values of 16 through 128 ASCII characters from `A-Z`, `a-z`, `0-9`, `.`, `_`, `:`, and `-`; UUIDv4 or UUIDv7 is the recommended client format. The server namespaces a key by API major version and OpenAPI operation ID, then fingerprints the validated canonical command including trusted actor context.

The application service claims the key and commits its completed outcome in the same PostgreSQL transaction as the business effect. The behavior is:

1. A new key and fingerprint execute once.
2. A committed matching key returns the original status and authoritative data with the current request ID and `Idempotency-Replayed: true`; it creates no new business rows.
3. The same key with a different fingerprint returns `409 IDEMPOTENCY_KEY_REUSED`.
4. A concurrent matching request waits for the first transaction within the configured lock budget, then replays it. If the budget expires, it returns retryable `409 IDEMPOTENCY_IN_PROGRESS` with `Retry-After` and no business effect.
5. A rolled-back command has no completed idempotency outcome, so an explicit retry may execute normally.

Completed records for inventory writes are retained at least as long as their immutable ledger evidence. Other completed command records are retained for at least 24 hours. Issue #11 must add the persistence structure and uniqueness needed by this contract; issue #7 owns the transactional application behavior; issue #12 owns header validation and replay response handling.

## 7. Critical operational sequences

Each write transaction below begins and ends at a public application-service command. Controllers validate and map HTTP, but never open transactions. A response is not successful until PostgreSQL commits.

### 7.1 Aircraft arrival and parking

```mermaid
sequenceDiagram
    autonumber
    actor Dispatcher
    participant UI as Browser frontend
    participant API as Visits HTTP controller
    participant Visits as Visits application service
    participant DB as PostgreSQL

    Dispatcher->>UI: Confirm arrival and selected parking spot
    UI->>API: POST /api/v1/aircraft-visits/{visitId}/arrival<br/>Idempotency-Key + UTC actualArrivalAt + parkingSpotCode
    API->>API: Validate shape, timestamp, identifier, and capability context
    API->>Visits: arrive(command, actor, idempotencyKey)
    Visits->>DB: BEGIN T1
    Visits->>DB: Claim/load operation key
    alt Matching committed operation
        DB-->>Visits: Stored authoritative result
        Visits->>DB: COMMIT read-only replay
        Visits-->>API: Replay result
        API-->>UI: Original status/data + Idempotency-Replayed
    else New operation
        Visits->>DB: Lock target spots in code order, then visits in ID order
        DB-->>Visits: Locked current visit, spot status, and occupancy
        alt Visit may arrive and spot is available
            Visits->>DB: Set spot, actual arrival, and ON_RAMP atomically
            Visits->>DB: Store completed idempotency result
            Visits->>DB: COMMIT T1
            Visits-->>API: Authoritative updated visit
            API-->>UI: 200 success envelope
        else State changed or competing arrival owns the spot
            Visits->>DB: ROLLBACK T1
            Visits-->>API: Typed state conflict
            API-->>UI: 409 VISIT_STATE_CONFLICT or PARKING_SPOT_OCCUPIED
        end
    end
    UI->>UI: Invalidate visit, parking, and dashboard queries after success
```

If two dispatchers choose the same spot, the second transaction waits for the contested lock, observes the committed occupancy, and rolls back without changing its visit. The partial unique index remains the final backstop. A valid retry with the original idempotency key replays instead of repeating the transition.

### 7.2 Service creation and task dispatch

Only the task route in this sequence is planned and not in [`contracts/openapi/v1.yaml`](../contracts/openapi/v1.yaml) yet. [Creating a service request](#59-services) answers `201` with the request alone, not with its task.

Creating a service request also creates its linked `PENDING` task in the same transaction. Dispatching starts that task and transitions a `REQUESTED` service to `IN_PROGRESS` atomically; it does not expose a moment when the task claims resources but the service remains requested. A task of a request that was started directly can be dispatched, and the request then stays `IN_PROGRESS`.

```mermaid
sequenceDiagram
    autonumber
    actor Dispatcher
    participant UI as Browser frontend
    participant API as Services and tasks controllers
    participant Services as Services application service
    participant Tasks as Tasks application service
    participant DB as PostgreSQL

    Dispatcher->>UI: Add service to a visit that is not cancelled
    UI->>API: POST /api/v1/aircraft-visits/{visitId}/service-requests<br/>Idempotency-Key + service fields
    API->>Services: createRequest(command, actor, key)
    Services->>DB: BEGIN T1
    Services->>DB: Claim key, lock visit, refuse a cancelled one, validate service type and fuel
    Services->>DB: Insert REQUESTED service
    Services->>Tasks: createPendingTask(linked service command)
    Tasks->>DB: Insert linked PENDING task
    Services->>DB: Store completed key outcome
    alt All inserts succeed
        Services->>DB: COMMIT T1
        API-->>UI: 201 service request
    else Validation, state, or persistence conflict
        Services->>DB: ROLLBACK T1
        API-->>UI: 422 domain error or 409 conflict; neither record exists
    end

    Dispatcher->>UI: Dispatch worker and compatible vehicle
    UI->>API: POST /api/v1/tasks/{taskId}/dispatch<br/>Idempotency-Key + workerId + optional vehicleIdentifier
    API->>Tasks: dispatchAndStart(command, actor, key)
    Tasks->>DB: BEGIN T2
    Tasks->>DB: Claim key, lock worker, vehicle, visit, request, then task
    DB-->>Tasks: Locked shift, availability, task, and linked service state
    alt Resources eligible and unclaimed
        Tasks->>DB: Set assignments, startedAt, and task IN_PROGRESS
        Tasks->>DB: Set a REQUESTED service IN_PROGRESS and store key outcome
        Tasks->>DB: COMMIT T2
        API-->>UI: 200 task and service summaries
    else Worker, vehicle, task, or service changed concurrently
        Tasks->>DB: ROLLBACK T2
        API-->>UI: 409 RESOURCE_UNAVAILABLE or TASK_STATE_CONFLICT
    end
    UI->>UI: Invalidate service, task, workforce, fleet, and dashboard queries
```

The service/task creation transaction and dispatch transaction are deliberately separate user intents. A dispatch conflict leaves the task `PENDING`, the service in its earlier status, and both resources unclaimed. Partial unique indexes for in-progress worker and vehicle assignments remain database backstops.

### 7.3 Tank-to-truck-to-aircraft fuel movement

The fuel routes in this sequence are planned and not in [`contracts/openapi/v1.yaml`](../contracts/openapi/v1.yaml) yet.

The aircraft is not an inventory holder in the database. A dispense is the immutable negative truck entry linked to the aircraft's service request, which supplies the visit and aircraft evidence.

```mermaid
sequenceDiagram
    autonumber
    actor Fueler
    participant UI as Browser frontend
    participant API as Fuel HTTP controller
    participant Fuel as Fuel application service
    participant DB as PostgreSQL

    Fueler->>UI: Record tank-to-truck transfer
    UI->>API: POST /api/v1/fuel/transfers<br/>Idempotency-Key + tank + truck + quantity + unit + occurredAt
    API->>Fuel: transfer(command, actor, key)
    Fuel->>DB: BEGIN T1
    Fuel->>DB: Claim key; lock tank and truck in canonical holder order
    Fuel->>DB: Validate fuel type, unit, active holders, and nonzero quantity
    alt Compatible transfer
        Fuel->>DB: Allocate transferGroupId
        Fuel->>DB: Insert negative tank and positive truck ledger entries
        Fuel->>DB: Store completed key outcome
        Fuel->>DB: COMMIT T1
        API-->>UI: 201 paired transfer and updated estimates
    else Mismatch or concurrent state invalidates command
        Fuel->>DB: ROLLBACK T1
        API-->>UI: 422 FUEL_COMPATIBILITY_ERROR or 409 CONCURRENT_MODIFICATION
    end

    Fueler->>UI: Record aircraft dispense for service request
    UI->>API: POST /api/v1/fuel/dispenses<br/>Idempotency-Key + truck + serviceRequestId + quantity + unit + occurredAt
    API->>Fuel: dispense(command, actor, key)
    Fuel->>DB: BEGIN T2
    Fuel->>DB: Claim key; lock truck, service request, and linked task in defined order
    Fuel->>DB: Validate compatible fuel and active service/task state
    alt Valid dispense
        Fuel->>DB: Insert negative truck ledger entry linked to service request and actor
        Fuel->>DB: Store completed key outcome
        Fuel->>DB: COMMIT T2
        API-->>UI: 201 dispense evidence and updated truck estimate
    else Duplicate key, mismatch, or changed service state
        Fuel->>DB: Replay committed result or ROLLBACK T2
        API-->>UI: Replay, 422 compatibility error, or 409 state conflict
    end
    UI->>UI: Invalidate fuel holder, service, task, and dashboard queries
```

Every movement records the signed-in worker; no fuel command accepts a worker from the caller. Both sides of a transfer commit or neither does. Different-key movements against the same holder serialize on its row lock. An estimate below zero or above nominal capacity is not itself a rejection condition; it remains visible for reconciliation. A lock timeout or deadlock rolls back the whole command and becomes a safe retryable conflict. Reusing the same idempotency key can never add another ledger effect.

### 7.4 Transaction and conflict summary

| Use case | Atomic unit | Locks and authoritative checks | Failed outcome |
| --- | --- | --- | --- |
| Arrive and park | Visit status, spot, arrival time, audit/idempotency outcome | Target spots, then visits | `409`; visit and spot remain unchanged |
| Create field service | Service request, linked pending task, idempotency outcome | Visit and relevant reference state | `422`/`409`; neither service nor task exists |
| Dispatch and start (planned, not in the contract yet) | Worker/vehicle assignment, task start, linked service start, idempotency outcome | Worker, vehicle, visit, request, then task | `409`; task/service/resources remain in prior state |
| Tank-to-truck transfer (planned, not in the contract yet) | Two opposite ledger entries, shared transfer group, idempotency outcome | Both holders in canonical order | `422`/`409`; neither ledger entry exists |
| Aircraft dispense (planned, not in the contract yet) | Truck ledger entry, service link, actor evidence, idempotency outcome | Truck, service request, linked task | replay, `422`, or `409`; never a duplicate entry |

## 8. Current-state dashboard read model

The dashboard route in this section is planned and not in [`contracts/openapi/v1.yaml`](../contracts/openapi/v1.yaml) yet.

The browser reads the ramp board from `GET /api/v1/operations/dashboard?operatingDate=YYYY-MM-DD`. It does not fan out across resource endpoints and combine potentially different moments into an authoritative dashboard.

The operations query service uses `JdbcClient` to compose a purpose-built projection from authoritative tables and the existing PostgreSQL views in one read-only transaction. A single SQL statement is preferred; if multiple statements are required, the service uses one repeatable-read snapshot. The database supplies `meta.asOf`, so every section identifies the committed snapshot it represents.

| Dashboard section | Authoritative source |
| --- | --- |
| Expected, inbound, and on-ramp aircraft | `aircraft_visits` joined to `aircraft`, `parking_spots`, and `parking_areas` |
| Service and task queues | `service_requests`, `service_types`, and `tasks` |
| Parking availability | `parking_spots` plus the current `ON_RAMP` visit; no stored occupancy flag |
| Worker availability | `worker_current_status` view plus active worker/role data |
| Vehicle availability and location | `service_vehicle_current_status` view |
| Tank and truck estimates | `fuel_tank_balances` and `fuel_truck_balances` views |

The projection is not an independently writable dashboard table, cache, or materialized source of truth. It contains display-ready identifiers, statuses, controlled quantities, counts, and relevant timestamps, but not complete histories or unbounded child collections. Each section is bounded to the documented operating-date/current-state window and verification headroom. If a section exceeds its bound, it returns a total count and `truncated: true`; the user follows a paginated detail link rather than receiving silent omission.

```json
{
  "data": {
    "operatingDate": "2026-08-09",
    "visits": [],
    "serviceQueue": [],
    "parking": [],
    "workers": [],
    "vehicles": [],
    "fuelHolders": []
  },
  "meta": {
    "requestId": "0198a6c8-59cc-7fde-bf50-0242ac120002",
    "timestamp": "2026-08-09T14:25:04.004Z",
    "asOf": "2026-08-09T14:25:03.998Z"
  }
}
```

Representative PostgreSQL integration tests verify snapshot composition, timezone boundaries, bounds, query count, indexes, and the absence of N+1 access. The endpoint must meet the normal-read target at the headroom data profile.

## 9. MVP freshness and real-time decision

The MVP uses polling, not server-sent events or WebSockets.

- The visible operations dashboard and active queues poll every 10 seconds.
- Polling pauses while the document is hidden and refreshes immediately on visibility, focus, and reconnect.
- Successful commands invalidate only the related detail, collection, aggregate, and dashboard query keys.
- Active detail screens refresh on focus/reconnect and after relevant mutations; they do not require interval polling unless their OpenAPI consumer profile explicitly adds it.
- Retained history and reference data do not poll continuously.

This satisfies the requirement that committed dashboard state appear within 15 seconds while keeping the MVP to one application deployment and one PostgreSQL database. SSE, WebSockets, a message broker, and cross-instance event distribution are deferred until measured freshness or load evidence shows polling is insufficient.

## 10. Implementation handoff

| Issue | Required handoff from this decision |
| --- | --- |
| [#7: Transactional services and workflows](https://github.com/ecillie/FBO_Manager/issues/7) | Implement the transaction, locking, idempotency, and typed conflict behavior shown in the sequences. |
| [#11: Migrations and data access](https://github.com/ecillie/FBO_Manager/issues/11) | Preserve current-state views and add transactional idempotency persistence and required indexes through Flyway. |
| [#12: API conventions, validation, pagination, and errors](https://github.com/ecillie/FBO_Manager/issues/12) | Implement `/api/v1`, JSON mapping, request IDs, DTO validation, envelopes, status/code mapping, pagination/filter/sort parsing, idempotency headers, body limits, and safe centralized error handling. |
| [#24: OpenAPI contract](https://github.com/ecillie/FBO_Manager/issues/24) | Encode every convention and command example in `contracts/openapi/v1.yaml`, mark required idempotency headers, document closed enums/errors/security, lint for breaking changes, and provide the frontend generation artifact. |
| Feature issues #14–#23 | Cover validation, envelopes, idempotent replay, one-winner concurrency, complete rollback, dashboard snapshot composition, and PostgreSQL-specific behavior. |

Issue #12 must not invent transport behavior that contradicts this decision, and issue #24 must not document behavior the running backend does not implement. Any necessary deviation updates this document first, so implementation and contract do not drift apart.
