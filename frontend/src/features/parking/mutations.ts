import { mutationOptions, type QueryClient, type QueryKey } from '@tanstack/react-query';

import { type ApiClient, ApiFailure, type Schemas, unwrapEnvelope } from '../../api';
import { parkingKeys } from './queries';

/**
 * One change to parking. `affected` names the reads the change can alter, and `apply` puts the
 * server's answer in the cache. Nothing is sent a second time.
 */
function parkingMutation<Answer, Variables>(
  queryClient: QueryClient,
  {
    mutationFn,
    affected,
    apply,
  }: {
    mutationFn: (variables: Variables) => Promise<Answer>;
    affected: (variables: Variables) => readonly QueryKey[];
    apply: (answer: Answer, variables: Variables) => void;
  },
) {
  async function readAgain(queryKeys: readonly QueryKey[], update?: () => void) {
    // A read still in flight would otherwise be kept, and could predate the change.
    await Promise.all(queryKeys.map((queryKey) => queryClient.cancelQueries({ queryKey })));
    update?.();
    // Not awaited: the answer is in, however long these reads take.
    for (const queryKey of queryKeys) {
      void queryClient.invalidateQueries({ queryKey });
    }
  }

  return mutationOptions({
    mutationFn,
    onSuccess: (answer: Answer, variables: Variables) =>
      readAgain(affected(variables), () => apply(answer, variables)),
    onError: async (error, variables) => {
      // A definite refusal changed nothing, so the cache still holds what the server has.
      if (error instanceof ApiFailure && error.kind === 'unknown-outcome') {
        await readAgain(affected(variables));
      }
    },
  });
}

// An area change can alter whether areas and spots below it are open, and the ranks they inherit.
const areaReads = () => [parkingKeys.areas(), parkingKeys.spots()];

const spotReads = () => [parkingKeys.spots()];

// Spots inherit the ranks of their areas.
const areaPreferenceReads = ({ areaCode }: { areaCode: string }) => [
  parkingKeys.areaPreferences(areaCode),
  parkingKeys.spots(),
];

function keepArea(queryClient: QueryClient) {
  return (area: Schemas['ParkingArea']) => {
    queryClient.setQueryData(parkingKeys.area(area.code), area);
  };
}

function keepSpot(queryClient: QueryClient) {
  return (spot: Schemas['ParkingSpot']) => {
    queryClient.setQueryData(parkingKeys.spot(spot.code), spot);
  };
}

/** Puts the saved preference in a cached list. A list that was never read stays unread. */
function keepPreference<Preference extends { categoryCode: string }>(
  queryClient: QueryClient,
  queryKey: QueryKey,
  saved: Preference,
) {
  queryClient.setQueryData<Preference[]>(queryKey, (list) => {
    if (!list) {
      return list;
    }
    const others = list.filter((preference) => preference.categoryCode !== saved.categoryCode);
    return [...others, saved];
  });
}

function dropPreference(queryClient: QueryClient, queryKey: QueryKey, categoryCode: string) {
  queryClient.setQueryData<{ categoryCode: string }[]>(queryKey, (list) =>
    list?.filter((preference) => preference.categoryCode !== categoryCode),
  );
}

export function createParkingAreaMutation(client: ApiClient, queryClient: QueryClient) {
  return parkingMutation(queryClient, {
    mutationFn: async (body: Schemas['ParkingAreaCreateRequest']) => {
      const result = await client.POST('/api/v1/parking-areas', { body });
      return unwrapEnvelope(result, { unsafe: true });
    },
    affected: areaReads,
    apply: keepArea(queryClient),
  });
}

export function updateParkingAreaMutation(client: ApiClient, queryClient: QueryClient) {
  return parkingMutation(queryClient, {
    mutationFn: async ({
      areaCode,
      body,
    }: {
      areaCode: string;
      body: Schemas['ParkingAreaUpdateRequest'];
    }) => {
      const result = await client.PUT('/api/v1/parking-areas/{areaCode}', {
        params: { path: { areaCode } },
        body,
      });
      return unwrapEnvelope(result, { unsafe: true });
    },
    affected: areaReads,
    apply: keepArea(queryClient),
  });
}

export function deactivateParkingAreaMutation(client: ApiClient, queryClient: QueryClient) {
  return parkingMutation(queryClient, {
    mutationFn: async ({
      areaCode,
      body,
    }: {
      areaCode: string;
      body: Schemas['ParkingAreaDeactivateRequest'];
    }) => {
      const result = await client.POST('/api/v1/parking-areas/{areaCode}/deactivate', {
        params: { path: { areaCode } },
        body,
      });
      return unwrapEnvelope(result, { unsafe: true });
    },
    affected: areaReads,
    apply: keepArea(queryClient),
  });
}

export function activateParkingAreaMutation(client: ApiClient, queryClient: QueryClient) {
  return parkingMutation(queryClient, {
    mutationFn: async ({ areaCode }: { areaCode: string }) => {
      const result = await client.POST('/api/v1/parking-areas/{areaCode}/activate', {
        params: { path: { areaCode } },
      });
      return unwrapEnvelope(result, { unsafe: true });
    },
    affected: areaReads,
    apply: keepArea(queryClient),
  });
}

