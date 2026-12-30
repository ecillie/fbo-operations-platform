import { queryOptions } from '@tanstack/react-query';

import {
  activeWorkPreset,
  type ApiClient,
  historyPreset,
  type Schemas,
  unwrapEnvelope,
} from '../../api';

type VisitStatus = Schemas['VisitStatus'];

export interface ActiveVisitFilters {
  status?: Extract<VisitStatus, 'EXPECTED' | 'INBOUND' | 'ON_RAMP'>;
  tailNumber?: string;
}

/** The dates are days at the airport, and each window includes both of its dates. */
export interface VisitHistoryFilters {
  status?: Extract<VisitStatus, 'DEPARTED' | 'CANCELLED'>;
  tailNumber?: string;
  arrivalDateFrom?: string;
  arrivalDateTo?: string;
  departureDateFrom?: string;
  departureDateTo?: string;
}

const PAGE_SIZE = 25;
// The largest page the API gives.
const RAMP_PAGE_SIZE = 100;

export const visitKeys = {
  all: ['visits'] as const,
  lists: () => [...visitKeys.all, 'list'] as const,
  active: (filters: ActiveVisitFilters, page: number) =>
    [...visitKeys.lists(), 'active', filters, page] as const,
  history: (filters: VisitHistoryFilters, page: number) =>
    [...visitKeys.lists(), 'history', filters, page] as const,
  ramp: () => [...visitKeys.lists(), 'ramp'] as const,
  detail: (visitId: string) => [...visitKeys.all, 'detail', visitId] as const,
};

type ListParameters = Omit<VisitHistoryFilters, 'status'> & {
  status: VisitStatus[];
  sort: ('estimatedArrivalAt,asc' | 'updatedAt,desc' | 'visitId,asc')[];
  page: number;
  size: number;
};

async function readVisitPage(client: ApiClient, query: ListParameters, signal: AbortSignal) {
  const result = await client.GET('/api/v1/aircraft-visits', { params: { query }, signal });
  const visits = unwrapEnvelope(result, { unsafe: false });
  return { visits, page: result.data!.page };
}

/** One page of the visits that have not ended, by estimated arrival. Pages count from 0. */
export function activeVisitsQuery(client: ApiClient, filters: ActiveVisitFilters, page: number) {
  const { status, ...rest } = filters;
  return queryOptions({
    ...activeWorkPreset,
    queryKey: visitKeys.active(filters, page),
    queryFn: ({ signal }) =>
      readVisitPage(
        client,
        {
          ...rest,
          status: status ? [status] : ['EXPECTED', 'INBOUND', 'ON_RAMP'],
          sort: ['estimatedArrivalAt,asc'],
          page,
          size: PAGE_SIZE,
        },
        signal,
      ),
  });
}

/** One page of the departed and cancelled visits, the last changed first. Pages count from 0. */
export function visitHistoryQuery(client: ApiClient, filters: VisitHistoryFilters, page: number) {
  const { status, ...rest } = filters;
  return queryOptions({
    ...historyPreset,
    queryKey: visitKeys.history(filters, page),
    queryFn: ({ signal }) =>
      readVisitPage(
        client,
        {
          ...rest,
          status: status ? [status] : ['DEPARTED', 'CANCELLED'],
          sort: ['updatedAt,desc'],
          page,
          size: PAGE_SIZE,
        },
        signal,
      ),
  });
}

/** Every visit on the ramp. A page that cannot be read fails the whole read. */
export function rampVisitsQuery(client: ApiClient) {
  return queryOptions({
    ...activeWorkPreset,
    queryKey: visitKeys.ramp(),
    queryFn: async ({ signal }) => {
      // A visit that moves to a later page while the pages are read is listed twice.
      const byId = new Map<string, Schemas['AircraftVisit']>();
      let next = 0;
      let totalPages: number;
      do {
        const { visits, page } = await readVisitPage(
          client,
          { status: ['ON_RAMP'], sort: ['visitId,asc'], page: next, size: RAMP_PAGE_SIZE },
          signal,
        );
        for (const visit of visits) {
          byId.set(visit.visitId, visit);
        }
        totalPages = page.totalPages;
        next += 1;
      } while (next < totalPages);
      return [...byId.values()];
    },
  });
}

/** One visit with its aircraft and spot. An ended visit cannot change, so it is not polled. */
export function visitQuery(client: ApiClient, visitId: string) {
  return queryOptions({
    ...activeWorkPreset,
    // The type is written out because the data's type is inferred from these same options.
    refetchInterval: (query: { state: { data?: Schemas['AircraftVisitDetail'] } }) => {
      const status = query.state.data?.visit.status;
      return status === 'DEPARTED' || status === 'CANCELLED'
        ? false
        : activeWorkPreset.refetchInterval;
    },
    queryKey: visitKeys.detail(visitId),
    queryFn: async ({ signal }) => {
      const result = await client.GET('/api/v1/aircraft-visits/{visitId}', {
        params: { path: { visitId } },
        signal,
      });
      return unwrapEnvelope(result, { unsafe: false });
    },
  });
}
