import Alert from '@mui/material/Alert';
import Box from '@mui/material/Box';
import Button from '@mui/material/Button';
import Link from '@mui/material/Link';
import {
  type QueryKey,
  useIsMutating,
  useQuery,
  useQueryClient,
  type UseMutationOptions,
} from '@tanstack/react-query';
import { type ReactNode, useCallback, useEffect, useRef, useState } from 'react';
import { Link as RouterLink } from 'react-router';

import { type ApiClient, ApiFailure, type IdempotentAction, type Schemas } from '../../api';
import {
  AppDialog,
  EmptyState,
  formatInstant,
  LeaveWarning,
  LoadingState,
  PageLayout,
  StaleDataState,
  UnavailableState,
} from '../../shared';
import { CancelVisitForm, DepartureForm } from './EndVisitForms';
import { EstimatesForm, type EstimatesOutcome } from './EstimatesForm';
import {
  cancelVisitMutation,
  changeVisitSpotMutation,
  markVisitInboundMutation,
  recordVisitArrivalMutation,
  recordVisitDepartureMutation,
} from './mutations';
import { PlacementForm, type PlacementFormProps } from './PlacementForm';
import { visitQuery } from './queries';
import { UnknownActionResult } from './UnknownActionResult';
import { useVisitAction, type VisitActionState } from './useVisitAction';
import { VisitDetails } from './VisitDetails';
import { STATUSES } from './visitList';

type Visit = Schemas['AircraftVisit'];
type Detail = Schemas['AircraftVisitDetail'];
type StepName = 'inbound' | 'arrival' | 'move' | 'departure' | 'cancel';
type FormName = Exclude<StepName, 'inbound'> | 'estimates';
type Status = VisitActionState['status'];
/** Why a form closed without the person closing it. */
type Notice = 'moved' | 'ended' | 'estimatesClosed';

const OFFERED: Record<Visit['status'], readonly (StepName | 'estimates')[]> = {
  EXPECTED: ['inbound', 'cancel', 'estimates'],
  INBOUND: ['arrival', 'cancel', 'estimates'],
  ON_RAMP: ['move', 'departure', 'estimates'],
  DEPARTED: [],
  CANCELLED: [],
};

const FORM_BUTTONS: [FormName, string][] = [
  ['arrival', 'Record arrival'],
  ['move', 'Change spot'],
  ['departure', 'Record departure'],
  ['cancel', 'Cancel visit'],
  ['estimates', 'Edit estimates'],
];

const IDLE: Record<StepName, Status> = {
  inbound: 'idle',
  arrival: 'idle',
  move: 'idle',
  departure: 'idle',
  cancel: 'idle',
};

export type VisitPageProps = {
  client: ApiClient;
  /** The visit's ID, from the address. */
  visitId: string;
  /** The airport's IANA zone. */
  timeZone: string;
  canEdit: boolean;
  renderSpotPicker: PlacementFormProps['renderSpotPicker'];
  /** Reads of other sections to repeat after a change. */
  alsoRefetch?: readonly QueryKey[];
};

/**
 * One kind of change to the visit, with what the page says about it while its form is closed. It
 * stays mounted whatever the visit's status, so that an unknown result is not lost.
 */
function Step<Variables>({
  name,
  options,
  visit,
  tookEffect,
  refusedAs,
  offered,
  formOpen,
  onStatus,
  onConfirmed,
  onSettled,
  children,
}: {
  name: StepName;
  options: UseMutationOptions<Visit, Error, IdempotentAction<Variables>>;
  visit: Visit;
  tookEffect: (visit: Visit, variables: Variables) => boolean;
  /** What did not happen, for a refusal that the visit's new status explains. */
  refusedAs: string;
  offered: boolean;
  formOpen: boolean;
  onStatus: (name: StepName, status: Status) => void;
  /** The open form's request was confirmed. */
  onConfirmed: () => void;
  /** A result came in that can have removed the focused button. */
  onSettled: () => void;
  children: (action: ReturnType<typeof useVisitAction<Variables>>) => ReactNode;
}) {
  const action = useVisitAction(options, visit, tookEffect);
  const { state, tookEffectLate } = action;
  const { status } = state;

  const last = useRef<Status>('idle');
  useEffect(() => {
    const previous = last.current;
    if (previous === status) return;
    last.current = status;
    onStatus(name, status);
    if (formOpen) {
      if (status === 'confirmed') {
        onConfirmed();
        // Otherwise the dialog gives the focus back to its button.
        if (!offered) onSettled();
      }
    } else if (status !== 'sending' && (status !== 'idle' || previous === 'unknown')) {
      onSettled();
    }
  }, [name, status, formOpen, offered, onStatus, onConfirmed, onSettled]);

  return (
    <>
      {!formOpen && state.status === 'refused' && (
        <Alert severity="error" sx={{ flexBasis: '100%', order: -1 }}>
          {offered
            ? state.failure.message
            : `The visit has moved on. Its status is now ${STATUSES[visit.status].label}, so ${refusedAs}.`}
        </Alert>
      )}
      {!formOpen && state.status === 'unknown' && (
        <Box sx={{ flexBasis: '100%', order: -1 }}>
          <UnknownActionResult action={action} />
        </Box>
      )}
      {tookEffectLate && (
        <Alert
          severity="info"
          onClose={action.dismissTookEffectLate}
          sx={{ flexBasis: '100%', order: -1 }}
        >
          The visit now shows what the discarded request asked for.
        </Alert>
      )}
      {children(action)}
    </>
  );
}

