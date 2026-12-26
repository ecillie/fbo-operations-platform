import { queryOptions } from '@tanstack/react-query';

import { type ApiClient, referencePreset, unwrapEnvelope } from '../../api';

export const airportSettingsKeys = {
  all: ['airport-settings'] as const,
  detail: () => [...airportSettingsKeys.all, 'detail'] as const,
};

export function airportSettingsQuery(client: ApiClient) {
  return queryOptions({
    ...referencePreset,
    queryKey: airportSettingsKeys.detail(),
    queryFn: async ({ signal }) => {
      const result = await client.GET('/api/v1/airport-settings', { signal });
      return unwrapEnvelope(result, { unsafe: false });
    },
  });
}
