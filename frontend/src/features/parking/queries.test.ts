import { focusManager, type QueryKey, QueryObserver } from '@tanstack/react-query';
import { afterEach, describe, expect, it, vi } from 'vitest';

import { createApiClient, createQueryClient } from '../../api';
import { contractResponse } from '../../shared/testing/contract';
import {
  areaPreferencesResponse,
  areaResponse,
  areaTreeResponse,
  jetCategory,
  pageResponse,
  parkingSpot,
  pistonCategory,
  rankedParkingSpot,
  spotPreferencesResponse,
  spotResponse,
} from '../../shared/testing/parking';
import {
  contractHandler,
  offContractHandler,
  receivedRequests,
  server,
} from '../../shared/testing/server';
import {
  aircraftCategoriesQuery,
  allParkingSpotsQuery,
  parkingAreaPreferencesQuery,
  parkingAreaQuery,
  parkingAreaTreeQuery,
  parkingKeys,
  parkingSpotPageQuery,
  parkingSpotPreferencesQuery,
  parkingSpotQuery,
  rankedParkingSpotsQuery,
} from './queries';

const AREAS = '/api/v1/parking-areas';
const SPOTS = '/api/v1/parking-spots';
const CATEGORIES = '/api/v1/aircraft-categories';

function apiClient() {
  return createApiClient({ session: { getCsrfToken: () => undefined, onRefused: vi.fn() } });
}

/** Answers a paged list with the body that belongs to the page asked for. */
function pagedHandler(path: string, pages: unknown[]) {
  return offContractHandler(path, 'get', (request) => {
    const page = Number(new URL(request.url).searchParams.get('page'));
    return contractResponse(path, 'get', 200, pages[page])();
  });
}

function sentQueries() {
  return receivedRequests().map(({ url }) => Object.fromEntries(new URL(url).searchParams));
}

const spots = Array.from({ length: 101 }, (_, index) => parkingSpot(`S${index + 100}`));
const spotPages = [
  pageResponse(spots.slice(0, 100), { totalElements: 101, totalPages: 2 }),
  pageResponse(spots.slice(100), { number: 1, totalElements: 101, totalPages: 2 }),
];

afterEach(() => {
  vi.useRealTimers();
  focusManager.setFocused(undefined);
});

describe('polled parking reads', () => {
  const client = apiClient();

  it.each([
    {
      name: 'the area tree',
      path: AREAS,
      body: areaTreeResponse,
      query: parkingAreaTreeQuery(client),
    },
    {
      name: 'a page of spots',
      path: SPOTS,
      body: pageResponse([parkingSpot('A1')]),
      query: parkingSpotPageQuery(client, undefined, 0),
    },
    {
      name: 'all spots',
      path: SPOTS,
      body: pageResponse([parkingSpot('A1')]),
      query: allParkingSpotsQuery(client),
    },
    {
      name: 'the ranked spots',
      path: SPOTS,
      body: pageResponse([parkingSpot('A1')]),
      query: rankedParkingSpotsQuery(client, 'JET'),
    },
  ])('reads $name again every 10 seconds while visible', async ({ path, body, query }) => {
    vi.useFakeTimers();
    server.use(contractHandler(path, 'get', 200, body));
    focusManager.setFocused(true);
    // The four reads have different data types, and only the requests matter here.
    const observer = new QueryObserver(createQueryClient(), query as { queryKey: QueryKey });
    const unsubscribe = observer.subscribe(() => {});

    await vi.advanceTimersByTimeAsync(9_999);
    expect(receivedRequests()).toHaveLength(1);
    await vi.advanceTimersByTimeAsync(1);
    expect(receivedRequests()).toHaveLength(2);

    focusManager.setFocused(false);
    await vi.advanceTimersByTimeAsync(30_000);
    expect(receivedRequests()).toHaveLength(2);

    unsubscribe();
  });
});

describe('parkingAreaTreeQuery', () => {
  it('returns the tree as the server answers it', async () => {
    server.use(contractHandler(AREAS, 'get', 200, areaTreeResponse));

    await expect(
      createQueryClient().fetchQuery(parkingAreaTreeQuery(apiClient())),
    ).resolves.toEqual(areaTreeResponse.data);
  });
});

describe('the whole-list reads of the picker', () => {
  const client = apiClient();
  const listed = Array.from({ length: 102 }, (_, index) =>
    rankedParkingSpot(`S${index + 100}`, { rank: 1, source: 'AREA', sourceCode: 'APRON-1' }),
  );

  it.each([
    { name: 'all spots', query: allParkingSpotsQuery(client) },
    { name: 'the ranked spots', query: rankedParkingSpotsQuery(client, 'JET') },
  ])('start over when a spot moves between two pages: $name', async ({ query }) => {
    // S100 goes after the first page was read, so S200 moves from the second page to the first.
    const left = listed.slice(1);
    server.use(
      offContractHandler(SPOTS, 'get', (request) => {
        const list = receivedRequests().length > 1 ? left : listed;
        const number = Number(new URL(request.url).searchParams.get('page'));
        const body = pageResponse(list.slice(number * 100, (number + 1) * 100), {
          number,
          totalElements: list.length,
          totalPages: 2,
        });
        return contractResponse(SPOTS, 'get', 200, body)();
      }),
    );

    await expect(createQueryClient().fetchQuery(query as { queryKey: QueryKey })).resolves.toEqual(
      left,
    );
  });
});

