import Typography from '@mui/material/Typography';
import { Route, Routes, useParams } from 'react-router';

import type { ApiClient } from '../api';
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

// Stands in until the real spot picker is joined here.
const renderSpotPicker = ({ id }: PlacementPickerProps) => (
  <Typography id={id} color="textSecondary">
    Spots cannot be chosen yet.
  </Typography>
);

function VisitRoute(props: VisitRouteProps) {
  return (
    <VisitPage {...props} visitId={useParams().visitId!} renderSpotPicker={renderSpotPicker} />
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
