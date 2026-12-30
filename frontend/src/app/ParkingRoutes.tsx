import Link from '@mui/material/Link';
import { useQuery } from '@tanstack/react-query';
import type { ReactNode } from 'react';
import { Link as RouterLink, Route, Routes, useParams } from 'react-router';

import type { ApiClient, Schemas } from '../api';
import { AreaPage, NewAreaPage, NewSpotPage, ParkingPage, SpotPage } from '../features/parking';
import { rampVisitsQuery } from '../features/ramp-operations';
import { formatIdentifier, useCan } from '../shared';
import { NotFoundPage } from './boundaries/BoundaryPages';
import { useSession } from './session/session';
import { RequireCapability } from './shell/RequireCapability';

type RecordRouteProps = { client: ApiClient; canEdit: boolean };

/**
 * Names the aircraft on an occupied spot, linked to its visit. Answers nothing when the worker may
 * not read visits or the visits on the ramp do not say, and the parking pages say so themselves.
 */
function useRenderOccupant(client: ApiClient) {
  const canReadVisits = useCan()('VISITS_READ');
  const { data, isError } = useQuery({ ...rampVisitsQuery(client), enabled: canReadVisits });
  // The last answer stays cached after a failed read, and may name an aircraft that has left.
  const visits = canReadVisits && !isError ? data : undefined;

  return ({ code }: Schemas['ParkingSpot']) => {
    const visit = visits?.find(({ parkingSpotCode }) => parkingSpotCode === code);
    return (
      visit && (
        <Link component={RouterLink} to={`/visits/${encodeURIComponent(visit.visitId)}`}>
          {formatIdentifier(visit.tailNumber)}
        </Link>
      )
    );
  };
}

function OverviewRoute(props: RecordRouteProps & { timeZone: string }) {
  return <ParkingPage {...props} renderOccupant={useRenderOccupant(props.client)} />;
}

function AreaRoute(props: RecordRouteProps) {
  return <AreaPage {...props} code={useParams().code!} />;
}

function SpotRoute(props: RecordRouteProps) {
  const renderOccupant = useRenderOccupant(props.client);
  return <SpotPage {...props} code={useParams().code!} renderOccupant={renderOccupant} />;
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
        element={
          <OverviewRoute client={api} canEdit={canEdit} timeZone={session.airportTimezone} />
        }
      />
      <Route path="areas/:code" element={<AreaRoute client={api} canEdit={canEdit} />} />
      <Route path="spots/:code" element={<SpotRoute client={api} canEdit={canEdit} />} />
      <Route path="new-area" element={forWriters(<NewAreaPage client={api} />)} />
      <Route path="new-spot" element={forWriters(<NewSpotPage client={api} />)} />
      <Route path="*" element={<NotFoundPage />} />
    </Routes>
  );
}
