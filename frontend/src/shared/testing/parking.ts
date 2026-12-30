const meta = {
  requestId: '0198a6c1-2f31-7b0e-8a44-0242ac120002',
  timestamp: '2026-08-09T14:18:02.511Z',
};

const recorded = {
  createdAt: '2026-08-09T14:03:27.125Z',
  updatedAt: '2026-08-09T14:03:27.125Z',
};

const rowA = {
  code: 'ROW_A',
  parentAreaCode: 'APRON-1',
  name: 'Row A',
  notes: null,
  active: true,
  open: true,
  children: [],
  ...recorded,
};

const apron = {
  code: 'APRON-1',
  parentAreaCode: null,
  name: 'Main apron',
  notes: null,
  active: true,
  open: true,
  children: [rowA],
  ...recorded,
};

export const areaTreeResponse = { data: [apron], meta };

export const areaResponse = { data: apron, meta };

/** A spot that is free to use, as the list answers it when no category was asked for. */
export function parkingSpot(code: string) {
  return {
    code,
    areaCode: 'APRON-1',
    name: `Stand ${code}`,
    notes: null,
    operationalStatus: 'AVAILABLE',
    occupied: false,
    available: true,
    preference: null,
    ...recorded,
  };
}

/** A spot as the list answers it for an aircraft category. */
export function rankedParkingSpot(
  code: string,
  preference: { rank: number; source: 'SPOT' | 'AREA'; sourceCode: string },
) {
  return { ...parkingSpot(code), preference };
}

/** One page of a paged list. */
export function pageResponse<Item>(
  data: Item[],
  { number = 0, size = 100, totalElements = data.length, totalPages = 1 } = {},
) {
  return {
    data,
    page: { number, size, totalElements, totalPages, sort: ['spotCode,asc'] },
    meta,
  };
}

export const spotResponse = { data: parkingSpot('A1'), meta };

export const areaPreferencesResponse = {
  data: [{ areaCode: 'APRON-1', categoryCode: 'JET', rank: 2, ...recorded }],
  meta,
};

export const spotPreferencesResponse = {
  data: [{ spotCode: 'A1', categoryCode: 'JET', rank: 1, ...recorded }],
  meta,
};

export const jetCategory = { code: 'JET', name: 'Jet', description: null };

export const pistonCategory = { code: 'PISTON', name: 'Piston', description: null };
