import Box from '@mui/material/Box';
import Button from '@mui/material/Button';
import Typography from '@mui/material/Typography';
import { useQuery } from '@tanstack/react-query';

import { type ApiClient, ApiFailure, type Schemas } from '../../api';
import {
  EmptyState,
  formatInstant,
  LoadingState,
  PageLayout,
  StaleDataState,
  UnavailableState,
  useCan,
} from '../../shared';
import { airportSettingsQuery } from './queries';

export function AirportSettingsPage({
  client,
  onEdit,
  onSetUp,
}: {
  client: ApiClient;
  onEdit?: () => void;
  onSetUp?: () => void;
}) {
  const canWrite = useCan()('ADMINISTRATION_WRITE');
  const { data, dataUpdatedAt, error, isPending, refetch } = useQuery(airportSettingsQuery(client));

  function content() {
    // Settings already read stay on screen if a later refetch fails.
    if (data) {
      return (
        <>
          {error && (
            <Box sx={{ mb: 2 }}>
              <StaleDataState
                // When these values were read, not when the record was last changed.
                lastUpdated={formatInstant(new Date(dataUpdatedAt).toISOString(), data.timezone)}
                onRefresh={() => void refetch()}
              />
            </Box>
          )}
          <Details settings={data} />
        </>
      );
    }
    if (isPending) {
      return <LoadingState message="Loading the airport settings" />;
    }
    const failure = error instanceof ApiFailure ? error : undefined;
    if (failure?.code === 'AIRPORT_SETTINGS_NOT_FOUND') {
      return (
        <Box sx={{ display: 'flex', flexDirection: 'column', alignItems: 'flex-start', gap: 2 }}>
          <EmptyState message="No airport is set up yet." />
          {canWrite && (
            <Button variant="contained" onClick={onSetUp}>
              Set up airport
            </Button>
          )}
        </Box>
      );
    }
    return (
      <UnavailableState
        message="The airport settings could not be loaded."
        requestId={failure?.requestId}
        onRetry={() => void refetch()}
      />
    );
  }

  return (
    <PageLayout
      title="Airport settings"
      actions={
        data &&
        canWrite && (
          <Button variant="contained" onClick={onEdit}>
            Edit
          </Button>
        )
      }
    >
      {content()}
    </PageLayout>
  );
}

function Details({ settings }: { settings: Schemas['AirportSettings'] }) {
  const { icaoCode, name, iataCode, timezone, updatedAt } = settings;
  // formatInstant gives only the time of day, and the last update can be months old.
  const updatedOn = new Intl.DateTimeFormat('en-US', {
    timeZone: timezone,
    dateStyle: 'medium',
  }).format(new Date(updatedAt));
  const fields = [
    ['ICAO code', icaoCode],
    ['Name', name],
    ['IATA code', iataCode ?? 'None'],
    ['Timezone', timezone],
    ['Last updated', `${updatedOn}, ${formatInstant(updatedAt, timezone)}`],
  ];

  return (
    <Box component="dl" sx={{ m: 0 }}>
      {fields.map(([label, value]) => (
        <Box key={label} sx={{ mb: 2 }}>
          <Typography component="dt" variant="body2" color="textSecondary">
            {label}
          </Typography>
          <Typography component="dd" sx={{ m: 0, overflowWrap: 'anywhere' }}>
            {value}
          </Typography>
        </Box>
      ))}
    </Box>
  );
}
