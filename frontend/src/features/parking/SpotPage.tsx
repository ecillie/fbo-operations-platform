import Alert from '@mui/material/Alert';
import Box from '@mui/material/Box';
import Button from '@mui/material/Button';
import Link from '@mui/material/Link';
import Typography from '@mui/material/Typography';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { type ReactNode, useEffect, useRef, useState } from 'react';
import { Link as RouterLink } from 'react-router';

import { type ApiClient, ApiFailure, type Schemas } from '../../api';
import {
  ChangedRecordState,
  EmptyState,
  LeaveWarning,
  LoadingState,
  PageLayout,
  UnavailableState,
  UnknownOutcomeState,
} from '../../shared';
import { areaPath } from './areaPath';
import { saveOutcome, useCheckedSave } from './checkedSave';
import {
  returnParkingSpotToServiceMutation,
  takeParkingSpotOutOfServiceMutation,
  updateParkingSpotMutation,
} from './mutations';
import { PreferenceEditor } from './PreferenceEditor';
import { parkingAreaTreeQuery, parkingKeys, parkingSpotQuery } from './queries';
import { SpotForm } from './SpotForm';

type ParkingSpot = Schemas['ParkingSpot'];

type SpotPageProps = {
  client: ApiClient;
  // The spot's code, from the address.
  code: string;
  canEdit: boolean;
  // What to show for the aircraft on an occupied spot, or null when it is not known.
  renderOccupant?: (spot: ParkingSpot) => ReactNode;
};

/** A refusal for an aircraft on the spot shows that the page's record is old, so it is read again. */
function useReadAgainWhenOccupied(failure: ApiFailure | null) {
  const queryClient = useQueryClient();
  useEffect(() => {
    if (failure?.code === 'PARKING_SPOT_OCCUPIED') {
      void queryClient.invalidateQueries({ queryKey: parkingKeys.spots() });
    }
  }, [failure, queryClient]);
}

function serviceStatusOf({ operationalStatus, occupied, available }: ParkingSpot) {
  if (operationalStatus === 'OUT_OF_SERVICE') {
    return 'Out of service';
  }
  // A spot has no area flag: a free spot in service is unavailable only in a closed area.
  if (!occupied && !available) {
    return 'In service, but not available because its area or an area above it is closed';
  }
  return 'In service';
}

/** The button that takes the spot out of service or returns it, and what the server said to it. */
function ServiceChange({ client, spot }: { client: ApiClient; spot: ParkingSpot }) {
  const queryClient = useQueryClient();
  const takeOut = useMutation(takeParkingSpotOutOfServiceMutation(client, queryClient));
  const giveBack = useMutation(returnParkingSpotToServiceMutation(client, queryClient));
  const error = takeOut.error ?? giveBack.error;
  const failure = error instanceof ApiFailure ? error : null;
  const pending = takeOut.isPending || giveBack.isPending;
  const succeeded = takeOut.isSuccess || giveBack.isSuccess;
  const inService = spot.operationalStatus === 'AVAILABLE';
  useReadAgainWhenOccupied(failure);

  // The button is disabled while pending, which drops focus.
  const button = useRef<HTMLButtonElement>(null);
  const outcome = useRef<HTMLDivElement>(null);
  useEffect(() => {
    if (failure) {
      outcome.current?.focus();
    } else if (succeeded) {
      button.current?.focus();
    }
  }, [failure, succeeded]);

  function change() {
    takeOut.reset();
    giveBack.reset();
    if (inService) {
      takeOut.mutate({ spotCode: spot.code, body: {} });
    } else {
      giveBack.mutate({ spotCode: spot.code });
    }
  }

  function message({ kind, code, message: text }: ApiFailure) {
    if (kind === 'unknown-outcome') {
      return <UnknownOutcomeState />;
    }
    if (code === 'PARKING_SPOT_OCCUPIED') {
      return (
        <Alert severity="error">
          An aircraft stands on spot {spot.code}, so it was not taken out of service. Nothing was
          changed.
        </Alert>
      );
    }
    return <Alert severity="error">{text}</Alert>;
  }

  return (
    <Box sx={{ display: 'flex', flexDirection: 'column', alignItems: 'flex-start', gap: 2 }}>
      {failure && (
        <Box ref={outcome} tabIndex={-1}>
          {message(failure)}
        </Box>
      )}
      <Button ref={button} variant="outlined" loading={pending} onClick={change}>
        {inService ? 'Take out of service' : 'Return to service'}
      </Button>
    </Box>
  );
}

