import { type QueryKey, QueryObserver, type QueryObserverOptions } from '@tanstack/react-query';
import { afterEach, describe, expect, it, vi } from 'vitest';

import { createApiClient, createQueryClient } from '../../api';
import { contractResponse } from '../../shared/testing/contract';
import {
  contractHandler,
  offContractHandler,
  receivedRequests,
  server,
} from '../../shared/testing/server';
import {
  type ExampleVisit,
  onRampVisit,
  visitDetailResponse,
  visitListResponse,
} from '../../shared/testing/visits';
import {
  activeVisitsQuery,
  rampVisitsQuery,
  visitHistoryQuery,
  visitKeys,
  visitQuery,
} from './queries';

const LIST = '/api/v1/aircraft-visits';
const ONE = '/api/v1/aircraft-visits/{visitId}';

const client = createApiClient({
  session: { getCsrfToken: () => undefined, onRefused: vi.fn() },
});

const unsubscribers: (() => void)[] = [];

afterEach(() => {
  unsubscribers.splice(0).forEach((unsubscribe) => unsubscribe());
  vi.restoreAllMocks();
  vi.useRealTimers();
});

function answerList(status: number, body: unknown) {
  server.use(contractHandler(LIST, 'get', status, body));
}

function answerVisit(visit: ExampleVisit) {
  server.use(contractHandler(ONE, 'get', 200, visitDetailResponse(visit)));
}

function sentParameters() {
  return receivedRequests().map(({ url }) => [...new URL(url).searchParams].sort());
}

/** Watches the query as a mounted component does, and waits for its first answer. */
async function watch<Data, Key extends QueryKey>(
  options: QueryObserverOptions<Data, Error, Data, Data, Key>,
) {
  const observer = new QueryObserver(createQueryClient(), options);
  unsubscribers.push(observer.subscribe(() => {}));
  await vi.waitFor(() => expect(observer.getCurrentResult().isSuccess).toBe(true));
  return observer;
}

/** Lets the time pass and then any read it started finish. */
async function pass(observer: { getCurrentResult: () => { isFetching: boolean } }, ms: number) {
  await vi.advanceTimersByTimeAsync(ms);
  await vi.waitFor(() => expect(observer.getCurrentResult().isFetching).toBe(false));
}

describe('activeVisitsQuery', () => {
  it('reads a page of the visits that have not ended, by estimated arrival', async () => {
    answerList(200, visitListResponse([onRampVisit], { number: 1, totalElements: 26 }));

    const read = await createQueryClient().fetchQuery(activeVisitsQuery(client, {}, 1));

    expect(read.visits).toEqual([onRampVisit]);
    expect(read.page).toMatchObject({ number: 1, totalElements: 26, totalPages: 2 });
    expect(sentParameters()).toEqual([
      [
        ['page', '1'],
        ['size', '25'],
        ['sort', 'estimatedArrivalAt,asc'],
        ['status', 'EXPECTED'],
        ['status', 'INBOUND'],
        ['status', 'ON_RAMP'],
      ],
    ]);
  });

  it('sends the filters and keeps each filter and page under a key of its own', async () => {
    answerList(200, visitListResponse([onRampVisit]));
    const filters = { status: 'INBOUND', tailNumber: 'N172SP' } as const;
    const query = activeVisitsQuery(client, filters, 0);

    await createQueryClient().fetchQuery(query);

    expect(query.queryKey).toEqual(visitKeys.active(filters, 0));
    expect(query.queryKey.slice(0, 2)).toEqual(visitKeys.lists());
    expect(sentParameters()).toEqual([
      [
        ['page', '0'],
        ['size', '25'],
        ['sort', 'estimatedArrivalAt,asc'],
        ['status', 'INBOUND'],
        ['tailNumber', 'N172SP'],
      ],
    ]);
  });
});

describe('visitHistoryQuery', () => {
  it('reads a page of the ended visits, the last changed first', async () => {
    answerList(200, visitListResponse([]));
    const filters = { arrivalDateFrom: '2026-08-01', departureDateTo: '2026-08-09' };
    const query = visitHistoryQuery(client, filters, 0);

    await createQueryClient().fetchQuery(query);

    expect(query.queryKey).toEqual(visitKeys.history(filters, 0));
    expect(sentParameters()).toEqual([
      [
        ['arrivalDateFrom', '2026-08-01'],
        ['departureDateTo', '2026-08-09'],
        ['page', '0'],
        ['size', '25'],
        ['sort', 'updatedAt,desc'],
        ['status', 'CANCELLED'],
        ['status', 'DEPARTED'],
      ].sort(),
    ]);
  });

  it('reads only the chosen status', async () => {
    answerList(200, visitListResponse([]));

    await createQueryClient().fetchQuery(visitHistoryQuery(client, { status: 'CANCELLED' }, 0));

    expect(new URL(receivedRequests()[0].url).searchParams.getAll('status')).toEqual(['CANCELLED']);
  });
});

