import { queryOptions } from '@tanstack/react-query';

import { type ApiClient, referencePreset } from '../../api';

export const airportSettingsKeys = {
  all: ['airport-settings'] as const,
  detail: () => [...airportSettingsKeys.all, 'detail'] as const,
};

export function airportSettingsQuery(client: ApiClient) {
  return queryOptions({
    ...referencePreset,
    queryKey: airportSettingsKeys.detail(),
    queryFn: async ({ signal }) => {
      const { data } = await client.GET('/api/v1/airport-settings', { signal });
      // The client throws for every response outside 2xx, so a result here has its body.
      return data!.data;
    },
  });
}
