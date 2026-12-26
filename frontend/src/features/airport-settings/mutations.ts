import { mutationOptions, type QueryClient, type QueryKey } from '@tanstack/react-query';

import { type ApiClient, ApiFailure } from '../../api';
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
    onError: async (error) => {
      // A definite refusal saved nothing, so the cache still holds what the server has.
      if (!(error instanceof ApiFailure && error.kind === 'unknown-outcome')) {
        return;
      }
      const queryKey = airportSettingsKeys.detail();
      // A first read still in flight would otherwise be kept, and could predate the save.
      await queryClient.cancelQueries({ queryKey, exact: true });
      for (const stale of [queryKey, ...alsoRefetch]) {
        void queryClient.invalidateQueries({ queryKey: stale });
      }
    },
  });
}
