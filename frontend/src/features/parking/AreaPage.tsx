import Alert from '@mui/material/Alert';
import Box from '@mui/material/Box';
import Button from '@mui/material/Button';
import Link from '@mui/material/Link';
import Typography from '@mui/material/Typography';
import {
  useMutation,
  type UseMutationOptions,
  useQuery,
  useQueryClient,
} from '@tanstack/react-query';
import { useEffect, useRef, useState } from 'react';
import { Link as RouterLink } from 'react-router';

import { type ApiClient, ApiFailure, type Schemas } from '../../api';
import {
  type ChangedField,
  ChangedRecordState,
  EmptyState,
  LeaveWarning,
  LoadingState,
  PageLayout,
  SavedState,
  UnavailableState,
  UnknownOutcomeState,
} from '../../shared';
import { AreaForm } from './AreaForm';
import {
  activateParkingAreaMutation,
  deactivateParkingAreaMutation,
  updateParkingAreaMutation,
} from './mutations';
import { PreferenceEditor } from './PreferenceEditor';
import { parkingAreaQuery, parkingAreaTreeQuery, parkingKeys } from './queries';

type ParkingArea = Schemas['ParkingArea'];

type AreaPageProps = {
  client: ApiClient;
  // The area's code, from the address.
  code: string;
  canEdit: boolean;
};

/** A field of the form, compared between the record it opened with and the record as it is now. */
type ComparedField<Body> = {
  field: keyof Body;
  label: string;
  shown?: (value: string | null) => string;
};

/**
 * Saving a record from a form that reads it once. Save reads the record again first, and when a
 * field of the form changed since the form opened, nothing is sent until the person has chosen.
 */
function useCheckedSave<
  Body extends { [Field in keyof Body]: string | null },
  Item extends Body,
  Answer extends Item,
  Variables,
>({
  record,
  read,
  mutation,
  variables,
  compared,
}: {
  // The record to open the form with, once there is one.
  record: Item | undefined;
  // Reads the record past the cache.
  read: () => Promise<Item>;
  mutation: UseMutationOptions<Answer, Error, Variables>;
  variables: (body: Body) => Variables;
  compared: ComparedField<Body>[];
}) {
  const save = useMutation(mutation);
  // The record the form opened with. A new version mounts the form again.
  const [opened, setOpened] = useState<{ record: Item; version: number }>();
  const [unsaved, setUnsaved] = useState(false);
  const [checking, setChecking] = useState(false);
  const [readFailure, setReadFailure] = useState<ApiFailure>();
  const [conflict, setConflict] = useState<{ current: Item; body: Body }>();

  if (!opened && record) {
    setOpened({ record, version: 0 });
  }

  // A read still under way when the person leaves must not be followed by a save.
  const mounted = useRef(true);
  useEffect(() => {
    mounted.current = true;
    return () => {
      mounted.current = false;
    };
  }, []);

  function open(next: Item) {
    setOpened((now) => ({ record: next, version: now!.version + 1 }));
    // The new form starts clean and does not say so.
    setUnsaved(false);
  }

  function send(body: Body) {
    setConflict(undefined);
    save.mutate(variables(body), { onSuccess: open });
  }

  async function submit(body: Body) {
    save.reset();
    setConflict(undefined);
    setReadFailure(undefined);
    setChecking(true);
    let current: Item;
    try {
      current = await read();
    } catch (error) {
      setReadFailure(error as ApiFailure);
      return;
    } finally {
      setChecking(false);
    }
    if (!mounted.current) {
      return;
    }
    const before = opened!.record;
    if (compared.some(({ field }) => before[field] !== current[field])) {
      setConflict({ current, body });
    } else {
      send(body);
    }
  }

  const changes: ChangedField[] = conflict
    ? compared
        .filter(({ field }) => opened!.record[field] !== conflict.current[field])
        .map(({ field, label, shown = (value) => value ?? '' }) => ({
          label,
          opened: shown(opened!.record[field]),
          current: shown(conflict.current[field]),
          typed: shown(conflict.body[field]),
        }))
    : [];

  return {
    opened,
    unsaved,
    setUnsaved,
    saving: checking || save.isPending,
    saved: save.isSuccess,
    failure: save.error instanceof ApiFailure ? save.error : null,
    readFailure,
    conflict: conflict && {
      changes,
      saveAnyway: () => {
        // The person has seen this version, so only a further change is asked about.
        setOpened((now) => ({ record: conflict.current, version: now!.version }));
        send(conflict.body);
      },
      takeNew: () => {
        setConflict(undefined);
        open(conflict.current);
      },
    },
    submit: (body: Body) => void submit(body),
  };
}

/** What became of a save, for the outcomes the form does not show. */
function saveOutcome({
  saved,
  failure,
  readFailure,
}: {
  saved: boolean;
  failure: ApiFailure | null;
  readFailure: ApiFailure | undefined;
}) {
  if (saved) {
    return <SavedState />;
  }
  if (readFailure) {
    return (
      <UnavailableState
        message="Nothing was saved, because the current record could not be read. You can send the form again."
        requestId={readFailure.requestId}
      />
    );
  }
  if (failure?.kind === 'unknown-outcome') {
    return <UnknownOutcomeState />;
  }
  if (
    failure?.kind === 'network' ||
    failure?.kind === 'timeout' ||
    failure?.code === 'CONCURRENT_MODIFICATION'
  ) {
    return <Alert severity="warning">Nothing was saved. You can send the form again.</Alert>;
  }
  return null;
}

