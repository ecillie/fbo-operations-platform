import Box from '@mui/material/Box';
import Typography from '@mui/material/Typography';

import type { Schemas } from '../../api';
import { formatDatedInstant, formatIdentifier, StatusChip, type StatusTone } from '../../shared';

const STATUSES: Record<Schemas['VisitStatus'], { label: string; tone: StatusTone }> = {
  EXPECTED: { label: 'Expected', tone: 'neutral' },
  INBOUND: { label: 'Inbound', tone: 'info' },
  ON_RAMP: { label: 'On ramp', tone: 'success' },
  DEPARTED: { label: 'Departed', tone: 'neutral' },
  CANCELLED: { label: 'Cancelled', tone: 'error' },
};

export interface VisitDetailsProps {
  detail: Schemas['AircraftVisitDetail'];
  /** The airport's IANA zone. */
  timeZone: string;
}

/** The visit itself, its aircraft and its spot. */
export function VisitDetails({ detail, timeZone }: VisitDetailsProps) {
  const { visit, aircraft, parking } = detail;
  const { parkingSpotCode } = visit;
  const status = STATUSES[visit.status];
  const time = (utc: string | null, missing: string) =>
    utc === null ? missing : formatDatedInstant(utc, timeZone);

  // After a change the spot's name may still be that of the spot the visit left.
  let spot = 'No spot';
  if (parkingSpotCode !== null) {
    spot = formatIdentifier(parkingSpotCode);
    if (parking?.spotCode === parkingSpotCode) {
      spot = `${spot}, ${parking.spotName}`;
    }
  }

  const fields = [
    ['Status', <StatusChip key="status" {...status} />],
    ['Aircraft', formatIdentifier(visit.tailNumber)],
    ['Model', `${aircraft.manufacturerName} ${aircraft.modelName}`],
    ['Category', formatIdentifier(aircraft.categoryCode)],
    ['Operation type', formatIdentifier(aircraft.operationTypeCode)],
    ['Fuel type', formatIdentifier(aircraft.fuelTypeCode)],
    ['Spot', spot],
    ['Estimated arrival', time(visit.estimatedArrivalAt, 'Not known')],
    ['Actual arrival', time(visit.actualArrivalAt, 'Not recorded')],
    ['Estimated departure', time(visit.estimatedDepartureAt, 'Not known')],
    ['Actual departure', time(visit.actualDepartureAt, 'Not recorded')],
    ['Notes', visit.notes ?? 'None'],
  ] as const;

  return (
    <Box component="dl" sx={{ m: 0 }}>
      {fields.map(([label, value]) => (
        <Box key={label} sx={{ mb: 2 }}>
          <Typography component="dt" variant="body2" color="textSecondary">
            {label}
          </Typography>
          <Typography
            component="dd"
            sx={{ m: 0, overflowWrap: 'anywhere', whiteSpace: 'pre-wrap' }}
          >
            {value}
          </Typography>
        </Box>
      ))}
    </Box>
  );
}
