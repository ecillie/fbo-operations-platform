import { mutationOptions, type QueryClient, type QueryKey } from '@tanstack/react-query';

import type { ApiClient } from '../../api';
import type { components } from '../../api/generated/v1.d';
import { airportSettingsKeys } from './queries';

export function updateAirportSettingsMutation(
  client: ApiClient,
  queryClient: QueryClient,
  { alsoRefetch = [] }: { alsoRefetch?: readonly QueryKey[] } = {},
) {
  return mutationOptions({
    mutationFn: async (body: components['schemas']['AirportSettingsRequest']) => {
      const { data } = await client.PUT('/api/v1/airport-settings', { body });
      // The client throws for every response outside 2xx, so a result here has its body.
      return data!.data;
    },
    onSuccess: async (settings) => {
      const queryKey = airportSettingsKeys.detail();
      // A read still in flight would otherwise overwrite the saved settings with older ones.
      await queryClient.cancelQueries({ queryKey, exact: true });
      queryClient.setQueryData(queryKey, settings);
      // Not awaited: the save has succeeded, however long these reads take.
      for (const other of alsoRefetch) {
        void queryClient.invalidateQueries({ queryKey: other });
      }
    },
  });
}