describe('allParkingSpotsQuery', () => {
  it('returns every spot when there are more than 100', async () => {
    server.use(pagedHandler(SPOTS, spotPages));

    await expect(
      createQueryClient().fetchQuery(allParkingSpotsQuery(apiClient())),
    ).resolves.toEqual(spots);

    // A list of several pages is read until two reads agree.
    expect(sentQueries()).toEqual([
      { page: '0', size: '100' },
      { page: '1', size: '100' },
      { page: '0', size: '100' },
      { page: '1', size: '100' },
    ]);
  });

  it('fails the whole read when a later page fails', async () => {
    server.use(
      offContractHandler(SPOTS, 'get', (request) =>
        new URL(request.url).searchParams.get('page') === '0'
          ? Response.json(spotPages[0])
          : new Response(null, { status: 503 }),
      ),
    );
    const cache = createQueryClient();
    const query = allParkingSpotsQuery(apiClient());

    await expect(cache.fetchQuery({ ...query, retry: false })).rejects.toMatchObject({
      status: 503,
    });

    expect(cache.getQueryData(parkingKeys.allSpots())).toBeUndefined();
    expect(receivedRequests()).toHaveLength(2);
  });

  it('fails as unexpected when a page has no page metadata', async () => {
    const { data, meta } = spotPages[0];
    server.use(offContractHandler(SPOTS, 'get', () => Response.json({ data, meta })));
    const query = allParkingSpotsQuery(apiClient());

    await expect(createQueryClient().fetchQuery({ ...query, retry: false })).rejects.toMatchObject({
      kind: 'unexpected',
      status: 200,
    });
  });
});

describe('rankedParkingSpotsQuery', () => {
  it("keeps the server's order, with each rank and its source, and sends no sort", async () => {
    const ranked = [
      rankedParkingSpot('B2', { rank: 1, source: 'SPOT', sourceCode: 'B2' }),
      rankedParkingSpot('A1', { rank: 2, source: 'AREA', sourceCode: 'APRON-1' }),
    ];
    server.use(
      pagedHandler(SPOTS, [
        pageResponse(ranked.slice(0, 1), { totalElements: 2, totalPages: 2 }),
        pageResponse(ranked.slice(1), { number: 1, totalElements: 2, totalPages: 2 }),
      ]),
    );

    await expect(
      createQueryClient().fetchQuery(rankedParkingSpotsQuery(apiClient(), 'JET')),
    ).resolves.toEqual(ranked);

    expect(sentQueries()).toEqual([
      { preferredForCategory: 'JET', page: '0', size: '100' },
      { preferredForCategory: 'JET', page: '1', size: '100' },
      { preferredForCategory: 'JET', page: '0', size: '100' },
      { preferredForCategory: 'JET', page: '1', size: '100' },
    ]);
  });
});

describe('parkingSpotPageQuery', () => {
  it('returns one page of an area with its page metadata', async () => {
    const body = pageResponse([parkingSpot('A1')], { number: 1, size: 25, totalPages: 2 });
    server.use(contractHandler(SPOTS, 'get', 200, body));

    await expect(
      createQueryClient().fetchQuery(parkingSpotPageQuery(apiClient(), 'APRON-1', 1)),
    ).resolves.toEqual({ items: body.data, page: body.page });

    expect(sentQueries()).toEqual([{ areaCode: 'APRON-1', page: '1' }]);
  });
});

describe('aircraftCategoriesQuery', () => {
  it('returns the categories of every page', async () => {
    server.use(
      pagedHandler(CATEGORIES, [
        pageResponse([jetCategory], { totalElements: 2, totalPages: 2 }),
        pageResponse([pistonCategory], { number: 1, totalElements: 2, totalPages: 2 }),
      ]),
    );

    await expect(
      createQueryClient().fetchQuery(aircraftCategoriesQuery(apiClient())),
    ).resolves.toEqual([jetCategory, pistonCategory]);
  });
});

describe('single records and preferences', () => {
  const client = apiClient();

  it.each([
    {
      path: `${AREAS}/{areaCode}`,
      body: areaResponse,
      query: parkingAreaQuery(client, 'APRON-1'),
      sent: `${AREAS}/APRON-1`,
    },
    {
      path: `${SPOTS}/{spotCode}`,
      body: spotResponse,
      query: parkingSpotQuery(client, 'A1'),
      sent: `${SPOTS}/A1`,
    },
    {
      path: `${AREAS}/{areaCode}/preferences`,
      body: areaPreferencesResponse,
      query: parkingAreaPreferencesQuery(client, 'APRON-1'),
      sent: `${AREAS}/APRON-1/preferences`,
    },
    {
      path: `${SPOTS}/{spotCode}/preferences`,
      body: spotPreferencesResponse,
      query: parkingSpotPreferencesQuery(client, 'A1'),
      sent: `${SPOTS}/A1/preferences`,
    },
  ])('reads $sent', async ({ path, body, query, sent }) => {
    server.use(contractHandler(path, 'get', 200, body));

    await expect(createQueryClient().fetchQuery(query as { queryKey: QueryKey })).resolves.toEqual(
      body.data,
    );

    expect(receivedRequests().map(({ url }) => new URL(url).pathname)).toEqual([sent]);
  });
});
