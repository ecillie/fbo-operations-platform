# Security and threat model

## 1. Purpose and scope

This document defines the MVP identity, session, authorization, data-protection, audit, and application-security requirements for GitHub issue [#33](https://github.com/ecillie/FBO_Manager/issues/33). Implementation belongs to backend security issues [#13](https://github.com/ecillie/FBO_Manager/issues/13), [#85](https://github.com/ecillie/FBO_Manager/issues/85), and [#86](https://github.com/ecillie/FBO_Manager/issues/86), and automated security gates belong to CI issue [#87](https://github.com/ecillie/FBO_Manager/issues/87).

The design assumes one FBO, one public application origin, an OpenID Connect (OIDC) identity provider operated by the FBO or its approved vendor, and staff using modern browsers. FBO Manager remains responsible for linking an authenticated subject to an active `workers` row and for every authorization decision.

## 2. Trust model and identity mapping

The MVP delegates primary authentication to an OIDC provider using Authorization Code flow with PKCE. FBO Manager does not store passwords, password reset answers, recovery codes, or reusable provider credentials for staff. The backend is the OIDC confidential client and owns the application session; the SPA never receives an OIDC access token, ID token, refresh token, or client secret.

An authenticated provider identity has no application authority until an administrator explicitly links it to an active worker. Issue #13 adds a `worker_identities` record with at least:

- the normalized, allowlisted OIDC issuer URI;
- the provider `sub` claim, which is the stable subject identifier;
- the linked `worker_id`;
- creation, update, disable, and last-authenticated timestamps; and
- the acting worker for administrative changes where applicable.

The pair `(issuer, subject)` is unique. Email, display name, and other mutable claims are informational and never lookup keys or authorization inputs. There is no public sign-up and no automatic worker creation. A successful OIDC login is rejected without a linked active worker. Deactivating a worker or identity link revokes all of that worker's application sessions in the same transaction.

```mermaid
sequenceDiagram
    actor User as FBO worker
    participant UI as Browser SPA
    participant API as FBO Manager backend
    participant IdP as Approved OIDC provider
    participant DB as PostgreSQL

    User->>UI: Choose sign in
    UI->>API: GET /auth/login
    API->>API: Create state, nonce, and PKCE verifier
    API-->>User: Secure temporary cookie and redirect
    User->>IdP: Authenticate using provider controls
    IdP-->>API: Authorization code and state over HTTPS
    API->>IdP: Redeem code with PKCE
    API->>API: Validate issuer, signature, audience, nonce, and time claims
    API->>DB: Resolve exact issuer + subject to active worker
    DB-->>API: Worker and current role
    API->>DB: Store hashed opaque application session
    API-->>User: __Host-fbo_session cookie and same-origin redirect
    UI->>API: Authenticated /api/v1 request plus CSRF header for unsafe method
    API->>DB: Validate session, active worker, and current capabilities
    API-->>UI: Authorized result
```

## 3. Session and token lifecycle

| Concern | MVP requirement |
| --- | --- |
| OIDC request | Backend generates at least 128 bits of random `state`, `nonce`, and PKCE verifier material. State is single-use and expires after 10 minutes. Pending sign-ins are held in server memory, tied to the browser by a temporary cookie, so a restart ends them and the callback must reach the instance that started the sign-in. |
| Provider token validation | Validate the configured issuer, signature against refreshed JWKS, audience/client ID, nonce, issued/expiry times with bounded clock skew, and the authorization-code redirect URI. Algorithms are allowlisted; `none` is forbidden. |
| Provider token storage | Provider tokens exist only in backend memory for validation and identity extraction, then are discarded. `offline_access` is not requested and no OIDC refresh token is retained because the backend calls no downstream provider API. |
| Application session creation | Generate an opaque random value with at least 256 bits of entropy. Persist only a keyed hash plus `worker_id`, creation time, last-use time, absolute expiry, and revocation state in PostgreSQL. No CSRF secret is stored: the CSRF token is derived from the session value with the session key. Never log the raw value. |
| Browser storage | Send only `__Host-fbo_session` with `Secure`, `HttpOnly`, `SameSite=Lax`, `Path=/`, and no `Domain`. Do not use `localStorage`, `sessionStorage`, IndexedDB, or readable cookies for authentication material. |
| Expiration | Eight-hour idle timeout and 12-hour absolute lifetime. The session never outlives its absolute expiry. Clock calculations use server UTC. |
| Refresh and rotation | Successful activity may move the idle deadline, but not more often than once every five minutes. Rotate the opaque session identifier after login, privilege-sensitive account changes, and at least every four hours. Rotation invalidates the previous identifier atomically. Reauthentication creates a new session; there is no provider-token refresh. |
| Revocation | Logout, worker/identity deactivation, administrator “revoke sessions,” suspected compromise, or absolute expiry invalidates server state. Revocation takes effect on the next request. Expired/revoked rows are removed by a scheduled retention job after audit evidence is recorded. |
| Logout | `POST /auth/logout` requires CSRF protection, revokes the server session, clears the cookie with identical attributes, and may offer a separate provider logout link. Application logout succeeds even if the provider is unavailable. |
| Concurrent sessions | Permit at most five active sessions per worker. Creating another revokes the oldest and records an audit event. The worker may view and revoke their own sessions. |

Authorization uses the live active-worker and role/capability state on every request, not claims copied into the browser session. A provider outage can block new login but does not make the provider a per-request runtime dependency; an already valid application session continues only until its local expiry or revocation.

## 4. Roles and capabilities

Capabilities are stable uppercase names that application services check, whether the call arrives over HTTP or not. What a role may do is a set of `role_capabilities` records seeded by the repeatable reference-data migration. The backend reads the signed-in worker's role and that role's records on every request, so a change applies to the next request without a new sign-in. The application database account can read these records but not write them: capability mappings change only by migration. A role without records grants nothing. A browser may use server-issued capabilities to hide unavailable actions, but the backend is authoritative.

Saving a role, creating a worker, changing a worker's role or active state, and linking or disabling an identity require `SECURITY_WRITE` and a reason of at most 500 characters. The role and worker changes also require `WORKFORCE_WRITE`; editing a worker's other profile fields needs only `WORKFORCE_WRITE`. The last active administrator cannot be demoted or deactivated, and no change may leave no administrator able to sign in: neither disabling an identity link nor demoting or deactivating a linked administrator.

### 4.1 Capability definitions

Every role holds the general reads: `AIRCRAFT_READ`, `PARKING_READ`, `VISITS_READ`, `SERVICES_READ`, `FLEET_READ`, `FUEL_READ`, `TASKS_READ`, and `OPERATIONS_READ`.

| Capability | Permitted activity |
| --- | --- |
| `AIRCRAFT_READ` | Read aircraft, models, manufacturers, categories, operation types, and fuel types, and the ID, name, and active flag of an aircraft's owner and operator. |
| `PARKING_READ` | Read parking areas and spots. |
| `VISITS_READ` | Read aircraft visits. |
| `SERVICES_READ` | Read service requests. |
| `FLEET_READ` | Read service vehicles. |
| `FUEL_READ` | Read fuel holder balances and the ledger. |
| `TASKS_READ` | Read tasks. |
| `OPERATIONS_READ` | Read the operations dashboard, which includes the current status of active workers. |
| `ADMINISTRATION_READ` | Read airport settings and customers. |
| `ADMINISTRATION_WRITE` | Change airport settings and customers. |
| `AIRCRAFT_WRITE` | Manage aircraft, models, manufacturers, categories, and operation types. |
| `PARKING_WRITE` | Manage parking areas, spots, spot status, and preferences. |
| `VISITS_WRITE` | Create and transition aircraft visits, including parking assignment. |
| `SERVICES_WRITE` | Manage service types, and create, edit, start, complete, and cancel service requests. |
| `FLEET_WRITE` | Manage vehicle types, service vehicles, and fuel trucks. |
| `FUEL_WRITE` | Record receipts, paired transfers, and dispenses against the signed-in worker, and manage fuel types and tanks. |
| `FUEL_ADJUST` | Record a compensating inventory adjustment with required notes; never update or delete ledger history. |
| `WORKFORCE_READ` | Read workers and shifts. |
| `WORKFORCE_WRITE` | Manage worker profiles, shifts, and attendance. |
| `TASKS_WRITE` | Create, dispatch, and cancel tasks, and complete any task. |
| `TASKS_EXECUTE` | Complete a task assigned to the signed-in worker. Dispatch is what starts a task. |
| `SECURITY_WRITE` | Save roles, create workers, change a worker's role or active state, and link or disable identities. |
| `DISPATCH_OVERRIDE` | Pass over a preferred parking spot, with a reason; it never bypasses database safety constraints. |
| `AUDIT_READ` | Not delivered. Intended for bounded search and export of audit events. |

`GET /api/v1/session` omits `SECURITY_WRITE`, `FUEL_ADJUST`, `TASKS_EXECUTE`, and `DISPATCH_OVERRIDE`, because the published `v1` contract closes its capability list. The server still enforces them.

### 4.2 Initial role/capability matrix

`✓` means the migration-seeded role has the capability. No client may add capabilities to a role.

| Capability | `ADMINISTRATOR` | `DISPATCHER` | `FUEL_MANAGER` | `WORKFORCE_MANAGER` | `OPERATOR` | `VIEWER` |
| --- | :---: | :---: | :---: | :---: | :---: | :---: |
| `AIRCRAFT_READ` | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ |
| `PARKING_READ` | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ |
| `VISITS_READ` | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ |
| `SERVICES_READ` | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ |
| `FLEET_READ` | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ |
| `FUEL_READ` | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ |
| `TASKS_READ` | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ |
| `OPERATIONS_READ` | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ |
| `ADMINISTRATION_READ` | ✓ |  |  |  |  |  |
| `ADMINISTRATION_WRITE` | ✓ |  |  |  |  |  |
| `AIRCRAFT_WRITE` | ✓ | ✓ |  |  |  |  |
| `PARKING_WRITE` | ✓ | ✓ |  |  |  |  |
| `VISITS_WRITE` | ✓ | ✓ |  |  |  |  |
| `SERVICES_WRITE` | ✓ | ✓ |  |  |  |  |
| `FLEET_WRITE` | ✓ |  |  |  |  |  |
| `FUEL_WRITE` | ✓ |  | ✓ |  | ✓ |  |
| `FUEL_ADJUST` | ✓ |  | ✓ |  |  |  |
| `WORKFORCE_READ` | ✓ |  |  | ✓ |  |  |
| `WORKFORCE_WRITE` | ✓ |  |  | ✓ |  |  |
| `TASKS_WRITE` | ✓ | ✓ |  | ✓ |  |  |
| `TASKS_EXECUTE` | ✓ | ✓ | ✓ | ✓ | ✓ |  |
| `SECURITY_WRITE` | ✓ |  |  |  |  |  |
| `DISPATCH_OVERRIDE` | ✓ | ✓ |  |  |  |  |
| `AUDIT_READ` (not delivered) |  |  |  |  |  |  |

`OPERATOR` covers line-service and fueling work for the MVP. Narrower site-specific roles, for example to separate fuel duties, need a migration that grants their capabilities. When `AUDIT_READ` is delivered, `ADMINISTRATOR` and `FUEL_MANAGER` are meant to hold it, with `FUEL_MANAGER` limited to inventory-related event categories. Only `ADMINISTRATOR` holds `SECURITY_WRITE`. At least two administrators are recommended after bootstrap so loss of one identity does not prevent recovery.

Sensitive application commands require both the capability and their normal domain preconditions. A worker who holds `TASKS_EXECUTE` but not `TASKS_WRITE` completes only tasks assigned to them; completing a service-backed task completes its service request, which they cannot start or complete directly. A fuel movement records the signed-in worker, and the caller cannot name another.

## 5. Request and browser protections

| Control | Requirement |
| --- | --- |
| CORS | The backend allowlists exact configured HTTPS origins. Credentialed requests are permitted only for those origins. Wildcards, reflected origins, and broad subdomain patterns are forbidden. |
| CSRF | Unsafe cookie-authenticated methods require, in a custom header, an unguessable CSRF token derived from the session value with a keyed hash, and an allowlisted `Origin`. `GET /api/v1/session` returns the token, which is not authentication material. The token changes when the session value is rotated. Safe methods must not mutate state. |
| Input handling | Apply the parsing, body-size, unknown-property, DTO, domain, and persistence validation layers in the [API contract](api-contract.md). Use parameterized SQL/ORM bindings. Uploaded files and rich HTML are not MVP inputs. |
| Rate limits | In the backend, limit login starts/callback failures to 10 per account-and-IP pair per 15 minutes and 60 per IP per 15 minutes. Apply a default authenticated API budget of 300 requests per worker per minute, with stricter endpoint-specific limits for expensive exports. Return `429` and `Retry-After`; never reveal whether an identity is linked. |
| Security headers | Send HSTS after HTTPS is established, `Content-Security-Policy` with `default-src 'self'` and narrow explicit exceptions, `frame-ancestors 'none'`, `object-src 'none'`, `base-uri 'self'`, `form-action 'self'`, `X-Content-Type-Options: nosniff`, `Referrer-Policy: no-referrer`, and a restrictive `Permissions-Policy`. Do not depend on obsolete `X-XSS-Protection`. The frontend's Material UI styles are injected at runtime, so the policy as written would block them. The `style-src` choice, an inline-style exception or a nonce, is open in [issue #110](https://github.com/ecillie/fbo-operations-platform/issues/110); `script-src` stays strict. |
| Caching | Authentication responses and protected representations containing worker, customer, operational, or inventory data use `Cache-Control: no-store`. Static hashed assets may be cached immutably. |
| Error behavior | `401` means missing, invalid, expired, or revoked authentication; `403` means an authenticated worker lacks capability. Responses and logs do not expose provider tokens, session values, raw SQL, stack traces, or whether an unlinked subject exists. |

Rate limits are defense in depth, not authorization. Thresholds are initial values and may be tuned from observed normal traffic without weakening brute-force protection.

## 6. Credentials, secrets, personal data, and logs

- OIDC client credentials, database passwords, and cookie/hash keys are supplied through environment variables, locally from an uncommitted `.env`. They are never committed, placed in frontend build variables, or printed.
- Key rotation supports an overlap of current and next key where the protocol permits. A suspected disclosure triggers immediate rotation and, when relevant, session revocation.
- Database accounts are separated into migration and application roles, as described in the [backend guide](../backend/README.md#migrations-and-database-identities).
- Customer contact data, aircraft ownership/operator relationships, worker contact data, schedules, attendance, and identity links are personal or sensitive operational data. Authorization and bounded exports protect them.
- Diagnostic logs use allowlisted structured fields ([backend guide](../backend/README.md#logging-and-correlation-ids)). The formatter drops message arguments, exception messages, and every field not on the allowlist, and drops the message text of framework and library lines, which keep only exception class names, stack frames, and the SQLSTATE of a database failure. They never contain raw request/response bodies, authorization/cookie headers, OIDC claims, session IDs, secret values, complete database URLs, or unnecessary contact data.
- Local development and CI use synthetic data only.

## 7. Security audit events

Audit events are structured application records persisted separately from diagnostic logs. They are append-only to the application account and include a unique event ID, UTC time, category/action, result, request ID, actor worker ID when known, provider issuer/subject hash for authentication events, target type/ID, source network classification, safe changed-field names, required reason, and safe error code. Before/after values are recorded only from an explicit allowlist and never include secrets or contact fields.

Every capability refusal is recorded once as a `denied` event naming the missing capability, for HTTP and direct service calls alike. If that event cannot be stored, the failure is logged and the caller still receives the refusal.

Required event families are (section 10.1 lists what is not delivered):

- authentication success/failure, logout, session creation/rotation/revocation, and attempts by inactive or unlinked identities;
- authorization denials for protected actions and all uses of `DISPATCH_OVERRIDE`;
- fuel receipts, paired transfers, dispenses, and especially adjustments, linked to immutable ledger identifiers;
- role/capability changes, identity linking/unlinking, worker activation/deactivation, administrator bootstrap, and session revocation;
- airport/reference configuration changes and migration execution; and
- audit searches/exports and changes to log, retention, or security configuration.

Authentication failures without a worker mapping use a keyed one-way subject fingerprint so repeated attempts can be correlated without storing raw claims in ordinary logs. Audit writes participate in the business transaction when they describe a committed application change; a failed authorization attempt is recorded in its own bounded transaction. Failure to persist a required success audit event fails the sensitive command. Audit records are retained online for at least 365 days for the MVP; immutable domain history such as the fuel ledger follows its longer business retention.

## 8. Threat model

| Threat and boundary | Example | Required mitigations | Residual risk / response |
| --- | --- | --- | --- |
| Identity spoofing at browser–IdP–backend boundary | Stolen code, forged token, login CSRF, or mutable email used as identity | TLS, code flow with PKCE, state/nonce, exact issuer/audience/signature validation, single-use callback state, stable `sub`, short callback lifetime | Compromised IdP account can authenticate; provider MFA and local session revocation are operational requirements. |
| Session theft or fixation | XSS reads a bearer token or attacker fixes a session ID | Opaque HttpOnly Secure host cookie, no browser token storage, rotation after login/privilege events, CSP, no-store responses, server-side revocation | A compromised device can act until revocation/expiry; user and admin session-revocation controls are required. |
| CSRF and cross-origin abuse | Malicious site submits a fuel adjustment using ambient cookies | SameSite cookie, exact-origin validation, CSRF token derived from the session value, narrow CORS, unsafe methods only for writes | Browser/provider defects remain; auditing denied attempts is deferred (section 10). |
| Privilege escalation | Client supplies actor ID/role, stale role persists, or an admin grants excessive access | Server-derived actor, live active-worker/capability lookup, capability checks in application services, audited admin changes, least-privilege seed matrix | Legitimate administrator misuse is possible; audit review and two-administrator practice reduce risk. |
| Injection or malformed input | Crafted filters, JSON, identifiers, or text reach SQL/logs | Bounded DTOs, allowlisted sort/filter fields, parameterized access, output encoding, log-safe structured fields, body limits | New parsers/dependencies can introduce flaws; CI scanning and security review apply. |
| Transaction tampering or replay | Replayed dispense, split transfer, conflicting dispatch | Opaque session actor, idempotency contract, atomic transactions, row locks, database constraints, append-only ledger, audit link | Physical fuel movement may precede failed recording; reconcile with a reasoned compensating entry. |
| Information disclosure | Logs, errors, or test data expose PII/secrets | Redaction allowlists, generic errors, uncommitted secrets, synthetic test data | Authorized insiders retain necessary access; access and export events are audited. |
| Denial of service | Login flood, unbounded query, slow request exhausts DB pool | Backend rate limits, bounded pages/exports, timeouts, body limits, small connection pool, health isolation | One instance is one failure domain; resilience is out of MVP scope. |
| Repudiation | User denies an override, role change, or inventory adjustment | Trusted session actor, request IDs, append-only audit event, required reason, ledger linkage, UTC timestamp | Shared provider accounts destroy accountability and are prohibited. |
| Supply-chain compromise | Malicious dependency or leaked CI token | Lockfiles, least-privilege CI, dependency/license/secret scanning, protected branches, short-lived GitHub App tokens | Zero-day risk remains; leave the release PR unmerged and rotate credentials. |

## 9. Secure administrator bootstrap

Normal login cannot auto-provision the first administrator. An operator with identity-provider administration authority performs this one-time sequence:

1. Create a named, MFA-protected individual account in the approved OIDC provider and obtain its exact issuer and `sub` through a provider-admin view or a one-time authenticated bootstrap inspection command. Do not use a shared account.
2. Run the backend's non-HTTP `admin-bootstrap` command on the host running the backend. Supply issuer, subject, worker name, and contact fields through interactive input or protected runtime files; no credential is committed or passed in a shell history.
3. The command acquires a database advisory lock and succeeds only when no enabled worker identity and no `ADMINISTRATOR` assignment exist. In one transaction it creates the active worker, exact identity link, administrator role assignment, and bootstrap audit event.
4. The operator signs in normally, creates and verifies a second administrator, then disables bootstrap execution through configuration. Subsequent administration uses audited application workflows.

Re-running bootstrap after an administrator exists fails closed.

## 10. Verification and ownership

Issue #13 tests token validation, state/nonce/PKCE failure, unlinked and inactive workers, session expiry/rotation/revocation, logout, CSRF, `401`, and first-admin exclusivity. Issue #85 tests `403`, every seeded role boundary, live role changes, and inactive workers; #86 tests rate limits. Each feature issue tests its required audit events. Issue #87 enforces secret, dependency, and source scanning, and `checks.yml` keeps least-privilege workflow permissions.

### 10.1 Delivered and deferred

The sections above are the MVP requirements. Issue #13 delivers these:

- OIDC sign-in with PKCE, and identity links to active workers;
- server-side sessions with idle and absolute expiry, rotation, the five-session limit, and revocation on logout, worker deactivation, or identity disablement;
- CSRF and exact-origin checks on unsafe requests, and application logout;
- audit events for sign-in success and failure, sign-out, session creation, rotation, and revocation, identity linking and disabling, and administrator bootstrap; and
- the one-time `admin-bootstrap` command ([backend guide](../backend/README.md#create-the-first-administrator)).

Issue #85 delivers these:

- the seeded capability records of section 4, read on every request;
- the `SECURITY_WRITE` and reason requirement for role, worker-role, active-state, and identity changes, and the last-administrator guard;
- audit events for worker creation, role creation and change, worker role change, activation, and deactivation;
- audit events for capability refusals; and
- completion of only their own tasks by workers without `TASKS_WRITE`, and fuel movements recorded against the signed-in worker.

The HTTP routes are unchanged: role, worker, and identity administration exist only as application services.

Issue #15 delivers the [customer, aircraft, and catalog routes](api-contract.md#56-customers-aircraft-and-reference-catalogs), and audit events for every successful create, update, deactivation, and activation through them.

Issue #16 delivers the [parking routes](api-contract.md#57-parking), and audit events for every successful parking change through them:

- areas: `PARKING_AREA_CREATE`, `PARKING_AREA_UPDATE`, `PARKING_AREA_DEACTIVATE`, and `PARKING_AREA_ACTIVATE`;
- spots: `PARKING_SPOT_CREATE`, `PARKING_SPOT_UPDATE`, `PARKING_SPOT_TAKE_OUT_OF_SERVICE`, and `PARKING_SPOT_RETURN_TO_SERVICE`; and
- preferences: `PARKING_AREA_PREFERENCE_SAVE`, `PARKING_AREA_PREFERENCE_REMOVE`, `PARKING_SPOT_PREFERENCE_SAVE`, and `PARKING_SPOT_PREFERENCE_REMOVE`.

Deactivating an area and taking a spot out of service record the reason when one is given. Notes are never stored in an audit event; a change to them is only named.

Issue #17 delivers `DISPATCH_OVERRIDE`, and audit events for every successful visit change:

- visits: `VISIT_CREATE`, `VISIT_UPDATE`, `VISIT_MARK_INBOUND`, `VISIT_ARRIVE`, `VISIT_ASSIGN_PARKING`, `VISIT_DEPART`, and `VISIT_CANCEL`; and
- parking overrides: `PARKING_OVERRIDE`, written with the reason next to the arrival or parking event.

Cancelling a visit records the reason when one is given.

Issue #18 delivers the [service routes](api-contract.md#59-services), and audit events for every successful service change:

- service types: `SERVICE_TYPE_CREATE`, `SERVICE_TYPE_UPDATE`, `SERVICE_TYPE_DEACTIVATE`, and `SERVICE_TYPE_ACTIVATE`; and
- service requests: `SERVICE_REQUEST_CREATE`, `SERVICE_REQUEST_UPDATE`, `SERVICE_REQUEST_START`, `SERVICE_REQUEST_COMPLETE`, and `SERVICE_REQUEST_CANCEL`.

An attempt refused for a missing capability is recorded under the name of its action. A request that a task moves is recorded with the person who acted on the task. Deactivating an active type and cancelling a request directly record the reason when one is given. Notes are never stored in an audit event; a change to them is only named.

These are not delivered:

| Deferred | Current behavior |
| --- | --- |
| A worker viewing and revoking their own sessions, and administrator "revoke sessions" | No endpoint. Sessions end through logout, deactivation, identity disablement, the limit, or expiry. |
| Cleanup of expired and revoked session rows | The rows are refused but kept. |
| Auditing of denied CSRF attempts | Refused with `403` and not recorded in `audit_events`. |
| `AUDIT_READ`, audit search and export | No capability or interface exists. |
| Changing capability mappings in the application | Grants change only by migration, which is recorded as `MIGRATION_APPLY`. A role saved by a service has no capabilities. |
| Audit events for fuel movements, and for other reference configuration, such as vehicles and fuel tanks | The changes are not recorded in `audit_events`. |
| Rate limiting (#86) | No limits are applied. |
| Provider logout link | Logout ends only the application session. |
| Administration workflows for roles, workers, identity links, and further administrators | No HTTP route exists, so the second administrator of section 9 cannot yet be added through the application. |

A change to identity placement, browser token exposure, session storage, bootstrap, or capability semantics updates this document and its threat model in the same pull request.
