import {
  type MutationOptions,
  type QueryClient,
  type QueryKey,
  QueryObserver,
} from '@tanstack/react-query';
import { http, HttpResponse } from 'msw';
import { describe, expect, it, onTestFinished, vi } from 'vitest';

import { type ApiClient, createApiClient, createQueryClient } from '../../api';
import { contractResponse } from '../../shared/testing/contract';
import {
  areaPreferencesResponse,
  areaResponse,
  spotPreferencesResponse,
  spotResponse,
} from '../../shared/testing/parking';
import {
  contractHandler,
  networkFailureHandler,
  offContractHandler,
  receivedRequests,
  server,
} from '../../shared/testing/server';
import {
  activateParkingAreaMutation,
  createParkingAreaMutation,
  createParkingSpotMutation,
  deactivateParkingAreaMutation,
  removeParkingAreaPreferenceMutation,
  removeParkingSpotPreferenceMutation,
  returnParkingSpotToServiceMutation,
  saveParkingAreaPreferenceMutation,
  saveParkingSpotPreferenceMutation,
  takeParkingSpotOutOfServiceMutation,
  updateParkingAreaMutation,
  updateParkingSpotMutation,
} from './mutations';
import { parkingAreaQuery, parkingKeys, parkingSpotQuery } from './queries';

const csrfToken = 'a'.repeat(64);
const { meta } = areaResponse;
const area = areaResponse.data;
const spot = spotResponse.data;
const [areaPreference] = areaPreferencesResponse.data;
const [spotPreference] = spotPreferencesResponse.data;
const savedAreaPreference = { ...areaPreference, rank: 5 };
const savedSpotPreference = { ...spotPreference, rank: 5 };
const otherPreference = { categoryCode: 'PISTON', rank: 3 };

const areaKeys = {
  tree: parkingKeys.areaTree(),
  area: parkingKeys.area(area.code),
  areaPreferences: parkingKeys.areaPreferences(area.code),
};
const spotKeys = {
  spotPage: parkingKeys.spotPage(undefined, 0),
  allSpots: parkingKeys.allSpots(),
  ranked: parkingKeys.rankedSpots('JET'),
  spot: parkingKeys.spot(spot.code),
  spotPreferences: parkingKeys.spotPreferences(spot.code),
};
const allKeys = { ...areaKeys, ...spotKeys, categories: parkingKeys.aircraftCategories() };

const areaChangeReads = Object.values({ ...areaKeys, ...spotKeys });
const spotChangeReads = Object.values(spotKeys);
const areaPreferenceChangeReads = [areaKeys.areaPreferences, ...spotChangeReads];

function run<Data, Variables>(
  cache: QueryClient,
  options: MutationOptions<Data, Error, Variables>,
  variables: Variables,
) {
  return cache.getMutationCache().build(cache, options).execute(variables);
}

interface Change {
  name: string;
  send: (client: ApiClient, cache: QueryClient) => Promise<unknown>;
  method: 'post' | 'put' | 'delete';
  path: string;
  url: string;
  status: number;
  answer?: unknown;
  body?: unknown;
  reads: readonly QueryKey[];
  cached: [QueryKey, unknown];
}

const areaBody = { parentAreaCode: null, name: 'Main apron', notes: null };
const spotBody = { areaCode: 'APRON-1', name: 'Stand A1', notes: null };
const keptArea: [QueryKey, unknown] = [areaKeys.area, area];
const keptSpot: [QueryKey, unknown] = [spotKeys.spot, spot];

