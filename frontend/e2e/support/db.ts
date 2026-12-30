// SQL for what no endpoint offers: the states a test sets up and the arrivals it counts. Each write
// mirrors what the backend services write, but adds no audit event, because no screen reads them.
import { execFileSync } from 'node:child_process';

import { administrator, type TestUser } from './users';

export type Role =
  'ADMINISTRATOR' | 'DISPATCHER' | 'FUEL_MANAGER' | 'WORKFORCE_MANAGER' | 'OPERATOR' | 'VIEWER';

const workerOf = `(SELECT worker_id FROM worker_identities WHERE subject = :'subject')`;

// Runs in this repository's compose project only, in one transaction. Returns the selected rows.
function sql(statements: string, variables: Record<string, string>): string {
  const settings = Object.entries(variables).map(([name, value]) => `--set=${name}=${value}`);
  return execFileSync(
    'docker',
    [
      ...['compose', '--project-name', 'fbo-manager-backend', 'exec', '-T', 'postgres'],
      ...['sh', '-c', 'exec psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" "$@"', 'psql'],
      ...['--no-psqlrc', '--quiet', '--tuples-only', '--no-align', '--single-transaction'],
      '--set=ON_ERROR_STOP=1',
      ...settings,
    ],
    { input: statements, encoding: 'utf8' },
  ).trim();
}

// A helper that matched nothing would let a test pass without the state it asked for.
function change(statements: string, variables: Record<string, string>, failure: string): void {
  if (!sql(statements, variables)) {
    throw new Error(failure);
  }
}

/**
 * The known state: the bootstrapped administrator is the only worker, nobody has a session, no
 * airport is set up and there are no visits, spots, areas, aircraft or customers. The reference
 * lists stay. So do audit events, because the table is append-only. Tasks and service requests are
 * not deleted, so the reset fails on a visit that has one.
 */
export function resetDatabase(): void {
  // An area cannot be deleted while another names it as parent. Top-level areas cannot share a name,
  // checked row by row, so each gets one that no real area has.
  change(
    `DELETE FROM aircraft_visits;
     DELETE FROM parking_spot_preferences;
     DELETE FROM parking_spots;
     DELETE FROM parking_area_preferences;
     UPDATE parking_areas SET parent_area_code = NULL, name = 'reset ' || area_code;
     DELETE FROM parking_areas;
     DELETE FROM aircraft;
     DELETE FROM aircraft_models;
     DELETE FROM aircraft_manufacturers;
     DELETE FROM customers;
     DELETE FROM idempotency_records;
     DELETE FROM airport_settings;
     DELETE FROM application_sessions;
     DELETE FROM worker_identities WHERE subject <> :'subject';
     DELETE FROM workers WHERE worker_id NOT IN (SELECT worker_id FROM worker_identities);
     UPDATE worker_identities SET disabled_at = NULL WHERE subject = :'subject';
     UPDATE workers SET role_name = 'ADMINISTRATOR', is_active = TRUE
       WHERE worker_id = ${workerOf}
       RETURNING worker_id;`,
    { subject: administrator.subject },
    'The bootstrapped administrator is missing',
  );
}

/** Makes a realm user an active worker who can sign in. */
export function seedWorker(user: TestUser, role: Role): void {
  change(
    `WITH worker AS (
       INSERT INTO workers (role_name, first_name, last_name, email)
       VALUES (:'role', :'first', :'last', :'email')
       RETURNING worker_id
     )
     INSERT INTO worker_identities (worker_id, issuer, subject, updated_by_worker_id)
     SELECT worker.worker_id, admin.issuer, :'subject', admin.worker_id
     FROM worker, worker_identities AS admin
     WHERE admin.subject = :'administrator'
     RETURNING worker_id;`,
    {
      role,
      first: user.firstName,
      last: user.lastName,
      email: user.email,
      subject: user.subject,
      administrator: administrator.subject,
    },
    `Could not seed ${user.username}`,
  );
}

/** Changes a worker's role. Live sessions get a new cookie value on their next request. */
export function changeRole(user: TestUser, role: Role): void {
  change(
    `WITH changed AS (
       UPDATE workers SET role_name = :'role'
       WHERE worker_id = ${workerOf} AND role_name <> :'role'
         -- The service refuses to remove the last administrator who can sign in.
         AND (role_name <> 'ADMINISTRATOR' OR EXISTS (
           SELECT 1 FROM workers AS other JOIN worker_identities AS link USING (worker_id)
           WHERE other.role_name = 'ADMINISTRATOR' AND other.is_active
             AND link.disabled_at IS NULL AND other.worker_id <> workers.worker_id))
       RETURNING worker_id
     ), rotated AS (
       UPDATE application_sessions SET rotation_required = TRUE
       WHERE worker_id IN (SELECT worker_id FROM changed) AND revoked_at IS NULL
     )
     SELECT worker_id FROM changed;`,
    { subject: user.subject, role },
    `The role of ${user.username} did not change to ${role}`,
  );
}

/** Ages the worker's sessions past both the idle timeout and the absolute lifetime. */
export function expireSessions(user: TestUser): void {
  change(
    `UPDATE application_sessions
     SET created_at = created_at - INTERVAL '13 hours',
         issued_at = issued_at - INTERVAL '13 hours',
         last_used_at = last_used_at - INTERVAL '13 hours',
         absolute_expires_at = absolute_expires_at - INTERVAL '13 hours'
     WHERE worker_id = ${workerOf} AND revoked_at IS NULL
     RETURNING application_session_id;`,
    { subject: user.subject },
    `${user.username} has no session to expire`,
  );
}

export function revokeSessions(user: TestUser): void {
  change(
    `UPDATE application_sessions SET revoked_at = CURRENT_TIMESTAMP
     WHERE worker_id = ${workerOf} AND revoked_at IS NULL
     RETURNING application_session_id;`,
    { subject: user.subject },
    `${user.username} has no session to revoke`,
  );
}

/**
 * How many arrivals the API recorded for the visit. Counted in the audit events, because the visit
 * itself holds only its last arrival.
 */
export function countArrivals(visitId: string): number {
  return Number(
    sql(
      `SELECT count(*) FROM audit_events
       WHERE action = 'VISIT_ARRIVE' AND outcome = 'success' AND target_id = :'visit';`,
      { visit: visitId },
    ),
  );
}
