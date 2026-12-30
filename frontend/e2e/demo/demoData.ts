// The demo data, created through the API as the app would. Every record is looked up by a fixed
// name or code and created only when it is missing; a record that is already there is never changed.
import { randomUUID } from 'node:crypto';

import { type APIRequestContext, type APIResponse, test } from '@playwright/test';

import { writeHeaders } from '../support/catalog';
import { administrator, signIn } from '../support/users';

const customers = ['Demo Air Charter', 'Demo Flying Club'] as const;

const manufacturer = 'Demo Aircraft Works';

const models = {
  JET: { modelName: 'Demo Jet', fuelTypeCode: 'JET_A' },
  TURBOPROP: { modelName: 'Demo Turboprop', fuelTypeCode: 'JET_A' },
  PISTON: { modelName: 'Demo Piston', fuelTypeCode: 'AVGAS_100LL' },
} as const;

type Category = keyof typeof models;

// Parents come before their children.
const areas = [
  { code: 'DEMO', parentAreaCode: null, name: 'Demo ramp' },
  { code: 'DEMO-APRON', parentAreaCode: 'DEMO', name: 'Demo apron' },
  { code: 'DEMO-HANGAR', parentAreaCode: 'DEMO', name: 'Demo hangar' },
];

const spots = [
  { code: 'DEMO-A1', areaCode: 'DEMO-APRON', name: 'Demo apron 1' },
  { code: 'DEMO-A2', areaCode: 'DEMO-APRON', name: 'Demo apron 2' },
  { code: 'DEMO-A3', areaCode: 'DEMO-APRON', name: 'Demo apron 3' },
  { code: 'DEMO-H1', areaCode: 'DEMO-HANGAR', name: 'Demo hangar 1' },
  { code: 'DEMO-H2', areaCode: 'DEMO-HANGAR', name: 'Demo hangar 2' },
];

const preferences: { areaCode: string; categoryCode: Category; rank: number }[] = [
  { areaCode: 'DEMO-HANGAR', categoryCode: 'JET', rank: 10 },
  { areaCode: 'DEMO-APRON', categoryCode: 'PISTON', rank: 10 },
  { areaCode: 'DEMO-APRON', categoryCode: 'TURBOPROP', rank: 20 },
];

type Status = 'EXPECTED' | 'INBOUND' | 'ON_RAMP' | 'DEPARTED' | 'CANCELLED';

interface DemoAircraft {
  tailNumber: string;
  category: Category;
  owner: (typeof customers)[number];
  /** The status its visit ends in. */
  status: Status;
  /** The estimated times of the visit, in hours from now. */
  arrives: number;
  departs: number;
}

// The departed visit comes before those that stay, so that its spot is free again for them.
const fleet: DemoAircraft[] = [
  {
    tailNumber: 'N901DM',
    category: 'JET',
    owner: 'Demo Air Charter',
    status: 'DEPARTED',
    arrives: -26,
    departs: -2,
  },
  {
    tailNumber: 'N902DM',
    category: 'JET',
    owner: 'Demo Air Charter',
    status: 'ON_RAMP',
    arrives: -3,
    departs: 24,
  },
  {
    tailNumber: 'N903DM',
    category: 'PISTON',
    owner: 'Demo Flying Club',
    status: 'ON_RAMP',
    arrives: -2,
    departs: 6,
  },
  {
    tailNumber: 'N904DM',
    category: 'TURBOPROP',
    owner: 'Demo Air Charter',
    status: 'INBOUND',
    arrives: 1,
    departs: 28,
  },
  {
    tailNumber: 'N905DM',
    category: 'PISTON',
    owner: 'Demo Flying Club',
    status: 'EXPECTED',
    arrives: 24,
    departs: 48,
  },
  {
    tailNumber: 'N906DM',
    category: 'TURBOPROP',
    owner: 'Demo Flying Club',
    status: 'CANCELLED',
    arrives: 72,
    departs: 96,
  },
];

const hoursFromNow = (hours: number) => new Date(Date.now() + hours * 3_600_000).toISOString();

/** A step of the run, whose name leads the error that stops it. */
function step<Result>(name: string, body: () => Promise<Result>): Promise<Result> {
  return test.step(name, async () => {
    try {
      return await body();
    } catch (error) {
      const reason = error instanceof Error ? error.message : String(error);
      throw new Error(`Stopped at the step "${name}": ${reason}`, { cause: error });
    }
  });
}

