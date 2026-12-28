import Alert from '@mui/material/Alert';
import Box from '@mui/material/Box';
import Button from '@mui/material/Button';
import Typography from '@mui/material/Typography';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';

import { type ApiClient, ApiFailure, type Schemas } from '../../api';
import {
  ConflictState,
  EmptyState,
  formatInstant,
  LoadingState,
  PageLayout,
  StaleDataState,
  UnavailableState,
  UnknownOutcomeState,
  useCan,
} from '../../shared';
import { FilledAfterMount } from '../../shared/states/States';
import { AirportSettingsForm } from './AirportSettingsForm';
import { updateAirportSettingsMutation } from './mutations';
import { airportSettingsQuery } from './queries';

export function AirportSettingsPage({ client }: { client: ApiClient }) {
  const canWrite = useCan()('ADMINISTRATION_WRITE');
  const { data, dataUpdatedAt, error, isPending, refetch } = useQuery(airportSettingsQuery(client));
  const save = useMutation(updateAirportSettingsMutation(client, useQueryClient()));
  // Set while the form is open, without settings on first setup.
  const [form, setForm] = useState<{ settings?: Schemas['AirportSettings'] }>();
  const [rereading, setRereading] = useState(false);
  const [saved, setSaved] = useState(false);
  // Tells the form that a new answer arrived, so it moves focus to its error summary.
  const [failedSaves, setFailedSaves] = useState(0);

  // Dropped, not only hidden, so typed values do not come back if the capability does.
  if (form && !canWrite) {
    setForm(undefined);
  }

  function open(settings?: Schemas['AirportSettings']) {
    // Detaches an earlier save still in flight, which would otherwise close this form.
    save.reset();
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

  function submit(body: Schemas['AirportSettingsRequest']) {
    save.mutate(body, {
      onSuccess: () => {
        setForm(undefined);
        setSaved(true);
      },
      onError: () => setFailedSaves((previous) => previous + 1),
    });
  }

  function reload() {
    setForm(undefined);
    void refetch();
  }

  function content() {
    // Ahead of the read's states: a later read must not take the form, and what was typed, away.
    if (form) {
      const failure = save.error instanceof ApiFailure ? save.error : undefined;
      const conflict = failure?.kind === 'conflict';
      const unknown = failure?.kind === 'unknown-outcome';
      return (
        <>
          {(conflict || unknown) && (
            <Box sx={{ mb: 2 }}>
              {conflict ? <ConflictState onReload={reload} /> : <UnknownOutcomeState />}
            </Box>
          )}
          <AirportSettingsForm
            settings={form.settings}
            onSubmit={submit}
            onCancel={() => setForm(undefined)}
            pending={save.isPending}
            serverErrors={failure && !conflict && !unknown ? refusalErrors(failure) : undefined}
            attempt={failedSaves}
          />
        </>
      );
    }
    // Settings already read stay on screen if a later refetch fails.
    if (data) {
      return (
        <>
          {saved && (
            // The live region holds only the message, as in the shared outcome states.
            <Alert role="none" severity="success" sx={{ mb: 2 }}>
              <div role="status">
                <FilledAfterMount>Saved</FilledAfterMount>
              </div>
            </Alert>
          )}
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
  );
}

// A 400 lists its fields, a broken rule names one in details, and other refusals name none.
function refusalErrors({ fieldErrors, details, message }: ApiFailure) {
  return fieldErrors.length ? [...fieldErrors] : [{ field: details?.field, message }];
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
