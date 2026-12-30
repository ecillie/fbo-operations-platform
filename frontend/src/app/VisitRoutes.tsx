import { useCallback } from 'react';
import { Route, Routes, useParams } from 'react-router';

import type { ApiClient } from '../api';
import { parkingKeys, SpotPicker } from '../features/parking';
import {
  ActiveVisitsPage,
  NewVisitPage,
  type PlacementPickerProps,
  VisitHistoryPage,
  VisitPage,
} from '../features/ramp-operations';
import { useCan } from '../shared';
import { NotFoundPage } from './boundaries/BoundaryPages';
import { useSession } from './session/session';
import { RequireCapability } from './shell/RequireCapability';

type VisitRouteProps = { client: ApiClient; timeZone: string; canEdit: boolean };

// A change to a visit can change which spots are occupied.
const ALSO_REFETCH = [parkingKeys.all];

function VisitRoute(props: VisitRouteProps) {
  const { client } = props;
  const renderSpotPicker = useCallback(
    (picker: PlacementPickerProps) => <SpotPicker {...picker} client={client} />,
    [client],
  );
  return (
    <VisitPage
      {...props}
      visitId={useParams().visitId!}
      renderSpotPicker={renderSpotPicker}
      alsoRefetch={ALSO_REFETCH}
    />
  );
}

/** The pages of the Visits section, at the addresses below /visits. */
export function VisitRoutes() {
  const { session, api } = useSession();
  const canEdit = useCan()('VISITS_WRITE');
  // RequireSession has already turned a signed-out visitor away.
  if (session.status !== 'signed-in') {
    return null;
  }
  const props = { client: api, timeZone: session.airportTimezone, canEdit };

  return (
    <Routes>
      <Route index element={<ActiveVisitsPage {...props} />} />
      <Route path="history" element={<VisitHistoryPage {...props} />} />
      <Route
        path="new"
        element={
          <RequireCapability capability="VISITS_WRITE">
            <NewVisitPage {...props} />
          </RequireCapability>
        }
      />
      <Route path=":visitId" element={<VisitRoute {...props} />} />
      <Route path="*" element={<NotFoundPage />} />
    </Routes>
  );
}
