import { mutationOptions, type QueryClient, type QueryKey } from '@tanstack/react-query';

import { type ApiClient, type IdempotentAction, type Schemas, unwrapEnvelope } from '../../api';
import { visitKeys } from './queries';

interface VisitMutationOptions {
  /** Reads of other sections that a visit change can alter, such as the spots. */
  alsoRefetch?: readonly QueryKey[];
}

/**
 * One change to a visit. A confirmed one puts the server's answer in the cache. After any answer,
 * or none, the visit, the visit lists and `alsoRefetch` are read again: a refusal usually means
 * that someone else changed them. Nothing is sent a second time.
 */
function visitMutation<Variables>(
  queryClient: QueryClient,
  { alsoRefetch = [] }: VisitMutationOptions,
  {
    mutationFn,
    visitIdOf,
  }: {
    mutationFn: (variables: Variables) => Promise<Schemas['AircraftVisit']>;
    /** Absent for a new visit, which has no ID until the server answers. */
    visitIdOf?: (variables: Variables) => string;
  },
) {
  async function readAgain(visitId: string | undefined, update?: () => void) {
    const queryKeys = [
      ...(visitId === undefined ? [] : [visitKeys.detail(visitId)]),
      visitKeys.lists(),
      ...alsoRefetch,
    ];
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
    onSuccess: (visit) =>
      readAgain(visit.visitId, () => {
        // The aircraft and the spot's names are not in the answer, so they wait for the next read.
        queryClient.setQueryData<Schemas['AircraftVisitDetail']>(
          visitKeys.detail(visit.visitId),
          (detail) => detail && { ...detail, visit },
        );
      }),
    onError: (_, variables) => readAgain(visitIdOf?.(variables)),
  });
}

export function createVisitMutation(
  client: ApiClient,
  queryClient: QueryClient,
  options: VisitMutationOptions = {},
) {
  return visitMutation(queryClient, options, {
    mutationFn: async ({
      variables,
      header,
    }: IdempotentAction<Schemas['AircraftVisitCreateRequest']>) => {
      const result = await client.POST('/api/v1/aircraft-visits', {
        params: { header },
        body: variables,
      });
      return unwrapEnvelope(result, { unsafe: true });
    },
  });
}

export function markVisitInboundMutation(
  client: ApiClient,
  queryClient: QueryClient,
  options: VisitMutationOptions = {},
) {
  return visitMutation(queryClient, options, {
    mutationFn: async ({ variables, header }: IdempotentAction<{ visitId: string }>) => {
      const result = await client.POST('/api/v1/aircraft-visits/{visitId}/inbound', {
        params: { header, path: { visitId: variables.visitId } },
      });
      return unwrapEnvelope(result, { unsafe: true });
    },
    visitIdOf: ({ variables }) => variables.visitId,
  });
}

export function recordVisitArrivalMutation(
  client: ApiClient,
  queryClient: QueryClient,
  options: VisitMutationOptions = {},
) {
  return visitMutation(queryClient, options, {
    mutationFn: async ({
      variables,
      header,
    }: IdempotentAction<{ visitId: string; body: Schemas['AircraftVisitArrivalRequest'] }>) => {
      const result = await client.POST('/api/v1/aircraft-visits/{visitId}/arrival', {
        params: { header, path: { visitId: variables.visitId } },
        body: variables.body,
      });
      return unwrapEnvelope(result, { unsafe: true });
    },
    visitIdOf: ({ variables }) => variables.visitId,
  });
}

export function changeVisitSpotMutation(
  client: ApiClient,
  queryClient: QueryClient,
  options: VisitMutationOptions = {},
) {
  return visitMutation(queryClient, options, {
    mutationFn: async ({
      variables,
      header,
    }: IdempotentAction<{ visitId: string; body: Schemas['AircraftVisitParkingRequest'] }>) => {
      const result = await client.POST('/api/v1/aircraft-visits/{visitId}/parking', {
        params: { header, path: { visitId: variables.visitId } },
        body: variables.body,
      });
      return unwrapEnvelope(result, { unsafe: true });
    },
    visitIdOf: ({ variables }) => variables.visitId,
  });
}

export function recordVisitDepartureMutation(
  client: ApiClient,
  queryClient: QueryClient,
  options: VisitMutationOptions = {},
) {
  return visitMutation(queryClient, options, {
    mutationFn: async ({
      variables,
      header,
    }: IdempotentAction<{ visitId: string; body: Schemas['AircraftVisitDepartureRequest'] }>) => {
      const result = await client.POST('/api/v1/aircraft-visits/{visitId}/departure', {
        params: { header, path: { visitId: variables.visitId } },
        body: variables.body,
      });
      return unwrapEnvelope(result, { unsafe: true });
    },
    visitIdOf: ({ variables }) => variables.visitId,
  });
}

export function cancelVisitMutation(
  client: ApiClient,
  queryClient: QueryClient,
  options: VisitMutationOptions = {},
) {
  return visitMutation(queryClient, options, {
    mutationFn: async ({
      variables,
      header,
    }: IdempotentAction<{
      visitId: string;
      body: Schemas['AircraftVisitCancellationRequest'];
    }>) => {
      const result = await client.POST('/api/v1/aircraft-visits/{visitId}/cancellation', {
        params: { header, path: { visitId: variables.visitId } },
        body: variables.body,
      });
      return unwrapEnvelope(result, { unsafe: true });
    },
    visitIdOf: ({ variables }) => variables.visitId,
  });
}

/** Changes the estimated times and the notes. The operation takes no idempotency key. */
export function updateVisitEstimatesMutation(
  client: ApiClient,
  queryClient: QueryClient,
  options: VisitMutationOptions = {},
) {
  return visitMutation(queryClient, options, {
    mutationFn: async ({
      visitId,
      body,
    }: {
      visitId: string;
      body: Schemas['AircraftVisitUpdateRequest'];
    }) => {
      const result = await client.PUT('/api/v1/aircraft-visits/{visitId}', {
        params: { path: { visitId } },
        body,
      });
      return unwrapEnvelope(result, { unsafe: true });
    },
    visitIdOf: ({ visitId }) => visitId,
  });
}
