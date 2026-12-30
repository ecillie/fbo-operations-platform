import Alert from '@mui/material/Alert';
import Box from '@mui/material/Box';
import Button from '@mui/material/Button';
import { type QueryKey, useMutation, useQueryClient } from '@tanstack/react-query';
import { type SubmitEvent, useEffect, useRef, useState } from 'react';

import { type ApiClient, ApiFailure, type Schemas } from '../../api';
import {
  AirportTimeField,
  type AirportTimeValue,
  type ChangedField,
  ChangedRecordState,
  ErrorSummary,
  formatDatedInstant,
  FormField,
  UnavailableState,
  UnknownOutcomeState,
} from '../../shared';
import { updateVisitEstimatesMutation } from './mutations';
import { visitQuery } from './queries';

type Visit = Schemas['AircraftVisit'];
type Body = Schemas['AircraftVisitUpdateRequest'];
type Field = keyof Body;

/** How the form closed. 'ended' means that the visit ended first and nothing was saved. */
export type EstimatesOutcome = 'saved' | 'cancelled' | 'ended';

const FIELD_IDS: Record<Field, string> = {
  estimatedArrivalAt: 'estimates-arrival',
  estimatedDepartureAt: 'estimates-departure',
  notes: 'estimates-notes',
};
const LABELS: Record<Field, string> = {
  estimatedArrivalAt: 'Estimated arrival',
  estimatedDepartureAt: 'Estimated departure',
  notes: 'Notes',
};
const FIELDS = Object.keys(FIELD_IDS) as Field[];
const WRONG_ORDER = 'The estimated departure must be after the estimated arrival.';

const isField = (field: string | undefined): field is Field =>
  field !== undefined && Object.hasOwn(FIELD_IDS, field);

type Values = { arrival: AirportTimeValue; departure: AirportTimeValue; notes: string };
type Entry = { field?: string; message: string };

function valuesOf({ estimatedArrivalAt, estimatedDepartureAt, notes }: Visit): Values {
  return {
    arrival: { utc: estimatedArrivalAt, problem: null },
    departure: { utc: estimatedDepartureAt, problem: null },
    notes: notes ?? '',
  };
}

/** The request for what was typed, or what stops it from being sent. */
function readValues({ arrival, departure, notes }: Values): { body: Body } | { errors: Entry[] } {
  const errors: Entry[] = [];
  const times = [
    ['estimatedArrivalAt', arrival],
    ['estimatedDepartureAt', departure],
  ] as const;
  for (const [field, { utc, problem }] of times) {
    if (problem || !utc) {
      errors.push({
        field,
        message: `${LABELS[field]}: ${problem ?? 'Enter a date and time'}.`,
      });
    }
  }
  if (arrival.utc && departure.utc && Date.parse(arrival.utc) >= Date.parse(departure.utc)) {
    errors.push({ field: 'estimatedDepartureAt', message: WRONG_ORDER });
  }
  if (errors.length) {
    return { errors };
  }
  return {
    body: {
      estimatedArrivalAt: arrival.utc!,
      estimatedDepartureAt: departure.utc!,
      notes: notes.trim() || null,
    },
  };
}

/** What the form says about a refusal at its fields. */
function refusalErrors({ code, fieldErrors, details, message }: ApiFailure): Entry[] {
  if (code === 'VISIT_TIME_ORDER_INVALID') {
    return [{ field: 'estimatedDepartureAt', message: WRONG_ORDER }];
  }
  return fieldErrors.length ? [...fieldErrors] : [{ field: details?.field, message }];
}

const hasEnded = ({ status }: Visit) => status === 'DEPARTED' || status === 'CANCELLED';

export type EstimatesFormProps = {
  client: ApiClient;
  // The visit to open the form with. It is read once: mount the form again for another visit.
  visit: Visit;
  // The airport's IANA zone.
  timeZone: string;
  // Reads of other sections to repeat after a save.
  alsoRefetch?: readonly QueryKey[];
  onClose: (outcome: EstimatesOutcome) => void;
  onUnsavedChange?: (unsaved: boolean) => void;
};

/**
 * Changes the estimated times and the notes of a visit. Save reads the visit again first, and when
 * a field of the form changed since the form opened, nothing is sent until the person has chosen. A
 * change that the person's own save made, although its answer was lost, is not asked about.
 */
