import {
  type MutationOptions,
  type QueryClient,
  type QueryKey,
  QueryObserver,
} from '@tanstack/react-query';
import { HttpResponse } from 'msw';
import { describe, expect, it, vi } from 'vitest';

import {
  type ApiClient,
  createApiClient,
  createIdempotentAction,
  createQueryClient,
} from '../../api';
import { contractResponse } from '../../shared/testing/contract';
import { offContractHandler, receivedRequests, server } from '../../shared/testing/server';
import { onRampVisit, visitDetailResponse } from '../../shared/testing/visits';
import {
  cancelVisitMutation,
  changeVisitSpotMutation,
  createVisitMutation,
  markVisitInboundMutation,
  recordVisitArrivalMutation,
  recordVisitDepartureMutation,
  updateVisitEstimatesMutation,
} from './mutations';
import { visitKeys } from './queries';

const csrfToken = 'a'.repeat(64);
const { meta, data: detail } = visitDetailResponse();
const { visitId } = onRampVisit;
const answered = { ...onRampVisit, notes: 'Answered', updatedAt: '2026-08-09T15:00:00Z' };

const spotsKey = ['spots'];
const keys = {
  detail: visitKeys.detail(visitId),
  otherDetail: visitKeys.detail('7'),
  active: visitKeys.active({}, 0),
  history: visitKeys.history({}, 0),
  ramp: visitKeys.ramp(),
  spots: [...spotsKey, 'all'],
  unrelated: ['unrelated'],
};
const listReads = [keys.active, keys.history, keys.ramp, keys.spots];
const visitReads = [keys.detail, ...listReads];

function run<Data, Variables>(
  cache: QueryClient,
  options: MutationOptions<Data, Error, Variables>,
  variables: Variables,
) {
  return cache.getMutationCache().build(cache, options).execute(variables);
}

interface Change {
  name: string;
  /** Makes the user's action once; calling the result sends that same action. */
  prepare: (client: ApiClient, cache: QueryClient) => () => Promise<unknown>;
  method: 'post' | 'put';
  path: string;
  url: string;
  status: number;
  body?: unknown;
  keyed: boolean;
  /** What is read again when no answer names the visit. */
  failureReads: readonly QueryKey[];
}

const names = { alsoRefetch: [spotsKey] };
const createBody = {
  tailNumber: 'N172SP',
  estimatedArrivalAt: '2026-08-09T14:15:00Z',
  estimatedDepartureAt: '2026-08-10T16:00:00Z',
  notes: null,
};
const arrivalBody = { actualArrivalAt: '2026-08-09T14:07:00Z', parkingSpotCode: 'A1' };
const spotBody = { parkingSpotCode: 'A2', overrideReason: 'Fuel truck access' };
const departureBody = { actualDepartureAt: '2026-08-10T15:52:00Z' };
const cancellationBody = { reason: 'Flight scrubbed' };
const estimatesBody = {
  estimatedArrivalAt: '2026-08-09T15:00:00Z',
  estimatedDepartureAt: '2026-08-10T17:00:00Z',
  notes: null,
};

const onVisit = {
  method: 'post',
  status: 200,
  keyed: true,
  failureReads: visitReads,
} as const;

