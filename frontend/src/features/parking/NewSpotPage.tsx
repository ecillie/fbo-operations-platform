import { useQueryClient } from '@tanstack/react-query';

import type { ApiClient } from '../../api';
import { createParkingSpotMutation } from './mutations';
import { NewRecordPage } from './NewAreaPage';
import { SpotForm } from './SpotForm';

export function NewSpotPage({ client }: { client: ApiClient }) {
  return (
    <NewRecordPage
      client={client}
      title="New parking spot"
      noun="spot"
      path="/parking/spots"
      mutation={createParkingSpotMutation(client, useQueryClient())}
      form={(props) => <SpotForm {...props} />}
    />
  );
}