/** The full path of an area, or its code when the tree does not hold it. */
function areaPath(areas: ParkingArea[], code: string): string {
  const find = (level: ParkingArea[], above: string): string | undefined => {
    for (const area of level) {
      const path = above + area.name;
      const found = area.code === code ? path : find(area.children, `${path} / `);
      if (found) {
        return found;
      }
    }
    return undefined;
  };
  return find(areas, '') ?? code;
}

function statusOf({ active, open }: ParkingArea) {
  if (!active) {
    return 'Closed';
  }
  return open ? 'Open' : 'Closed, because an area above it is closed';
}

/** The button that closes or reopens the area, and what the server said to it. */
function AreaStatusChange({ client, area }: { client: ApiClient; area: ParkingArea }) {
  const queryClient = useQueryClient();
  const close = useMutation(deactivateParkingAreaMutation(client, queryClient));
  const reopen = useMutation(activateParkingAreaMutation(client, queryClient));
  const error = close.error ?? reopen.error;
  const failure = error instanceof ApiFailure ? error : null;
  const pending = close.isPending || reopen.isPending;
  const succeeded = close.isSuccess || reopen.isSuccess;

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
    close.reset();
    reopen.reset();
    if (area.active) {
      close.mutate({ areaCode: area.code, body: {} });
    } else {
      reopen.mutate({ areaCode: area.code });
    }
  }

  function message({ kind, code, details, message: text }: ApiFailure) {
    if (kind === 'unknown-outcome') {
      return <UnknownOutcomeState />;
    }
    if (code === 'PARKING_SPOT_OCCUPIED' && details?.parkingSpotCodes) {
      const spots = details.parkingSpotCodes.split(',').join(', ');
      return (
        <Alert severity="error">
          The area cannot be closed while aircraft stand on these spots: {spots}.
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
        {area.active ? 'Close area' : 'Reopen area'}
      </Button>
    </Box>
  );
}

function Area({ client, code, canEdit }: AreaPageProps) {
  const queryClient = useQueryClient();
  const areaQuery = parkingAreaQuery(client, code);
  const { data: area, error, isFetching, isPending, refetch } = useQuery(areaQuery);
  const tree = useQuery(parkingAreaTreeQuery(client));
  const areas = tree.data ?? [];
  const parentName = (parent: string | null) =>
    parent === null ? 'No parent (top-level area)' : areaPath(areas, parent);

  const save = useCheckedSave({
    // A cached record being read again is not yet what the form should open with.
    record: isFetching ? undefined : area,
    read: async () => {
      // A read already under way could predate a change.
      await queryClient.cancelQueries({ queryKey: areaQuery.queryKey, exact: true });
      const current = await queryClient.fetchQuery({
        ...areaQuery,
        staleTime: 0,
        // A read held while offline would send the save later, on reconnect.
        networkMode: 'always',
      });
      // The parent may be an area the tree does not hold yet.
      void queryClient.invalidateQueries({ queryKey: parkingKeys.areaTree() });
      return current;
    },
    mutation: updateParkingAreaMutation(client, queryClient),
    variables: (body: Schemas['ParkingAreaUpdateRequest']) => ({ areaCode: code, body }),
    compared: [
      { field: 'parentAreaCode', label: 'Parent area', shown: parentName },
      { field: 'name', label: 'Name' },
      { field: 'notes', label: 'Notes' },
    ],
  });
  const { opened, conflict, saved, failure, readFailure } = save;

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

  if (!area) {
    if (isPending) {
      return (
        <PageLayout title="Parking area">
          <LoadingState message="Loading the parking area" />
        </PageLayout>
      );
    }
    const unavailable = error instanceof ApiFailure ? error : undefined;
    if (unavailable?.code === 'PARKING_AREA_NOT_FOUND') {
      return (
        <PageLayout title="Parking area not found">
          <EmptyState message={`There is no parking area with the code ${code}.`} />
          <Link component={RouterLink} to="/parking">
            Back to Parking
          </Link>
        </PageLayout>
      );
    }
    return (
      <PageLayout title="Parking area">
        <UnavailableState
          message="The parking area could not be loaded."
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
    const shown = conflict ? (
      <ChangedRecordState
        changes={conflict.changes}
        saving={save.saving}
        onSaveAnyway={conflict.saveAnyway}
        onTakeNew={() => {
          conflict.takeNew();
          setTaken((count) => count + 1);
        }}
      />
    ) : (
      saveOutcome(save)
    );
    return (
      <>
        {shown && (
          <Box ref={outcome} tabIndex={-1} sx={{ mb: 2 }}>
            {shown}
          </Box>
        )}
        <AreaForm
          key={opened.version}
          record={opened.record}
          areas={tree.data}
          saving={save.saving}
          failure={failure}
          onSubmit={save.submit}
          onUnsavedChange={save.setUnsaved}
        />
      </>
    );
  }

  const data = [
    ['Code', area.code],
    ['Parent area', parentName(area.parentAreaCode)],
    ['Notes', area.notes ?? 'None'],
    ['Status', statusOf(area)],
  ];

  return (
    <PageLayout title={area.name}>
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
          {canEdit && <AreaStatusChange client={client} area={area} />}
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
            target={{ kind: 'area', code: area.code }}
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

/** The page of one parking area: its data, its aircraft preferences and closing it. */
export function AreaPage(props: AreaPageProps) {
  // What was typed for one area must not carry over to another.
  return <Area key={props.code} {...props} />;
}
