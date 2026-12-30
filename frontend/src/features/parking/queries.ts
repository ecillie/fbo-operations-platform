import { queryOptions } from '@tanstack/react-query';

import {
  activeWorkPreset,
  type ApiClient,
  ApiFailure,
  detailPreset,
  referencePreset,
  type Schemas,
  unwrapEnvelope,
} from '../../api';

// The largest page the lists take.
const MAX_PAGE_SIZE = 100;

export const parkingKeys = {
  all: ['parking'] as const,
  areas: () => [...parkingKeys.all, 'areas'] as const,
  areaTree: () => [...parkingKeys.areas(), 'tree'] as const,
  area: (areaCode: string) => [...parkingKeys.areas(), 'detail', areaCode] as const,
  areaPreferences: (areaCode: string) => [...parkingKeys.area(areaCode), 'preferences'] as const,
  spots: () => [...parkingKeys.all, 'spots'] as const,
  spotPage: (areaCode: string | undefined, page: number) =>
    [...parkingKeys.spots(), 'page', { areaCode, page }] as const,
  allSpots: () => [...parkingKeys.spots(), 'all'] as const,
  rankedSpots: (categoryCode: string) => [...parkingKeys.spots(), 'ranked', categoryCode] as const,
  spot: (spotCode: string) => [...parkingKeys.spots(), 'detail', spotCode] as const,
  spotPreferences: (spotCode: string) => [...parkingKeys.spot(spotCode), 'preferences'] as const,
  aircraftCategories: () => [...parkingKeys.all, 'aircraft-categories'] as const,
};

/** The items of one page and where it stands in the list. */
function unwrapPage<Item>(result: {
  data?: { data: Item[]; page: Schemas['PageMetadata'] };
  response: Response;
}) {
  const items = unwrapEnvelope(result, { unsafe: false });
  const page = result.data?.page;
  if (!page) {
    throw new ApiFailure({
      kind: 'unexpected',
      message: 'The request succeeded, but its answer has no page metadata',
      status: result.response.status,
      requestId: result.response.headers.get('X-Request-Id') ?? undefined,
    });
  }
  return { items, page };
}

/** Every item of a paged list, in the server's order. One failed page fails the whole read. */
async function readAllPages<Item>(
  readPage: (page: number) => Promise<{ items: Item[]; page: Schemas['PageMetadata'] }>,
) {
  const first = await readPage(0);
  const items = [...first.items];
  for (let page = 1; page < first.page.totalPages; page += 1) {
    items.push(...(await readPage(page)).items);
  }
  return items;
}

/** The root areas, each with its descendants in `children`. */
export function parkingAreaTreeQuery(client: ApiClient) {
  return queryOptions({
    ...activeWorkPreset,
    queryKey: parkingKeys.areaTree(),
    queryFn: async ({ signal }) => {
      const result = await client.GET('/api/v1/parking-areas', { signal });
      return unwrapEnvelope(result, { unsafe: false });
    },
  });
}

export function parkingAreaQuery(client: ApiClient, areaCode: string) {
  return queryOptions({
    ...detailPreset,
    queryKey: parkingKeys.area(areaCode),
    queryFn: async ({ signal }) => {
      const result = await client.GET('/api/v1/parking-areas/{areaCode}', {
        params: { path: { areaCode } },
        signal,
      });
      return unwrapEnvelope(result, { unsafe: false });
    },
  });
}

/** One page of spots, of every area or of one area and the areas beneath it. */
export function parkingSpotPageQuery(
  client: ApiClient,
  areaCode: string | undefined,
  page: number,
) {
  return queryOptions({
    ...activeWorkPreset,
    queryKey: parkingKeys.spotPage(areaCode, page),
    queryFn: async ({ signal }) => {
      const result = await client.GET('/api/v1/parking-spots', {
        params: { query: { areaCode, page } },
        signal,
      });
      return unwrapPage(result);
    },
  });
}

export function allParkingSpotsQuery(client: ApiClient) {
  return queryOptions({
    ...activeWorkPreset,
    queryKey: parkingKeys.allSpots(),
    queryFn: ({ signal }) =>
      readAllPages(async (page) =>
        unwrapPage(
          await client.GET('/api/v1/parking-spots', {
            params: { query: { page, size: MAX_PAGE_SIZE } },
            signal,
          }),
        ),
      ),
  });
}

/** The spots that rank the category, strongest first. The server refuses a sort here. */
export function rankedParkingSpotsQuery(client: ApiClient, categoryCode: string) {
  return queryOptions({
    ...activeWorkPreset,
    queryKey: parkingKeys.rankedSpots(categoryCode),
    queryFn: ({ signal }) =>
      readAllPages(async (page) =>
        unwrapPage(
          await client.GET('/api/v1/parking-spots', {
            params: {
              query: { preferredForCategory: categoryCode, page, size: MAX_PAGE_SIZE },
            },
            signal,
          }),
        ),
      ),
  });
}

export function parkingSpotQuery(client: ApiClient, spotCode: string) {
  return queryOptions({
    ...detailPreset,
    queryKey: parkingKeys.spot(spotCode),
    queryFn: async ({ signal }) => {
      const result = await client.GET('/api/v1/parking-spots/{spotCode}', {
        params: { path: { spotCode } },
        signal,
      });
      return unwrapEnvelope(result, { unsafe: false });
    },
  });
}

export function parkingAreaPreferencesQuery(client: ApiClient, areaCode: string) {
  return queryOptions({
    ...detailPreset,
    queryKey: parkingKeys.areaPreferences(areaCode),
    queryFn: async ({ signal }) => {
      const result = await client.GET('/api/v1/parking-areas/{areaCode}/preferences', {
        params: { path: { areaCode } },
        signal,
      });
      return unwrapEnvelope(result, { unsafe: false });
    },
  });
}

export function parkingSpotPreferencesQuery(client: ApiClient, spotCode: string) {
  return queryOptions({
    ...detailPreset,
    queryKey: parkingKeys.spotPreferences(spotCode),
    queryFn: async ({ signal }) => {
      const result = await client.GET('/api/v1/parking-spots/{spotCode}/preferences', {
        params: { path: { spotCode } },
        signal,
      });
      return unwrapEnvelope(result, { unsafe: false });
    },
  });
}

export function aircraftCategoriesQuery(client: ApiClient) {
  return queryOptions({
    ...referencePreset,
    queryKey: parkingKeys.aircraftCategories(),
    queryFn: ({ signal }) =>
      readAllPages(async (page) =>
        unwrapPage(
          await client.GET('/api/v1/aircraft-categories', {
            params: { query: { page, size: MAX_PAGE_SIZE } },
            signal,
          }),
        ),
      ),
  });
}