/** Everything that changes the visit. */
function VisitActions({
  client,
  detail,
  timeZone,
  renderSpotPicker,
  alsoRefetch,
}: Omit<VisitPageProps, 'visitId' | 'canEdit'> & { detail: Detail }) {
  const queryClient = useQueryClient();
  const { visit } = detail;
  const { visitId } = visit;
  const mutating = useIsMutating();
  const [statuses, setStatuses] = useState(IDLE);
  // A new number mounts that step's action again, which drops its last result.
  const [generations, setGenerations] = useState<Partial<Record<StepName, number>>>({});
  const [form, setForm] = useState<FormName | null>(null);
  const [notice, setNotice] = useState<Notice>();
  const [settled, setSettled] = useState(0);
  // Typed estimates that are not saved. The form clears this only when it closes itself.
  const [unsaved, setUnsaved] = useState(false);

  const offers = (name: StepName | 'estimates') => OFFERED[visit.status].includes(name);
  const unknown = Object.values(statuses).includes('unknown');
  const busy = unknown || Object.values(statuses).includes('sending');

  const onStatus = useCallback(
    (name: StepName, status: Status) => setStatuses((now) => ({ ...now, [name]: status })),
    [],
  );
  const onSettled = useCallback(() => setSettled((count) => count + 1), []);

  /** Drops a refused or confirmed result, so that the next form does not open with it. */
  function restart(name: StepName) {
    if (statuses[name] === 'refused' || statuses[name] === 'confirmed') {
      setGenerations((now) => ({ ...now, [name]: (now[name] ?? 0) + 1 }));
      setStatuses((now) => ({ ...now, [name]: 'idle' }));
    }
  }

  function open(name: FormName) {
    if (name !== 'estimates') restart(name);
    setNotice(undefined);
    setForm(name);
  }

  function close(name: FormName) {
    setForm(null);
    if (name !== 'estimates') restart(name);
  }

  // A form whose step the visit no longer allows is closed, unless its own request is still open.
  if (form === 'estimates') {
    if (!offers(form) && !mutating) {
      setForm(null);
      setUnsaved(false);
      setNotice('estimatesClosed');
    }
  } else if (form && !offers(form) && (statuses[form] === 'idle' || statuses[form] === 'refused')) {
    close(form);
    setNotice('moved');
  }

  // The button that had the focus can be gone by now.
  const actions = useRef<HTMLDivElement>(null);
  useEffect(() => {
    if (settled || notice) {
      actions.current?.focus();
    }
  }, [settled, notice]);

  function closeEstimates(outcome: EstimatesOutcome) {
    setForm(null);
    if (outcome === 'ended') setNotice('ended');
  }

  function noticeText(why: Notice) {
    const ended = visit.status === 'DEPARTED' || visit.status === 'CANCELLED';
    const now = `Its status is now ${STATUSES[visit.status].label}.`;
    if (why === 'moved') {
      return `The visit has moved on, so the form was closed. ${now}`;
    }
    const what =
      why === 'ended'
        ? 'The visit ended meanwhile and nothing was saved.'
        : 'The visit ended meanwhile, so the form was closed without saving.';
    return ended ? `${what} ${now}` : what;
  }

  const step = <Variables,>(
    name: StepName,
    options: UseMutationOptions<Visit, Error, IdempotentAction<Variables>>,
    tookEffect: (visit: Visit, variables: Variables) => boolean,
    refusedAs: string,
    children: (action: ReturnType<typeof useVisitAction<Variables>>) => ReactNode,
  ) => (
    <Step
      key={`${name}-${generations[name] ?? 0}`}
      name={name}
      options={options}
      visit={visit}
      tookEffect={tookEffect}
      refusedAs={refusedAs}
      offered={offers(name)}
      formOpen={form === name}
      onStatus={onStatus}
      onConfirmed={() => setForm(null)}
      onSettled={onSettled}
    >
      {children}
    </Step>
  );
  const change = { alsoRefetch };

  return (
    <Box
      ref={actions}
      tabIndex={-1}
      sx={{ display: 'flex', flexWrap: 'wrap', alignItems: 'center', gap: 2 }}
    >
      {notice && (
        <Alert severity="warning" sx={{ flexBasis: '100%', order: -1 }}>
          {noticeText(notice)}
        </Alert>
      )}
      {step(
        'inbound',
        markVisitInboundMutation(client, queryClient, change),
        ({ status }) => status === 'INBOUND',
        'it was not marked inbound',
        (action) =>
          offers('inbound') &&
          !unknown && (
            <Button
              variant="contained"
              loading={action.state.status === 'sending'}
              disabled={busy && action.state.status !== 'sending'}
              onClick={() => {
                setNotice(undefined);
                action.send({ visitId });
              }}
            >
              Mark inbound
            </Button>
          ),
      )}
      {!unknown &&
        FORM_BUTTONS.filter(([name]) => offers(name)).map(([name, label]) => (
          <Button key={name} variant="outlined" disabled={busy} onClick={() => open(name)}>
            {label}
          </Button>
        ))}
      {step(
        'arrival',
        recordVisitArrivalMutation(client, queryClient, change),
        ({ status, parkingSpotCode }, { body }) =>
          status === 'ON_RAMP' && parkingSpotCode === body.parkingSpotCode,
        'the arrival was not recorded',
        (action) =>
          form === 'arrival' && (
            <PlacementForm
              kind="arrival"
              action={action}
              detail={detail}
              timeZone={timeZone}
              renderSpotPicker={renderSpotPicker}
              onClose={() => close('arrival')}
            />
          ),
      )}
      {step(
        'move',
        changeVisitSpotMutation(client, queryClient, change),
        ({ parkingSpotCode }, { body }) => parkingSpotCode === body.parkingSpotCode,
        'the aircraft was not moved',
        (action) =>
          form === 'move' && (
            <PlacementForm
              kind="move"
              action={action}
              detail={detail}
              timeZone={timeZone}
              renderSpotPicker={renderSpotPicker}
              onClose={() => close('move')}
            />
          ),
      )}
      {step(
        'departure',
        recordVisitDepartureMutation(client, queryClient, change),
        ({ status }) => status === 'DEPARTED',
        'the departure was not recorded',
        (action) =>
          form === 'departure' && (
            <DepartureForm
              visit={visit}
              timeZone={timeZone}
              action={action}
              onClose={() => close('departure')}
            />
          ),
      )}
      {step(
        'cancel',
        cancelVisitMutation(client, queryClient, change),
        ({ status }) => status === 'CANCELLED',
        'it was not cancelled',
        (action) =>
          form === 'cancel' && (
            <CancelVisitForm visit={visit} action={action} onClose={() => close('cancel')} />
          ),
      )}
      {form === 'estimates' && (
        <AppDialog
          open
          title={`Edit estimates and notes of ${visit.tailNumber}`}
          // A save that was sent can no longer be called off.
          onClose={() => {
            if (mutating) return;
            setForm(null);
            setUnsaved(false);
          }}
        >
          <Box sx={{ pt: 1 }}>
            <EstimatesForm
              client={client}
              visit={visit}
              timeZone={timeZone}
              alsoRefetch={alsoRefetch}
              onClose={closeEstimates}
              onUnsavedChange={setUnsaved}
            />
          </Box>
        </AppDialog>
      )}
      <LeaveWarning
        when={unknown || unsaved}
        message={
          unknown
            ? 'The result of your last change is not known. If you leave, you cannot send it again from here.'
            : 'What you typed is not saved. If you leave, it is lost.'
        }
      />
    </Box>
  );
}

