import Box from '@mui/material/Box';
import Button from '@mui/material/Button';
import Typography from '@mui/material/Typography';
import { useQuery } from '@tanstack/react-query';
import { useEffect, useRef, useState } from 'react';

import { type ApiClient, ApiFailure, type Schemas } from '../../api';
import {
  EmptyState,
  formatDatedInstant,
  formatInstant,
  LoadingState,
  PageLayout,
  SavedState,
  StaleDataState,
  UnavailableState,
  useCan,
} from '../../shared';
import { AirportSettingsEditor } from './AirportSettingsEditor';
import { airportSettingsQuery } from './queries';

export function AirportSettingsPage({ client }: { client: ApiClient }) {
  const canWrite = useCan()('ADMINISTRATION_WRITE');
  const { data, dataUpdatedAt, error, isPending, refetch } = useQuery(airportSettingsQuery(client));
  // Set while the form is open, without settings on first setup.
  const [form, setForm] = useState<{ settings?: Schemas['AirportSettings'] }>();
  const [rereading, setRereading] = useState(false);
  const [saved, setSaved] = useState(false);

  const page = useRef<HTMLDivElement>(null);
  const wasOpen = useRef(false);
  const isOpen = form !== undefined;

  // Closing the form removes the control that had focus, so the heading takes it.
  useEffect(() => {
    if (wasOpen.current && !isOpen) {
      page.current?.querySelector('h1')?.focus();
    }
    wasOpen.current = isOpen;
  }, [isOpen]);

  // Dropped, not only hidden, so typed values do not come back if the capability does.
  if (form && !canWrite) {
    setForm(undefined);
  }

  function open(settings?: Schemas['AirportSettings']) {
    setSaved(false);
    setForm({ settings });
  }

  async function edit() {
    setSaved(false);
    setRereading(true);
    const latest = await refetch();
    setRereading(false);
    // After a failed read the view stays, with the warning that it may be out of date.
    if (latest.isSuccess) {
      open(latest.data);
    }
  }

  function reload() {
    setForm(undefined);
    void refetch();
  }

  function content() {
    // Ahead of the read's states: a later read must not take the form, and what was typed, away.
    if (form) {
      return (
        <AirportSettingsEditor
          client={client}
          settings={form.settings}
          onSaved={() => {
            setForm(undefined);
            setSaved(true);
          }}
          onReload={reload}
          onCancel={() => setForm(undefined)}
        />
      );
    }
    // Settings already read stay on screen if a later refetch fails.
    if (data) {
      return (
        <>
          {saved && (
            <Box sx={{ mb: 2 }}>
              <SavedState />
            </Box>
          )}
          {error && (
            <Box sx={{ mb: 2 }}>
              <StaleDataState
                // When these values were read, not when the record was last changed.
                lastUpdated={formatInstant(
                  new Date(dataUpdatedAt).toISOString(),
                  displayZone(data.timezone),
                )}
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
            <Button variant="contained" onClick={() => open()}>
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
    <Box ref={page}>
      <PageLayout
        title="Airport settings"
        actions={
          !form &&
          data &&
          canWrite && (
            <Button variant="contained" loading={rereading} onClick={() => void edit()}>
              Edit
            </Button>
          )
        }
      >
        {content()}
      </PageLayout>
    </Box>
  );
}

// A saved zone this browser cannot format must not take the read view, and Edit, away. Times are
// then shown in UTC, which their zone label says.
function displayZone(timezone: string) {
  try {
    new Intl.DateTimeFormat('en-US', { timeZone: timezone });
    return timezone;
  } catch {
    return 'UTC';
  }
}

function Details({ settings }: { settings: Schemas['AirportSettings'] }) {
  const { icaoCode, name, iataCode, timezone, updatedAt } = settings;
  const fields = [
    ['ICAO code', icaoCode],
    ['Name', name],
    ['IATA code', iataCode ?? 'None'],
    ['Timezone', timezone],
    ['Last updated', formatDatedInstant(updatedAt, displayZone(timezone))],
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