async function answer<Body>(response: APIResponse): Promise<Body> {
  if (!response.ok()) {
    throw new Error(`${response.url()} answered ${response.status()}: ${await response.text()}`);
  }
  return (await response.json()) as Body;
}

/** The API of a signed-in administrator. */
async function apiOf(request: APIRequestContext) {
  const headers = await writeHeaders(request);

  return {
    /** One record by its key, or undefined when there is none. */
    async find<Data>(path: string): Promise<Data | undefined> {
      const response = await request.get(path);
      if (response.status() === 404) {
        return undefined;
      }
      return (await answer<{ data: Data }>(response)).data;
    },

    /** Every entry of a paged list. */
    async list<Data>(path: string, params: Record<string, string | boolean>): Promise<Data[]> {
      const all: Data[] = [];
      for (let page = 0, pages = 1; page < pages; page++) {
        const body = await answer<{ data: Data[]; page: { totalPages: number } }>(
          await request.get(path, { params: { ...params, page, size: 100 } }),
        );
        all.push(...body.data);
        pages = body.page.totalPages;
      }
      return all;
    },

    async post<Data>(path: string, data: object): Promise<Data> {
      const response = await request.post(path, { headers, data });
      return (await answer<{ data: Data }>(response)).data;
    },

    /** A write of a visit, each of which is a new command with a key of its own. */
    async command<Data>(path: string, data?: object): Promise<Data> {
      const response = await request.post(path, {
        headers: { ...headers, 'Idempotency-Key': randomUUID() },
        data,
      });
      return (await answer<{ data: Data }>(response)).data;
    },

    async put(path: string, data: object): Promise<void> {
      await answer(await request.put(path, { headers, data }));
    },
  };
}

