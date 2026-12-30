import type { ReactNode } from 'react';
import { Route, Routes, useParams } from 'react-router';

import type { ApiClient } from '../api';
import { AreaPage, NewAreaPage, NewSpotPage, ParkingPage, SpotPage } from '../features/parking';
import { useCan } from '../shared';
import { NotFoundPage } from './boundaries/BoundaryPages';
import { useSession } from './session/session';
import { RequireCapability } from './shell/RequireCapability';

type RecordRouteProps = { client: ApiClient; canEdit: boolean };

function AreaRoute(props: RecordRouteProps) {
  return <AreaPage {...props} code={useParams().code!} />;
}

function SpotRoute(props: RecordRouteProps) {
  return <SpotPage {...props} code={useParams().code!} />;
}

const forWriters = (page: ReactNode) => (
  <RequireCapability capability="PARKING_WRITE">{page}</RequireCapability>
);

/** The pages of the Parking section, at the addresses below /parking. */
export function ParkingRoutes() {
  const { session, api } = useSession();
  const canEdit = useCan()('PARKING_WRITE');
  // RequireSession has already turned a signed-out visitor away.
  if (session.status !== 'signed-in') {
    return null;
  }

  return (
    <Routes>
      <Route
        index
        element={<ParkingPage client={api} canEdit={canEdit} timeZone={session.airportTimezone} />}
      />
      <Route path="areas/:code" element={<AreaRoute client={api} canEdit={canEdit} />} />
      <Route path="spots/:code" element={<SpotRoute client={api} canEdit={canEdit} />} />
      <Route path="new-area" element={forWriters(<NewAreaPage client={api} />)} />
      <Route path="new-spot" element={forWriters(<NewSpotPage client={api} />)} />
      <Route path="*" element={<NotFoundPage />} />
    </Routes>
  );
}
