// The customers, aircraft, parking and visits a test needs, created through the API as the app
// would.
import { randomUUID } from 'node:crypto';

import type { APIRequestContext, Page } from '@playwright/test';

import { administrator, signIn } from './users';

// The fuel of each seeded aircraft category.
const fuelTypeOf = {
  JET: 'JET_A',
  TURBOPROP: 'JET_A',
  PISTON: 'AVGAS_100LL',
  HELICOPTER: 'JET_A',
} as const;

export interface NewAircraft {
  /** Must not be in use yet. */
  tailNumber: string;
  categoryCode: keyof typeof fuelTypeOf;
}

export interface CreatedCatalog {
  customerId: string;
  customerName: string;
  manufacturerName: string;
  aircraft: NewAircraft[];
}

/**
 * The headers that a write of the request context's session needs.
 *
 * @param request the request context of a signed-in worker, such as `page.request`
 */
export async function writeHeaders(request: APIRequestContext) {
  const session = await request.get('/api/v1/session');
  if (!session.ok()) {
    throw new Error(`Reading the session answered ${session.status()}`);
  }
  const { csrfToken } = ((await session.json()) as { data: { csrfToken: string } }).data;
  return { 'X-CSRF-Token': csrfToken, Origin: new URL(session.url()).origin };
}

/**
 * Posts one new command and returns the `data` of its answer. Each call sends an Idempotency-Key of
 * its own, which the operations that take none ignore.
 *
 * @param request the request context of a signed-in worker, such as `page.request`
 */
export async function create<Created>(
  request: APIRequestContext,
  path: string,
  data?: object,
): Promise<Created> {
  const headers = { ...(await writeHeaders(request)), 'Idempotency-Key': randomUUID() };
  const response = await request.post(path, { headers, data });
  if (!response.ok()) {
    throw new Error(`POST ${path} answered ${response.status()}: ${await response.text()}`);
  }
  return ((await response.json()) as { data: Created }).data;
}

/**
 * Creates one customer and the aircraft it owns, with a manufacturer and models of their own, so
 * that nothing has to be absent from the database but the tail numbers.
 *
 * @param request the request context of a signed-in administrator, such as `page.request`
 */
export async function createAircraft(
  request: APIRequestContext,
  aircraft: NewAircraft[],
): Promise<CreatedCatalog> {
  const suffix = randomUUID().slice(0, 8);
  const customerName = `Test Customer ${suffix}`;
  const manufacturerName = `Test Manufacturer ${suffix}`;
  const { customerId } = await create<{ customerId: string }>(request, '/api/v1/customers', {
    name: customerName,
    phone: null,
    email: null,
    notes: null,
  });
  await create(request, '/api/v1/aircraft-manufacturers', { name: manufacturerName });

  const models = `/api/v1/aircraft-manufacturers/${encodeURIComponent(manufacturerName)}/models`;
  for (const categoryCode of new Set(aircraft.map((one) => one.categoryCode))) {
    await create(request, models, {
      modelName: `Test ${categoryCode}`,
      aircraftCategoryCode: categoryCode,
      icaoTypeCode: null,
    });
  }

  const created: NewAircraft[] = [];
  for (const { tailNumber, categoryCode } of aircraft) {
    const stored = await create<{ tailNumber: string }>(request, '/api/v1/aircraft', {
      tailNumber,
      manufacturerName,
      modelName: `Test ${categoryCode}`,
      operationTypeCode: 'GENERAL_AVIATION',
      fuelTypeCode: fuelTypeOf[categoryCode],
      ownerCustomerId: customerId,
      operatorCustomerId: null,
      notes: null,
    });
    created.push({ tailNumber: stored.tailNumber, categoryCode });
  }

  return { customerId, customerName, manufacturerName, aircraft: created };
}

/**
 * Signs the administrator in and creates the aircraft. The page must have no session yet, and
 * stays signed in.
 */
export async function signInAndCreateAircraft(
  page: Page,
  aircraft: NewAircraft[],
): Promise<CreatedCatalog> {
  await page.goto('/');
  await signIn(page, administrator);
  return createAircraft(page.request, aircraft);
}

/** One area with the spots A1 and A2. */
export async function createRamp(request: APIRequestContext): Promise<void> {
  await create(request, '/api/v1/parking-areas', {
    code: 'RAMP',
    parentAreaCode: null,
    name: 'Main ramp',
    notes: null,
  });
  for (const [code, name] of [
    ['A1', 'Stand one'],
    ['A2', 'Stand two'],
  ]) {
    await create(request, '/api/v1/parking-spots', {
      code,
      areaCode: 'RAMP',
      name,
      notes: null,
    });
  }
}

/**
 * A visit of the aircraft, marked inbound. Returns its ID. `createInboundVisit` of `ramp.ts` takes
 * the same steps on screen.
 */
export async function createInboundVisit(
  request: APIRequestContext,
  tailNumber: string,
): Promise<string> {
  const { visitId } = await create<{ visitId: string }>(request, '/api/v1/aircraft-visits', {
    tailNumber,
    estimatedArrivalAt: '2031-03-10T10:00:00Z',
    estimatedDepartureAt: '2031-03-11T10:00:00Z',
    notes: null,
  });
  await create(request, `/api/v1/aircraft-visits/${visitId}/inbound`);
  return visitId;
}