export function createParkingSpotMutation(client: ApiClient, queryClient: QueryClient) {
  return parkingMutation(queryClient, {
    mutationFn: async (body: Schemas['ParkingSpotCreateRequest']) => {
      const result = await client.POST('/api/v1/parking-spots', { body });
      return unwrapEnvelope(result, { unsafe: true });
    },
    affected: spotReads,
    apply: keepSpot(queryClient),
  });
}

export function updateParkingSpotMutation(client: ApiClient, queryClient: QueryClient) {
  return parkingMutation(queryClient, {
    mutationFn: async ({
      spotCode,
      body,
    }: {
      spotCode: string;
      body: Schemas['ParkingSpotUpdateRequest'];
    }) => {
      const result = await client.PUT('/api/v1/parking-spots/{spotCode}', {
        params: { path: { spotCode } },
        body,
      });
      return unwrapEnvelope(result, { unsafe: true });
    },
    affected: spotReads,
    apply: keepSpot(queryClient),
  });
}

export function takeParkingSpotOutOfServiceMutation(client: ApiClient, queryClient: QueryClient) {
  return parkingMutation(queryClient, {
    mutationFn: async ({
      spotCode,
      body,
    }: {
      spotCode: string;
      body: Schemas['ParkingSpotTakeOutOfServiceRequest'];
    }) => {
      const result = await client.POST('/api/v1/parking-spots/{spotCode}/take-out-of-service', {
        params: { path: { spotCode } },
        body,
      });
      return unwrapEnvelope(result, { unsafe: true });
    },
    affected: spotReads,
    apply: keepSpot(queryClient),
  });
}

export function returnParkingSpotToServiceMutation(client: ApiClient, queryClient: QueryClient) {
  return parkingMutation(queryClient, {
    mutationFn: async ({ spotCode }: { spotCode: string }) => {
      const result = await client.POST('/api/v1/parking-spots/{spotCode}/return-to-service', {
        params: { path: { spotCode } },
      });
      return unwrapEnvelope(result, { unsafe: true });
    },
    affected: spotReads,
    apply: keepSpot(queryClient),
  });
}

export function saveParkingAreaPreferenceMutation(client: ApiClient, queryClient: QueryClient) {
  return parkingMutation(queryClient, {
    mutationFn: async ({
      areaCode,
      categoryCode,
      body,
    }: {
      areaCode: string;
      categoryCode: string;
      body: Schemas['ParkingPreferenceRequest'];
    }) => {
      const result = await client.PUT(
        '/api/v1/parking-areas/{areaCode}/preferences/{categoryCode}',
        { params: { path: { areaCode, categoryCode } }, body },
      );
      return unwrapEnvelope(result, { unsafe: true });
    },
    affected: areaPreferenceReads,
    apply: (preference) =>
      keepPreference(queryClient, parkingKeys.areaPreferences(preference.areaCode), preference),
  });
}

export function removeParkingAreaPreferenceMutation(client: ApiClient, queryClient: QueryClient) {
  return parkingMutation(queryClient, {
    mutationFn: async ({ areaCode, categoryCode }: { areaCode: string; categoryCode: string }) => {
      // Answers 204 with no envelope to unwrap. The client throws on a refusal or a lost answer.
      await client.DELETE('/api/v1/parking-areas/{areaCode}/preferences/{categoryCode}', {
        params: { path: { areaCode, categoryCode } },
      });
    },
    affected: areaPreferenceReads,
    apply: (_, { areaCode, categoryCode }) =>
      dropPreference(queryClient, parkingKeys.areaPreferences(areaCode), categoryCode),
  });
}

export function saveParkingSpotPreferenceMutation(client: ApiClient, queryClient: QueryClient) {
  return parkingMutation(queryClient, {
    mutationFn: async ({
      spotCode,
      categoryCode,
      body,
    }: {
      spotCode: string;
      categoryCode: string;
      body: Schemas['ParkingPreferenceRequest'];
    }) => {
      const result = await client.PUT(
        '/api/v1/parking-spots/{spotCode}/preferences/{categoryCode}',
        { params: { path: { spotCode, categoryCode } }, body },
      );
      return unwrapEnvelope(result, { unsafe: true });
    },
    affected: spotReads,
    apply: (preference) =>
      keepPreference(queryClient, parkingKeys.spotPreferences(preference.spotCode), preference),
  });
}

export function removeParkingSpotPreferenceMutation(client: ApiClient, queryClient: QueryClient) {
  return parkingMutation(queryClient, {
    mutationFn: async ({ spotCode, categoryCode }: { spotCode: string; categoryCode: string }) => {
      // Answers 204 with no envelope to unwrap. The client throws on a refusal or a lost answer.
      await client.DELETE('/api/v1/parking-spots/{spotCode}/preferences/{categoryCode}', {
        params: { path: { spotCode, categoryCode } },
      });
    },
    affected: spotReads,
    apply: (_, { spotCode, categoryCode }) =>
      dropPreference(queryClient, parkingKeys.spotPreferences(spotCode), categoryCode),
  });
}
