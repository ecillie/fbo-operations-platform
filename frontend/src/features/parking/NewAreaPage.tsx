import Alert from '@mui/material/Alert';
import Box from '@mui/material/Box';
import Link from '@mui/material/Link';
import Typography from '@mui/material/Typography';
import {
  useMutation,
  type UseMutationOptions,
  useQuery,
  useQueryClient,
} from '@tanstack/react-query';
import { type ReactNode, useEffect, useRef, useState } from 'react';
import { Link as RouterLink, Navigate } from 'react-router';

import { type ApiClient, ApiFailure, type Schemas } from '../../api';
import {
  LeaveWarning,
  LoadingState,
  PageLayout,
  UnavailableState,
  UnknownOutcomeState,
} from '../../shared';
import { AreaForm } from './AreaForm';
import { createParkingAreaMutation } from './mutations';
import { parkingAreaTreeQuery } from './queries';

export function NewAreaPage({ client }: { client: ApiClient }) {
  return (
    <NewRecordPage
      client={client}
      title="New parking area"
      noun="area"
      path="/parking/areas"
      mutation={createParkingAreaMutation(client, useQueryClient())}
      form={(props) => <AreaForm {...props} />}
    />
  );
}

/** The page around the form of a new area or spot, up to the record's own page. */
export function NewRecordPage<Answer extends { code: string }, Body extends { code: string }>({
  client,
  title,
  noun,
  path,
  mutation,
  form,
}: {
  client: ApiClient;
  title: string;
  noun: 'area' | 'spot';
  // Where the record pages are, without the code.
  path: string;
  mutation: UseMutationOptions<Answer, Error, Body>;
  form: (props: {
    areas: Schemas['ParkingArea'][];
    saving: boolean;
    failure: ApiFailure | null;
    onSubmit: (body: Body) => void;
    onUnsavedChange: (unsaved: boolean) => void;
  }) => ReactNode;
}) {
  const { data: areas, error, isPending, refetch } = useQuery(parkingAreaTreeQuery(client));
  const save = useMutation(mutation);
  const [unsaved, setUnsaved] = useState(false);
  const failure = save.error instanceof ApiFailure ? save.error : null;

  // Save is disabled while pending, which drops focus. The form's error summary takes it for the
  // refusals it shows; the message here takes it for the others.
  const outcome = useRef<HTMLDivElement>(null);
  useEffect(() => {
    outcome.current?.focus();
  }, [failure]);

  // In place of the form and its warning, so that the page's own move is not stopped.
  if (save.isSuccess) {
    return <Navigate to={`${path}/${encodeURIComponent(save.data.code)}`} replace />;
  }

  function message() {
    if (failure?.kind === 'unknown-outcome') {
      // No answer named the record, so this is the code as sent, in the server's letter case.
      const code = save.variables!.code.toUpperCase();
      return (
        <>
          <UnknownOutcomeState />
          <Typography sx={{ mt: 1 }}>
            The {noun} {code} may already exist.
          </Typography>
          <Link component={RouterLink} to={`${path}/${encodeURIComponent(code)}`}>
            Look for {noun} {code}
          </Link>
        </>
      );
    }
    if (failure?.code === 'CONCURRENT_MODIFICATION') {
      return <Alert severity="warning">Nothing was saved. You can send the form again.</Alert>;
    }
    return null;
  }

  function content() {
    // Areas already read stay, so a later failed read does not take the typed values away.
    if (areas) {
      const shown = message();
      return (
        <>
          {shown && (
            <Box ref={outcome} tabIndex={-1} sx={{ mb: 2 }}>
              {shown}
            </Box>
          )}
          {form({
            areas,
            saving: save.isPending,
            failure,
            onSubmit: (body) => save.mutate(body),
            onUnsavedChange: setUnsaved,
          })}
          <LeaveWarning
            when={unsaved}
            message="What you typed is not saved. If you leave, it is lost."
          />
        </>
      );
    }
    if (isPending) {
      return <LoadingState message="Loading the parking areas" />;
    }
    return (
      <UnavailableState
        message="The parking areas could not be loaded."
        requestId={error instanceof ApiFailure ? error.requestId : undefined}
        onRetry={() => void refetch()}
      />
    );
  }

  return <PageLayout title={title}>{content()}</PageLayout>;
}
