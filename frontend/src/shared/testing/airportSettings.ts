/** A read or save of the airport settings, as the API answers it. */
export const settingsResponse = {
  data: {
    icaoCode: 'KSYN',
    name: 'Synthetic Field',
    iataCode: null,
    timezone: 'America/New_York',
    createdAt: '2026-08-09T14:03:27.125Z',
    updatedAt: '2026-08-09T14:03:27.125Z',
  },
  meta: {
    requestId: '0198a6c1-2f31-7b0e-8a44-0242ac120002',
    timestamp: '2026-08-09T14:18:02.511Z',
  },
};

export const saveRequest = {
  icaoCode: 'KSYN',
  name: 'Synthetic Field',
  iataCode: null,
  timezone: 'America/New_York',
  reason: 'Initial setup of the airport.',
};