const changes: Change[] = [
  {
    name: 'creating an area',
    send: (client, cache) =>
      run(cache, createParkingAreaMutation(client, cache), { code: 'apron-1', ...areaBody }),
    method: 'post',
    path: '/api/v1/parking-areas',
    url: '/api/v1/parking-areas',
    status: 201,
    answer: areaResponse,
    body: { code: 'apron-1', ...areaBody },
    reads: areaChangeReads,
    cached: keptArea,
  },
  {
    name: 'editing an area',
    send: (client, cache) =>
      run(cache, updateParkingAreaMutation(client, cache), {
        areaCode: area.code,
        body: areaBody,
      }),
    method: 'put',
    path: '/api/v1/parking-areas/{areaCode}',
    url: '/api/v1/parking-areas/APRON-1',
    status: 200,
    answer: areaResponse,
    body: areaBody,
    reads: areaChangeReads,
    cached: keptArea,
  },
  {
    name: 'closing an area',
    send: (client, cache) =>
      run(cache, deactivateParkingAreaMutation(client, cache), {
        areaCode: area.code,
        body: { reason: 'Resurfacing' },
      }),
    method: 'post',
    path: '/api/v1/parking-areas/{areaCode}/deactivate',
    url: '/api/v1/parking-areas/APRON-1/deactivate',
    status: 200,
    answer: areaResponse,
    body: { reason: 'Resurfacing' },
    reads: areaChangeReads,
    cached: keptArea,
  },
  {
    name: 'reopening an area',
    send: (client, cache) =>
      run(cache, activateParkingAreaMutation(client, cache), { areaCode: area.code }),
    method: 'post',
    path: '/api/v1/parking-areas/{areaCode}/activate',
    url: '/api/v1/parking-areas/APRON-1/activate',
    status: 200,
    answer: areaResponse,
    reads: areaChangeReads,
    cached: keptArea,
  },
  {
    name: 'creating a spot',
    send: (client, cache) =>
      run(cache, createParkingSpotMutation(client, cache), { code: 'a1', ...spotBody }),
    method: 'post',
    path: '/api/v1/parking-spots',
    url: '/api/v1/parking-spots',
    status: 201,
    answer: spotResponse,
    body: { code: 'a1', ...spotBody },
    reads: spotChangeReads,
    cached: keptSpot,
  },
  {
    name: 'editing a spot',
    send: (client, cache) =>
      run(cache, updateParkingSpotMutation(client, cache), {
        spotCode: spot.code,
        body: spotBody,
      }),
    method: 'put',
    path: '/api/v1/parking-spots/{spotCode}',
    url: '/api/v1/parking-spots/A1',
    status: 200,
    answer: spotResponse,
    body: spotBody,
    reads: spotChangeReads,
    cached: keptSpot,
  },
  {
    name: 'taking a spot out of service',
    send: (client, cache) =>
      run(cache, takeParkingSpotOutOfServiceMutation(client, cache), {
        spotCode: spot.code,
        body: { reason: null },
      }),
    method: 'post',
    path: '/api/v1/parking-spots/{spotCode}/take-out-of-service',
    url: '/api/v1/parking-spots/A1/take-out-of-service',
    status: 200,
    answer: spotResponse,
    body: { reason: null },
    reads: spotChangeReads,
    cached: keptSpot,
  },
  {
    name: 'returning a spot to service',
    send: (client, cache) =>
      run(cache, returnParkingSpotToServiceMutation(client, cache), { spotCode: spot.code }),
    method: 'post',
    path: '/api/v1/parking-spots/{spotCode}/return-to-service',
    url: '/api/v1/parking-spots/A1/return-to-service',
    status: 200,
    answer: spotResponse,
    reads: spotChangeReads,
    cached: keptSpot,
  },
  {
    name: 'setting a preference of an area',
    send: (client, cache) =>
      run(cache, saveParkingAreaPreferenceMutation(client, cache), {
        areaCode: area.code,
        categoryCode: 'JET',
        body: { rank: 5 },
      }),
    method: 'put',
    path: '/api/v1/parking-areas/{areaCode}/preferences/{categoryCode}',
    url: '/api/v1/parking-areas/APRON-1/preferences/JET',
    status: 200,
    answer: { data: savedAreaPreference, meta },
    body: { rank: 5 },
    reads: areaPreferenceChangeReads,
    cached: [areaKeys.areaPreferences, [otherPreference, savedAreaPreference]],
  },
  {
    name: 'removing a preference of an area',
    send: (client, cache) =>
      run(cache, removeParkingAreaPreferenceMutation(client, cache), {
        areaCode: area.code,
        categoryCode: 'JET',
      }),
    method: 'delete',
    path: '/api/v1/parking-areas/{areaCode}/preferences/{categoryCode}',
    url: '/api/v1/parking-areas/APRON-1/preferences/JET',
    status: 204,
    reads: areaPreferenceChangeReads,
    cached: [areaKeys.areaPreferences, [otherPreference]],
  },
  {
    name: 'setting a preference of a spot',
    send: (client, cache) =>
      run(cache, saveParkingSpotPreferenceMutation(client, cache), {
        spotCode: spot.code,
        categoryCode: 'JET',
        body: { rank: 5 },
      }),
    method: 'put',
    path: '/api/v1/parking-spots/{spotCode}/preferences/{categoryCode}',
    url: '/api/v1/parking-spots/A1/preferences/JET',
    status: 200,
    answer: { data: savedSpotPreference, meta },
    body: { rank: 5 },
    reads: spotChangeReads,
    cached: [spotKeys.spotPreferences, [otherPreference, savedSpotPreference]],
  },
  {
    name: 'removing a preference of a spot',
    send: (client, cache) =>
      run(cache, removeParkingSpotPreferenceMutation(client, cache), {
        spotCode: spot.code,
        categoryCode: 'JET',
      }),
    method: 'delete',
    path: '/api/v1/parking-spots/{spotCode}/preferences/{categoryCode}',
    url: '/api/v1/parking-spots/A1/preferences/JET',
    status: 204,
    reads: spotChangeReads,
    cached: [spotKeys.spotPreferences, [otherPreference]],
  },
];