const changes: Change[] = [
  {
    name: 'creating a visit',
    prepare: (client, cache) => {
      const options = createVisitMutation(client, cache, names);
      const action = createIdempotentAction(createBody);
      return () => run(cache, options, action);
    },
    method: 'post',
    path: '/api/v1/aircraft-visits',
    url: '/api/v1/aircraft-visits',
    status: 201,
    body: createBody,
    keyed: true,
    failureReads: listReads,
  },
  {
    ...onVisit,
    name: 'marking a visit inbound',
    prepare: (client, cache) => {
      const options = markVisitInboundMutation(client, cache, names);
      const action = createIdempotentAction({ visitId });
      return () => run(cache, options, action);
    },
    path: '/api/v1/aircraft-visits/{visitId}/inbound',
    url: `/api/v1/aircraft-visits/${visitId}/inbound`,
  },
  {
    ...onVisit,
    name: 'recording an arrival',
    prepare: (client, cache) => {
      const options = recordVisitArrivalMutation(client, cache, names);
      const action = createIdempotentAction({ visitId, body: arrivalBody });
      return () => run(cache, options, action);
    },
    path: '/api/v1/aircraft-visits/{visitId}/arrival',
    url: `/api/v1/aircraft-visits/${visitId}/arrival`,
    body: arrivalBody,
  },
  {
    ...onVisit,
    name: 'changing the spot',
    prepare: (client, cache) => {
      const options = changeVisitSpotMutation(client, cache, names);
      const action = createIdempotentAction({ visitId, body: spotBody });
      return () => run(cache, options, action);
    },
    path: '/api/v1/aircraft-visits/{visitId}/parking',
    url: `/api/v1/aircraft-visits/${visitId}/parking`,
    body: spotBody,
  },
  {
    ...onVisit,
    name: 'recording a departure',
    prepare: (client, cache) => {
      const options = recordVisitDepartureMutation(client, cache, names);
      const action = createIdempotentAction({ visitId, body: departureBody });
      return () => run(cache, options, action);
    },
    path: '/api/v1/aircraft-visits/{visitId}/departure',
    url: `/api/v1/aircraft-visits/${visitId}/departure`,
    body: departureBody,
  },
  {
    ...onVisit,
    name: 'cancelling a visit',
    prepare: (client, cache) => {
      const options = cancelVisitMutation(client, cache, names);
      const action = createIdempotentAction({ visitId, body: cancellationBody });
      return () => run(cache, options, action);
    },
    path: '/api/v1/aircraft-visits/{visitId}/cancellation',
    url: `/api/v1/aircraft-visits/${visitId}/cancellation`,
    body: cancellationBody,
  },
  {
    ...onVisit,
    name: 'cancelling a visit without a body',
    prepare: (client, cache) => {
      const options = cancelVisitMutation(client, cache, names);
      const action = createIdempotentAction({ visitId });
      return () => run(cache, options, action);
    },
    path: '/api/v1/aircraft-visits/{visitId}/cancellation',
    url: `/api/v1/aircraft-visits/${visitId}/cancellation`,
  },
  {
    ...onVisit,
    name: 'changing the estimates',
    prepare: (client, cache) => {
      const options = updateVisitEstimatesMutation(client, cache, names);
      return () => run(cache, options, { visitId, body: estimatesBody });
    },
    method: 'put',
    path: '/api/v1/aircraft-visits/{visitId}',
    url: `/api/v1/aircraft-visits/${visitId}`,
    body: estimatesBody,
    keyed: false,
  },
];

function serve({ method, path }: Change, respond: () => Response) {
  server.use(offContractHandler(path, method, respond));
}

/** The answer of a change that worked, checked against the contract. */
function confirmed({ method, path, status }: Change) {
  return contractResponse(path, method, status, { data: answered, meta });
}

const refused = () =>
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
  );

function setUp() {
  const session = { getCsrfToken: () => csrfToken, onRefused: vi.fn() };
  const client = createApiClient({ session });
  const cache = createQueryClient();
  const before = new Map<QueryKey, unknown>([
    [keys.detail, detail],
    [keys.otherDetail, detail],
    [keys.active, { visits: [onRampVisit] }],
    [keys.history, { visits: [] }],
    [keys.ramp, [onRampVisit]],
    [keys.spots, []],
    [keys.unrelated, 'kept'],
  ]);
  for (const [queryKey, data] of before) {
    cache.setQueryData(queryKey, data);
  }
  const invalidated = () =>
    Object.values(keys).filter((queryKey) => cache.getQueryState(queryKey)?.isInvalidated);
  const unchanged = () => {
    for (const [queryKey, data] of before) {
      expect(cache.getQueryData(queryKey)).toEqual(data);
    }
  };
  return { client, cache, invalidated, unchanged };
}

