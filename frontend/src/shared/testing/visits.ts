/** Visits and reads of them, as the API answers them. */
export interface ExampleVisit {
  visitId: string;
  tailNumber: string;
  status: 'EXPECTED' | 'INBOUND' | 'ON_RAMP' | 'DEPARTED' | 'CANCELLED';
  parkingSpotCode: string | null;
  estimatedArrivalAt: string | null;
  actualArrivalAt: string | null;
  estimatedDepartureAt: string | null;
  actualDepartureAt: string | null;
  notes: string | null;
  createdAt: string;
  updatedAt: string;
}

export const onRampVisit: ExampleVisit = {
  visitId: '1842',
  tailNumber: 'N172SP',
  status: 'ON_RAMP',
  parkingSpotCode: 'A1',
  estimatedArrivalAt: '2026-08-09T14:15:00Z',
  actualArrivalAt: '2026-08-09T14:07:11.432Z',
  estimatedDepartureAt: '2026-08-10T16:00:00Z',
  actualDepartureAt: null,
  notes: null,
  createdAt: '2026-08-08T10:03:27.125Z',
  updatedAt: '2026-08-09T14:07:11.441Z',
};

const meta = {
  requestId: '0198a6c1-2f31-7b0e-8a44-0242ac120002',
  timestamp: '2026-08-09T14:18:02.511Z',
};

/** One page of a visit list. By default it is the only one and holds every visit there is. */
export function visitListResponse(
  visits: ExampleVisit[],
  { number = 0, size = 25, totalElements = visits.length } = {},
) {
  return {
    data: visits,
    page: {
      number,
      size,
      totalElements,
      totalPages: Math.ceil(totalElements / size),
      sort: ['estimatedArrivalAt,asc', 'visitId,asc'],
    },
    meta,
  };
}

/** The read of one visit. It names a spot when the visit holds one. */
export function visitDetailResponse(visit: ExampleVisit = onRampVisit) {
  const { parkingSpotCode } = visit;
  return {
    data: {
      visit,
      aircraft: {
        manufacturerName: 'Cessna',
        modelName: '172 Skyhawk',
        categoryCode: 'PISTON',
        operationTypeCode: 'GENERAL_AVIATION',
        fuelTypeCode: 'AVGAS_100LL',
      },
      parking: parkingSpotCode
        ? { spotCode: parkingSpotCode, spotName: 'Stand 1', areaCode: 'APRON-1' }
        : null,
      serviceRequests: [],
      tasks: [],
    },
    meta,
  };
}