test('demo data', async ({ page, baseURL }) => {
  const created: string[] = [];
  const present: string[] = [];
  const skipped: string[] = [];

  await step('open the app', async () => {
    const notAnswering = `the app does not answer at ${baseURL}, start it first`;
    const response = await page.request.get('/api/v1/session').catch((error: unknown) => {
      throw new Error(notAnswering, { cause: error });
    });
    if (response.status() >= 500) {
      throw new Error(`${notAnswering} (its API answered ${response.status()})`);
    }
  });

  await step('sign in as the local test administrator', async () => {
    await page.goto('/');
    await signIn(page, administrator);
  });

  const api = await step('read the session', () => apiOf(page.request));

  async function ensure(label: string, key: string, collection: string, data: object) {
    if (await api.find(key)) {
      present.push(label);
    } else {
      await api.post(collection, data);
      created.push(label);
    }
  }

  const customerIds = await step('create the customers', async () => {
    const ids = new Map<string, string>();
    for (const name of customers) {
      // q matches parts of names, and no two customers have names differing only in letter case.
      const matches = await api.list<{ customerId: string; name: string }>('/api/v1/customers', {
        q: name,
      });
      let customer = matches.find((match) => match.name.toLowerCase() === name.toLowerCase());
      if (customer) {
        present.push(`customer ${name}`);
      } else {
        customer = await api.post<{ customerId: string; name: string }>('/api/v1/customers', {
          name,
          phone: null,
          email: null,
          notes: null,
        });
        created.push(`customer ${name}`);
      }
      ids.set(name, customer.customerId);
    }
    return ids;
  });

  await step('create the manufacturer and its models', async () => {
    const collection = '/api/v1/aircraft-manufacturers';
    const key = `${collection}/${encodeURIComponent(manufacturer)}`;
    await ensure(`manufacturer ${manufacturer}`, key, collection, { name: manufacturer });
    for (const [categoryCode, { modelName }] of Object.entries(models)) {
      await ensure(
        `model ${modelName}`,
        `${key}/models/${encodeURIComponent(modelName)}`,
        `${key}/models`,
        { modelName, aircraftCategoryCode: categoryCode, icaoTypeCode: null },
      );
    }
  });

  await step('create the aircraft', async () => {
    for (const { tailNumber, category, owner } of fleet) {
      await ensure(`aircraft ${tailNumber}`, `/api/v1/aircraft/${tailNumber}`, '/api/v1/aircraft', {
        tailNumber,
        manufacturerName: manufacturer,
        modelName: models[category].modelName,
        operationTypeCode: 'GENERAL_AVIATION',
        fuelTypeCode: models[category].fuelTypeCode,
        ownerCustomerId: customerIds.get(owner),
        operatorCustomerId: null,
        notes: null,
      });
    }
  });

  await step('create the parking areas', async () => {
    for (const area of areas) {
      await ensure(
        `area ${area.code}`,
        `/api/v1/parking-areas/${area.code}`,
        '/api/v1/parking-areas',
        { ...area, notes: null },
      );
    }
  });

  await step('create the parking spots', async () => {
    for (const spot of spots) {
      await ensure(
        `spot ${spot.code}`,
        `/api/v1/parking-spots/${spot.code}`,
        '/api/v1/parking-spots',
        { ...spot, notes: null },
      );
    }
  });

  await step('create the parking preferences', async () => {
    for (const { areaCode, categoryCode, rank } of preferences) {
      const path = `/api/v1/parking-areas/${areaCode}/preferences`;
      const ranked = await api.find<{ categoryCode: string }[]>(path);
      const label = `preference of ${areaCode} for ${categoryCode}`;
      if (ranked?.some((preference) => preference.categoryCode === categoryCode)) {
        present.push(label);
      } else {
        await api.put(`${path}/${categoryCode}`, { rank });
        created.push(label);
      }
    }
  });

  /** A free demo spot, one preferred for the category when there is such a one. */
  async function freeDemoSpot(categoryCode: string): Promise<string | undefined> {
    const filters: Record<string, string | boolean>[] = [
      { available: true, preferredForCategory: categoryCode },
      { available: true },
    ];
    for (const filter of filters) {
      const free = await api.list<{ code: string }>('/api/v1/parking-spots', filter);
      const spot = free.find(({ code }) => spots.some((demo) => demo.code === code));
      if (spot) {
        return spot.code;
      }
    }
    return undefined;
  }

  for (const { tailNumber, status, arrives, departs } of fleet) {
    await step(`create the ${status} visit of ${tailNumber}`, async () => {
      const visits = await api.list<{ status: Status }>('/api/v1/aircraft-visits', { tailNumber });
      if (visits.length > 0) {
        // A visit that a stopped run left halfway is not continued.
        const statuses = visits.map((visit) => visit.status).join(', ');
        present.push(`visit of ${tailNumber} (${statuses}), left as it is`);
        return;
      }
      const stored = await api.find<{ aircraft: { active: boolean }; category: { code: string } }>(
        `/api/v1/aircraft/${tailNumber}`,
      );
      if (!stored?.aircraft.active) {
        skipped.push(`${status} visit of ${tailNumber}: the aircraft is not active`);
        return;
      }
      // Chosen before the visit is created, so that a skipped visit leaves nothing halfway.
      const needsSpot = status === 'ON_RAMP' || status === 'DEPARTED';
      const parkingSpotCode = needsSpot ? await freeDemoSpot(stored.category.code) : undefined;
      if (needsSpot && !parkingSpotCode) {
        skipped.push(`${status} visit of ${tailNumber}: no demo spot is free`);
        return;
      }

      const { visitId } = await api.command<{ visitId: string }>('/api/v1/aircraft-visits', {
        tailNumber,
        estimatedArrivalAt: hoursFromNow(arrives),
        estimatedDepartureAt: hoursFromNow(departs),
        notes: null,
      });
      const visit = `/api/v1/aircraft-visits/${visitId}`;
      if (status === 'CANCELLED') {
        await api.command(`${visit}/cancellation`, { reason: 'Demo data' });
      } else if (status !== 'EXPECTED') {
        await api.command(`${visit}/inbound`);
      }
      if (parkingSpotCode) {
        await api.command(`${visit}/arrival`, {
          // A past estimate is when it arrived; an actual time may not lie in the future.
          actualArrivalAt: hoursFromNow(arrives),
          parkingSpotCode,
          // Needed when the spot passes over a free preferred one, and otherwise not kept.
          overrideReason: 'Demo data',
        });
      }
      if (status === 'DEPARTED') {
        await api.command(`${visit}/departure`, { actualDepartureAt: hoursFromNow(departs) });
      }
      created.push(`${status} visit of ${tailNumber}`);
    });
  }

  console.log(`\nCreated:\n  ${created.join('\n  ') || 'nothing'}`);
  console.log(`\nThere already:\n  ${present.join('\n  ') || 'nothing'}`);
  if (skipped.length > 0) {
    console.log(`\nSkipped:\n  ${skipped.join('\n  ')}`);
  }
});