describe.each(changes)('$name', (change) => {
  it('is sent once, then updates the visit and has the affected reads made again', async () => {
    serve(change, confirmed(change));
    const { client, cache, invalidated } = setUp();

    await change.prepare(client, cache)();

    expect(receivedRequests()).toHaveLength(1);
    const [sent] = receivedRequests();
    expect(sent.method).toBe(change.method.toUpperCase());
    expect(new URL(sent.url).pathname).toBe(change.url);
    expect(sent.headers.get('X-CSRF-Token')).toBe(csrfToken);
    expect(sent.headers.has('Idempotency-Key')).toBe(change.keyed);
    expect(sent.body === '' ? undefined : JSON.parse(sent.body)).toEqual(change.body);
    expect(cache.getQueryData(keys.detail)).toEqual({ ...detail, visit: answered });
    expect(new Set(invalidated())).toEqual(new Set(visitReads));
  });

  it.each([
    ['a refusal', refused, 'conflict'],
    ['a lost answer', () => HttpResponse.error(), 'unknown-outcome'],
    ['an answer without its data', () => HttpResponse.json({}), 'unknown-outcome'],
  ])('keeps the visit and has it and the lists read again after %s', async (_, respond, kind) => {
    serve(change, respond);
    const { client, cache, invalidated, unchanged } = setUp();

    await expect(change.prepare(client, cache)()).rejects.toMatchObject({ kind });

    unchanged();
    expect(new Set(invalidated())).toEqual(new Set(change.failureReads));
    expect(receivedRequests()).toHaveLength(1);
  });
});

describe.each(changes.filter(({ keyed }) => keyed))('retrying $name', (change) => {
  it('sends the same key again', async () => {
    serve(change, () => HttpResponse.error());
    const { client, cache } = setUp();
    const send = change.prepare(client, cache);

    await expect(send()).rejects.toMatchObject({ kind: 'unknown-outcome' });
    await expect(send()).rejects.toMatchObject({ kind: 'unknown-outcome' });

    const sent = receivedRequests().map(({ headers }) => headers.get('Idempotency-Key'));
    expect(sent).toHaveLength(2);
    expect(sent[1]).toBe(sent[0]);
  });
});

describe('visit changes', () => {
  function markInbound() {
    server.use(
      offContractHandler('/api/v1/aircraft-visits/{visitId}/inbound', 'post', () =>
        HttpResponse.json({ data: answered, meta }),
      ),
    );
    const session = { getCsrfToken: () => csrfToken, onRefused: vi.fn() };
    const cache = createQueryClient();
    const options = markVisitInboundMutation(createApiClient({ session }), cache);
    return { cache, send: () => run(cache, options, createIdempotentAction({ visitId })) };
  }

  it('do not keep a first read that was in flight when the change was confirmed', async () => {
    const { cache, send } = markInbound();
    let answer: (visit: typeof detail) => void = () => {};
    const read = cache.prefetchQuery({
      queryKey: keys.detail,
      queryFn: () =>
        new Promise<typeof detail>((resolve) => {
          answer = resolve;
        }),
    });

    await send();
    answer(detail);
    await read;

    expect(cache.getQueryData(keys.detail)).toBeUndefined();
  });

  it('do not wait for the reads they start', async () => {
    const { cache, send } = markInbound();
    cache.setQueryData(keys.detail, detail);
    // Never answers, so the change must not wait for it.
    const queryFn = vi.fn(() => new Promise<typeof detail>(() => {}));
    new QueryObserver(cache, { queryKey: keys.detail, queryFn, staleTime: Infinity }).subscribe(
      () => {},
    );

    await expect(send()).resolves.toEqual(answered);

    expect(queryFn).toHaveBeenCalledTimes(1);
    cache.clear();
  });
});