const backToVisits = (
  <Link component={RouterLink} to="/visits">
    Back to active visits
  </Link>
);

function VisitView({ client, visitId, canEdit, ...rest }: VisitPageProps) {
  const { timeZone } = rest;
  const { data, dataUpdatedAt, error, isPending, refetch } = useQuery(visitQuery(client, visitId));
  const failure = error instanceof ApiFailure ? error : undefined;

  if (!data) {
    if (isPending) {
      return (
        <PageLayout title="Visit">
          <LoadingState message="Loading the visit" />
        </PageLayout>
      );
    }
    if (failure?.kind === 'not-found') {
      return (
        <PageLayout title="Visit not found">
          <EmptyState message="This visit does not exist." />
          {backToVisits}
        </PageLayout>
      );
    }
    return (
      <PageLayout title="Visit">
        <UnavailableState
          message="The visit could not be loaded."
          requestId={failure?.requestId}
          onRetry={() => void refetch()}
        />
      </PageLayout>
    );
  }

  return (
    <PageLayout title={`Visit of ${data.visit.tailNumber}`} actions={backToVisits}>
      <Box sx={{ display: 'flex', flexDirection: 'column', gap: 3 }}>
        {error && (
          <StaleDataState
            lastUpdated={formatInstant(new Date(dataUpdatedAt).toISOString(), timeZone)}
            onRefresh={() => void refetch()}
          />
        )}
        {canEdit && <VisitActions client={client} detail={data} {...rest} />}
        <VisitDetails detail={data} timeZone={timeZone} />
      </Box>
    </PageLayout>
  );
}

/** The page of one visit: its data and the changes its status allows. */
export function VisitPage(props: VisitPageProps) {
  // The actions and the forms of one visit must not carry over to another.
  return <VisitView key={props.visitId} {...props} />;
}