/** Answers the change's request with `respond`, and gives the requests it received. */
function serve({ method, path, url }: Change, respond: () => Response) {
  if (method !== 'delete') {
    server.use(offContractHandler(path, method, respond));
    return receivedRequests;
  }
  // The shared handlers have no DELETE.
  const deletes: { url: string; headers: Headers; body: string }[] = [];
  server.use(
    http.delete(url, async ({ request }) => {
      deletes.push({ url: request.url, headers: request.headers, body: await request.text() });
      return respond();
    }),
  );
  return () => deletes;
}

/** The answer of a change that worked, checked against the contract where it has a body. */
function confirmed({ method, path, status, answer }: Change) {
  return method === 'delete'
    ? () => new HttpResponse(null, { status })
    : contractResponse(path, method, status, answer);
}

function setUp() {
  const session = { getCsrfToken: () => csrfToken, onRefused: vi.fn() };
  const client = createApiClient({ session });
  const cache = createQueryClient();
  const before = new Map<QueryKey, unknown>([
    [areaKeys.tree, [area]],
    [areaKeys.area, { ...area, name: 'Old apron' }],
    [areaKeys.areaPreferences, [areaPreference, otherPreference]],
    [spotKeys.spotPage, { items: [spot] }],
    [spotKeys.allSpots, [spot]],
    [spotKeys.ranked, [spot]],
    [spotKeys.spot, { ...spot, name: 'Old stand' }],
    [spotKeys.spotPreferences, [spotPreference, otherPreference]],
    [allKeys.categories, []],
  ]);
  for (const [queryKey, data] of before) {
    cache.setQueryData(queryKey, data);
  }
  const invalidated = () =>
    Object.values(allKeys).filter((queryKey) => cache.getQueryState(queryKey)?.isInvalidated);
  const unchanged = () => {
    for (const [queryKey, data] of before) {
      expect(cache.getQueryData(queryKey)).toEqual(data);
    }
  };
  return { client, cache, invalidated, unchanged };
}

describe.each(changes)('$name', (change) => {
  it('is sent once, then updates the cache and has the affected reads made again', async () => {
    const requests = serve(change, confirmed(change));
    const { client, cache, invalidated } = setUp();

    await change.send(client, cache);

    expect(requests()).toHaveLength(1);
    const [sent] = requests();
    expect(new URL(sent.url).pathname).toBe(change.url);
    expect(sent.headers.get('X-CSRF-Token')).toBe(csrfToken);
    expect(sent.headers.has('Idempotency-Key')).toBe(false);
    expect(sent.body === '' ? undefined : JSON.parse(sent.body)).toEqual(change.body);
    const [queryKey, data] = change.cached;
    expect(cache.getQueryData(queryKey)).toEqual(data);
    expect(new Set(invalidated())).toEqual(new Set(change.reads));
  });

  it('leaves the records as they were when it is refused', async () => {
    const requests = serve(change, () =>
      HttpResponse.json(
        {
          error: {
            status: 409,
            code: 'PARKING_CONFLICT',
            message: 'The change collided with what is stored.',
            ...meta,
            retryable: false,
          },
        },
        { status: 409 },
      ),
    );
    const { client, cache, invalidated, unchanged } = setUp();

    await expect(change.send(client, cache)).rejects.toMatchObject({ kind: 'conflict' });

    unchanged();
    expect(invalidated()).toEqual([]);
    expect(requests()).toHaveLength(1);
  });

  it('has the record and the lists read again after a lost answer, without resending', async () => {
    const requests = serve(change, () => HttpResponse.error());
    const { client, cache, invalidated, unchanged } = setUp();

    await expect(change.send(client, cache)).rejects.toMatchObject({ kind: 'unknown-outcome' });

    unchanged();
    expect(new Set(invalidated())).toEqual(new Set(change.reads));
    expect(requests()).toHaveLength(1);
  });
});

