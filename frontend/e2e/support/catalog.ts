// The customers and aircraft a test needs, created through the API as the app would.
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
 * Creates one customer and the aircraft it owns, with a manufacturer and models of their own, so
 * that nothing has to be absent from the database but the tail numbers. None of these operations
 * takes an Idempotency-Key.
 *
 * @param request the request context of a signed-in administrator, such as `page.request`
 */
export async function createAircraft(
  request: APIRequestContext,
  aircraft: NewAircraft[],
): Promise<CreatedCatalog> {
  const headers = await writeHeaders(request);

  async function create<Created>(path: string, data: object): Promise<Created> {
    const response = await request.post(path, { headers, data });
    if (response.status() !== 201) {
      throw new Error(`POST ${path} answered ${response.status()}: ${await response.text()}`);
    }
    return ((await response.json()) as { data: Created }).data;
  }

  const suffix = randomUUID().slice(0, 8);
  const customerName = `Test Customer ${suffix}`;
  const manufacturerName = `Test Manufacturer ${suffix}`;
  const { customerId } = await create<{ customerId: string }>('/api/v1/customers', {
    name: customerName,
    phone: null,
    email: null,
    notes: null,
  });
  await create('/api/v1/aircraft-manufacturers', { name: manufacturerName });

  const models = `/api/v1/aircraft-manufacturers/${encodeURIComponent(manufacturerName)}/models`;
  for (const categoryCode of new Set(aircraft.map((one) => one.categoryCode))) {
    await create(models, {
      modelName: `Test ${categoryCode}`,
      aircraftCategoryCode: categoryCode,
      icaoTypeCode: null,
    });
  }

  const created: NewAircraft[] = [];
  for (const { tailNumber, categoryCode } of aircraft) {
    const stored = await create<{ tailNumber: string }>('/api/v1/aircraft', {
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