function Spot({ client, code, canEdit, renderOccupant }: SpotPageProps) {
  const queryClient = useQueryClient();
  const spotQuery = parkingSpotQuery(client, code);
  const { data: spot, error, isFetching, isPending, refetch } = useQuery(spotQuery);
  const tree = useQuery(parkingAreaTreeQuery(client));
  const areaName = (area: string | null) => areaPath(tree.data ?? [], area!);

  const save = useCheckedSave({
    // A cached record being read again is not yet what the form should open with.
    record: isFetching ? undefined : spot,
    read: async () => {
      // A read already under way could predate a change.
      await queryClient.cancelQueries({ queryKey: spotQuery.queryKey, exact: true });
      const current = await queryClient.fetchQuery({
        ...spotQuery,
        staleTime: 0,
        // A read held while offline would send the save later, on reconnect.
        networkMode: 'always',
      });
      // The area may be one the tree does not hold yet.
      void queryClient.invalidateQueries({ queryKey: parkingKeys.areaTree() });
      return current;
    },
    mutation: updateParkingSpotMutation(client, queryClient),
    variables: (body: Schemas['ParkingSpotUpdateRequest']) => ({ spotCode: code, body }),
    compared: [
      { field: 'areaCode', label: 'Area', shown: areaName },
      { field: 'name', label: 'Name' },
      { field: 'notes', label: 'Notes' },
    ],
  });
  const { opened, conflict, saved, failure, readFailure } = save;
  useReadAgainWhenOccupied(failure);

  // Save is disabled while pending, which drops focus. The form's error summary takes it for the
  // refusals it shows; the message here takes it for the others.
  const outcome = useRef<HTMLDivElement>(null);
  const conflicting = conflict !== undefined;
  useEffect(() => {
    outcome.current?.focus();
  }, [conflicting, saved, failure, readFailure]);

  // Taking the new version removes the button that was pressed.
  const heading = useRef<HTMLHeadingElement>(null);
  const [taken, setTaken] = useState(0);
  useEffect(() => {
    if (taken) {
      heading.current?.focus();
    }
  }, [taken]);

  if (!spot) {
    if (isPending) {
      return (
        <PageLayout title="Parking spot">
          <LoadingState message="Loading the parking spot" />
        </PageLayout>
      );
    }
    const unavailable = error instanceof ApiFailure ? error : undefined;
    if (unavailable?.code === 'PARKING_SPOT_NOT_FOUND') {
      return (
        <PageLayout title="Parking spot not found">
          <EmptyState message={`There is no parking spot with the code ${code}.`} />
          <Link component={RouterLink} to="/parking">
            Back to Parking
          </Link>
        </PageLayout>
      );
    }
    return (
      <PageLayout title="Parking spot">
        <UnavailableState
          message="The parking spot could not be loaded."
          requestId={unavailable?.requestId}
          onRetry={() => void refetch()}
        />
      </PageLayout>
    );
  }

  function form() {
    if (!tree.data || !opened) {
      if (tree.isError) {
        return (
          <UnavailableState
            message="The parking areas could not be loaded."
            requestId={tree.error instanceof ApiFailure ? tree.error.requestId : undefined}
            onRetry={() => void tree.refetch()}
          />
        );
      }
      return <LoadingState message="Loading the form" />;
    }
    // Moving an occupied spot into a closed area is refused. The page says it, not the form.
    const occupied = failure?.code === 'PARKING_SPOT_OCCUPIED';
    let shown = saveOutcome(save);
    if (conflict) {
      shown = (
        <ChangedRecordState
          changes={conflict.changes}
          saving={save.saving}
          onSaveAnyway={conflict.saveAnyway}
          onTakeNew={() => {
            conflict.takeNew();
            setTaken((count) => count + 1);
          }}
        />
      );
    } else if (occupied) {
      shown = (
        <Alert severity="error">
          An aircraft stands on spot {code}, so it cannot move to a closed area. Nothing was
          changed.
        </Alert>
      );
    }
    return (
      <>
        {shown && (
          <Box ref={outcome} tabIndex={-1} sx={{ mb: 2 }}>
            {shown}
          </Box>
        )}
        <SpotForm
          key={opened.version}
          record={opened.record}
          areas={tree.data}
          saving={save.saving}
          failure={occupied ? null : failure}
          onSubmit={save.submit}
          onUnsavedChange={save.setUnsaved}
        />
      </>
    );
  }

  const data: [string, ReactNode][] = [
    ['Code', spot.code],
    ['Area', areaName(spot.areaCode)],
    ['Notes', spot.notes?.trim() ? spot.notes : 'None'],
    ['Service status', serviceStatusOf(spot)],
    ['Occupancy', spot.occupied ? 'Occupied' : 'Not occupied'],
    ['Aircraft', spot.occupied ? (renderOccupant?.(spot) ?? 'Aircraft not known') : 'None'],
  ];

  return (
    <PageLayout title={spot.name}>
      <Box sx={{ display: 'flex', flexDirection: 'column', gap: 4 }}>
        <Box sx={{ display: 'flex', flexDirection: 'column', gap: 2 }}>
          <Box component="dl" sx={{ m: 0 }}>
            {data.map(([term, value]) => (
              <Box key={term} sx={{ display: 'flex', gap: 1 }}>
                <Typography component="dt" sx={{ fontWeight: 'bold' }}>
                  {term}
                </Typography>
                <Typography component="dd" sx={{ m: 0, whiteSpace: 'pre-wrap' }}>
                  {value}
                </Typography>
              </Box>
            ))}
          </Box>
          {canEdit && <ServiceChange client={client} spot={spot} />}
        </Box>
        {canEdit && (
          <Box component="section">
            <Typography ref={heading} component="h2" variant="h6" tabIndex={-1} gutterBottom>
              Edit details
            </Typography>
            {form()}
          </Box>
        )}
        <Box component="section">
          <Typography component="h2" variant="h6" gutterBottom>
            Aircraft preferences
          </Typography>
          <PreferenceEditor
            client={client}
            target={{ kind: 'spot', code: spot.code }}
            canEdit={canEdit}
          />
        </Box>
      </Box>
      <LeaveWarning
        when={canEdit && save.unsaved}
        message="What you typed is not saved. If you leave, it is lost."
      />
    </PageLayout>
  );
}

/** The page of one parking spot: its data, its aircraft preferences and its service status. */
export function SpotPage(props: SpotPageProps) {
  // What was typed for one spot must not carry over to another.
  return <Spot key={props.code} {...props} />;
}