describe('a lost answer to a create sent with a lowercase code', () => {
  it.each([
    {
      record: 'area',
      path: '/api/v1/parking-areas',
      recordPath: '/api/v1/parking-areas/{areaCode}',
      recordUrl: '/api/v1/parking-areas/APRON-1',
      stored: areaResponse,
      queryKey: areaKeys.area,
      watch: (client: ApiClient, cache: QueryClient) =>
        new QueryObserver(cache, parkingAreaQuery(client, 'APRON-1')).subscribe(() => {}),
      create: (client: ApiClient, cache: QueryClient) =>
        run(cache, createParkingAreaMutation(client, cache), { code: 'apron-1', ...areaBody }),
    },
    {
      record: 'spot',
      path: '/api/v1/parking-spots',
      recordPath: '/api/v1/parking-spots/{spotCode}',
      recordUrl: '/api/v1/parking-spots/A1',
      stored: spotResponse,
      queryKey: spotKeys.spot,
      watch: (client: ApiClient, cache: QueryClient) =>
        new QueryObserver(cache, parkingSpotQuery(client, 'A1')).subscribe(() => {}),
      create: (client: ApiClient, cache: QueryClient) =>
        run(cache, createParkingSpotMutation(client, cache), { code: 'a1', ...spotBody }),
    },
  ])(
    'requests the $record on screen under its uppercase code again',
    async ({ path, recordPath, recordUrl, stored, queryKey, watch, create }) => {
      server.use(
        networkFailureHandler(path, 'post'),
        contractHandler(recordPath, 'get', 200, stored),
      );
      const { client, cache } = setUp();
      const stopWatching = watch(client, cache);
      onTestFinished(stopWatching);

      await expect(create(client, cache)).rejects.toMatchObject({ kind: 'unknown-outcome' });

      await vi.waitFor(() => expect(cache.getQueryData(queryKey)).toEqual(stored.data));
      // The record was still fresh, so nothing but the lost answer had it requested.
      expect(
        receivedRequests().map(({ method, url }) => `${method} ${new URL(url).pathname}`),
      ).toEqual([`POST ${path}`, `GET ${recordUrl}`]);
    },
  );
});

describe('parking changes', () => {
  it('do not keep a first read that was in flight when the change was confirmed', async () => {
    server.use(
      offContractHandler('/api/v1/parking-spots', 'post', () =>
        HttpResponse.json(spotResponse, { status: 201 }),
      ),
    );
    const session = { getCsrfToken: () => csrfToken, onRefused: vi.fn() };
    const cache = createQueryClient();
    const options = createParkingSpotMutation(createApiClient({ session }), cache);
    let answer: (spots: string[]) => void = () => {};
    const read = cache.prefetchQuery({
      queryKey: spotKeys.allSpots,
      queryFn: () =>
        new Promise<string[]>((resolve) => {
          answer = resolve;
        }),
    });

    await run(cache, options, { code: 'A1', ...spotBody });
    answer(['before the spot existed']);
    await read;

    expect(cache.getQueryData(spotKeys.allSpots)).toBeUndefined();
  });

  it('leave a preference list that was never read out of the cache', async () => {
    server.use(
      http.delete(
        '/api/v1/parking-spots/A1/preferences/JET',
        () => new HttpResponse(null, { status: 204 }),
      ),
    );
    const session = { getCsrfToken: () => csrfToken, onRefused: vi.fn() };
    const cache = createQueryClient();
    const options = removeParkingSpotPreferenceMutation(createApiClient({ session }), cache);

    await run(cache, options, { spotCode: 'A1', categoryCode: 'JET' });

    expect(cache.getQueryData(spotKeys.spotPreferences)).toBeUndefined();
  });
});