export function EstimatesForm({
  client,
  visit,
  timeZone,
  alsoRefetch,
  onClose,
  onUnsavedChange,
}: EstimatesFormProps) {
  const queryClient = useQueryClient();
  const save = useMutation(updateVisitEstimatesMutation(client, queryClient, { alsoRefetch }));
  // The visit the form compares with. A new version mounts the fields again.
  const [opened, setOpened] = useState({ visit, version: 0 });
  const [values, setValues] = useState(() => valuesOf(visit));
  const [checking, setChecking] = useState(false);
  const [readFailure, setReadFailure] = useState<ApiFailure>();
  const [current, setCurrent] = useState<Visit>();
  // What the last save sent, when its answer was lost and it may have taken effect.
  const [unanswered, setUnanswered] = useState<Body>();
  // The errors and the attempt change together, which ErrorSummary requires.
  const [summary, setSummary] = useState<{ errors: Entry[]; attempt: number }>({
    errors: [],
    attempt: 0,
  });
  const saving = checking || save.isPending;

  const initial = valuesOf(opened.visit);
  const unsaved =
    values.notes !== initial.notes ||
    (['arrival', 'departure'] as const).some(
      (time) => values[time].utc !== initial[time].utc || values[time].problem !== null,
    );
  const reported = useRef(false);
  useEffect(() => {
    if (reported.current !== unsaved) {
      reported.current = unsaved;
      onUnsavedChange?.(unsaved);
    }
  }, [unsaved, onUnsavedChange]);

  // A read still under way when the form closes must not be followed by a save.
  const mounted = useRef(true);
  useEffect(() => {
    mounted.current = true;
    return () => {
      mounted.current = false;
    };
  }, []);

  // Save is disabled while pending, which drops focus. The error summary takes it for the refusals
  // it shows; the message here takes it for the others.
  const outcome = useRef<HTMLDivElement>(null);
  const failure = save.error instanceof ApiFailure ? save.error : null;
  useEffect(() => {
    outcome.current?.focus();
  }, [current, failure, readFailure]);

  // Taking the new version removes the button that was pressed.
  useEffect(() => {
    if (opened.version) {
      document.getElementById(FIELD_IDS.estimatedArrivalAt)?.focus();
    }
  }, [opened.version]);

  function close(how: EstimatesOutcome) {
    onUnsavedChange?.(false);
    onClose(how);
  }

  function showErrors(errors: Entry[]) {
    setSummary(({ attempt }) => ({ errors, attempt: attempt + 1 }));
  }

  /** The request for what is typed now. Shows what is wrong with it instead, if anything is. */
  function check() {
    const result = readValues(values);
    if ('errors' in result) {
      showErrors(result.errors);
      return undefined;
    }
    setSummary(({ attempt }) => ({ errors: [], attempt }));
    return result.body;
  }

  const detail = visitQuery(client, visit.visitId);

  function send(body: Body) {
    setCurrent(undefined);
    setUnanswered(undefined);
    save.mutate(
      { visitId: visit.visitId, body },
      {
        onSuccess: () => close('saved'),
        onError: (error) => {
          const refused = error as ApiFailure;
          if (refused.code === 'VISIT_STATE_CONFLICT') {
            close('ended');
          } else if (refused.kind === 'unknown-outcome') {
            setUnanswered(body);
            // Read here too, for when nothing else on the page is reading the visit.
            void queryClient.prefetchQuery({ ...detail, staleTime: 0 });
          } else if (refused.code !== 'CONCURRENT_MODIFICATION') {
            showErrors(refusalErrors(refused));
          }
        },
      },
    );
  }

  async function submit(event: SubmitEvent) {
    event.preventDefault();
    save.reset();
    setCurrent(undefined);
    setReadFailure(undefined);
    const body = check();
    if (!body) {
      return;
    }
    setChecking(true);
    let now: Visit;
    try {
      // A read already under way could predate a change.
      await queryClient.cancelQueries({ queryKey: detail.queryKey, exact: true });
      const read = await queryClient.fetchQuery({
        ...detail,
        staleTime: 0,
        // A read held while offline would send the save later, on reconnect.
        networkMode: 'always',
      });
      now = read.visit;
    } catch (error) {
      setReadFailure(error as ApiFailure);
      return;
    } finally {
      setChecking(false);
    }
    if (!mounted.current) {
      return;
    }
    const holds = (known: Pick<Visit, Field>) =>
      FIELDS.every((field) => known[field] === now[field]);
    if (hasEnded(now)) {
      close('ended');
    } else if (holds(opened.visit)) {
      send(body);
    } else if (unanswered && holds(unanswered)) {
      // The save whose answer was lost took effect, so this change is the person's own.
      setOpened(({ version }) => ({ visit: now, version }));
      send(body);
    } else {
      setCurrent(now);
    }
  }

  function saveAnyway(seen: Visit) {
    const body = check();
    if (body) {
      // The person has seen this version, so only a further change is asked about.
      setOpened(({ version }) => ({ visit: seen, version }));
      send(body);
    }
  }

  function takeNew(seen: Visit) {
    setOpened(({ version }) => ({ visit: seen, version: version + 1 }));
    setValues(valuesOf(seen));
    setCurrent(undefined);
    // From here on, a change back to what the lost save sent is someone else's.
    setUnanswered(undefined);
    setSummary(({ attempt }) => ({ errors: [], attempt }));
  }

  function changes(seen: Visit): ChangedField[] {
    const shown = (field: Field, value: string | null) => {
      if (!value) return '';
      return field === 'notes' ? value : formatDatedInstant(value, timeZone);
    };
    const typed: Record<Field, string | null> = {
      estimatedArrivalAt: values.arrival.utc,
      estimatedDepartureAt: values.departure.utc,
      notes: values.notes,
    };
    return FIELDS.filter((field) => opened.visit[field] !== seen[field]).map((field) => ({
      label: LABELS[field],
      opened: shown(field, opened.visit[field]),
      current: shown(field, seen[field]),
      typed: shown(field, typed[field]),
    }));
  }

  function message() {
    if (current) {
      return (
        <ChangedRecordState
          changes={changes(current)}
          saving={saving}
          onSaveAnyway={() => saveAnyway(current)}
          onTakeNew={() => takeNew(current)}
        />
      );
    }
    if (readFailure) {
      return (
        <UnavailableState
          message="Nothing was saved, because the visit could not be read. You can send the form again."
          requestId={readFailure.requestId}
        />
      );
    }
    if (failure?.kind === 'unknown-outcome') {
      return <UnknownOutcomeState />;
    }
    if (failure?.code === 'CONCURRENT_MODIFICATION') {
      return <Alert severity="warning">Nothing was saved. You can send the form again.</Alert>;
    }
    return null;
  }

  const errors = summary.errors.map(({ field, message }) => ({
    fieldId: isField(field) ? FIELD_IDS[field] : undefined,
    message,
  }));
  const errorAt = (field: Field) =>
    errors.find(({ fieldId }) => fieldId === FIELD_IDS[field])?.message;
  const shownMessage = message();

  const timeField = (field: Exclude<Field, 'notes'>, time: 'arrival' | 'departure') => (
    <AirportTimeField
      key={`${field}-${opened.version}`}
      id={FIELD_IDS[field]}
      label={LABELS[field]}
      timeZone={timeZone}
      value={values[time]}
      onChange={(value) => setValues((typed) => ({ ...typed, [time]: value }))}
      // The field says itself what is wrong with a time it cannot read.
      error={values[time].problem ? undefined : errorAt(field)}
      required
    />
  );

  return (
    <Box
      component="form"
      noValidate
      onSubmit={(event: SubmitEvent) => void submit(event)}
      sx={{ display: 'flex', flexDirection: 'column', gap: 2, maxWidth: 480 }}
    >
      {shownMessage && (
        <Box ref={outcome} tabIndex={-1}>
          {shownMessage}
        </Box>
      )}
      <ErrorSummary errors={errors} attempt={summary.attempt} />
      {timeField('estimatedArrivalAt', 'arrival')}
      {timeField('estimatedDepartureAt', 'departure')}
      <FormField
        id={FIELD_IDS.notes}
        label={LABELS.notes}
        value={values.notes}
        onChange={(event) => {
          const notes = event.target.value;
          setValues((typed) => ({ ...typed, notes }));
        }}
        error={errorAt('notes')}
        helperText="Optional."
        multiline
        minRows={2}
      />
      <Box sx={{ display: 'flex', gap: 2 }}>
        <Button type="submit" variant="contained" loading={saving}>
          Save
        </Button>
        {/* A save that was sent can no longer be called off. */}
        <Button variant="outlined" disabled={save.isPending} onClick={() => close('cancelled')}>
          Cancel
        </Button>
      </Box>
    </Box>
  );
}