describe('rampVisitsQuery', () => {
  const visits = Array.from({ length: 150 }, (_, index) => ({
    ...onRampVisit,
    visitId: String(index + 1),
  }));

  function answerPages(answer: (page: number) => Response) {
    server.use(
      offContractHandler(LIST, 'get', (request) =>
        answer(Number(new URL(request.url).searchParams.get('page'))),
      ),
    );
  }

  /** The answer for one page of a ramp that holds `onRamp`. */
  function rampPage(onRamp: ExampleVisit[], number: number) {
    const listed = onRamp.slice(number * 100, (number + 1) * 100);
    const page = { number, size: 100, totalElements: onRamp.length };
    return contractResponse(LIST, 'get', 200, visitListResponse(listed, page))();
  }

  it('starts over when a visit leaves the ramp between two pages, which hides another', async () => {
    // Without the first visit, the 101st moves to the page that was already read.
    const remaining = visits.slice(1);
    let onRamp = visits;
    answerPages((page) => {
      const answer = rampPage(onRamp, page);
      onRamp = remaining;
      return answer;
    });

    await expect(createQueryClient().fetchQuery(rampVisitsQuery(client))).resolves.toEqual(
      remaining,
    );

    expect(sentParameters()).toEqual(
      ['0', '1', '0', '1', '0', '1'].map((page) => [
        ['page', page],
        ['size', '100'],
        ['sort', 'visitId,asc'],
        ['status', 'ON_RAMP'],
      ]),
    );
  });

  it('fails as a whole when a later page cannot be read', async () => {
    answerPages((page) =>
      page === 0 ? rampPage(visits, page) : new Response(null, { status: 404 }),
    );

    await expect(createQueryClient().fetchQuery(rampVisitsQuery(client))).rejects.toMatchObject({
      status: 404,
    });
    expect(receivedRequests()).toHaveLength(2);
  });

  it('reads once when no aircraft is on the ramp', async () => {
    answerList(200, visitListResponse([], { size: 100 }));

    await expect(createQueryClient().fetchQuery(rampVisitsQuery(client))).resolves.toEqual([]);

    expect(receivedRequests()).toHaveLength(1);
  });
});

describe('polling', () => {
  it.each([
    ['the active visits', () => watch(activeVisitsQuery(client, {}, 0))],
    ['the aircraft on the ramp', () => watch(rampVisitsQuery(client))],
    ['one visit', () => watch(visitQuery(client, '1842'))],
  ])('reads %s again every 10 seconds while the page is visible', async (_, start) => {
    vi.useFakeTimers();
    answerList(200, visitListResponse([onRampVisit]));
    answerVisit(onRampVisit);
    const observer = await start();

    await pass(observer, 10_000);
    expect(receivedRequests()).toHaveLength(2);
    await pass(observer, 10_000);
    expect(receivedRequests()).toHaveLength(3);

    vi.spyOn(document, 'visibilityState', 'get').mockReturnValue('hidden');
    await pass(observer, 30_000);
    expect(receivedRequests()).toHaveLength(3);
  });

  it('does not poll the history', async () => {
    vi.useFakeTimers();
    answerList(200, visitListResponse([]));
    const observer = await watch(visitHistoryQuery(client, {}, 0));

    await pass(observer, 5 * 60_000);

    expect(receivedRequests()).toHaveLength(1);
  });

  it.each(['DEPARTED', 'CANCELLED'] as const)(
    'stops reading a visit again once it is %s',
    async (status) => {
      vi.useFakeTimers();
      answerVisit(onRampVisit);
      const observer = await watch(visitQuery(client, '1842'));

      answerVisit({ ...onRampVisit, status });
      await pass(observer, 10_000);
      expect(observer.getCurrentResult().data?.visit.status).toBe(status);
      await pass(observer, 60_000);

      expect(receivedRequests()).toHaveLength(2);
    },
  );
});
