import Alert from '@mui/material/Alert';
import Box from '@mui/material/Box';
import Button from '@mui/material/Button';
import Link from '@mui/material/Link';
import Typography from '@mui/material/Typography';
import { useQueryClient } from '@tanstack/react-query';
import { useEffect, useRef, useState } from 'react';
import { Link as RouterLink, useNavigate } from 'react-router';

import { type ApiClient, type ApiFailure, refusedFields, type Schemas } from '../../api';
import {
  AirportTimeField,
  type AirportTimeValue,
  ErrorSummary,
  type FormError,
  FormField,
  LeaveWarning,
  PageLayout,
  SAVEABLE,
} from '../../shared';
import { createVisitMutation } from './mutations';
import { parseTailNumber } from './tailNumber';
import { UnknownActionResult } from './UnknownActionResult';
import { useVisitAction } from './useVisitAction';
import { TAIL_NUMBER_ERROR, WRONG_ORDER } from './visitList';

type Body = Schemas['AircraftVisitCreateRequest'];
type Field = keyof Body;

const FIELD_IDS: Record<Field, string> = {
  tailNumber: 'new-visit-tail-number',
  estimatedArrivalAt: 'new-visit-arrival',
  estimatedDepartureAt: 'new-visit-departure',
  notes: 'new-visit-notes',
};
const LABELS = {
  estimatedArrivalAt: 'Estimated arrival',
  estimatedDepartureAt: 'Estimated departure',
};
const NO_TIME: AirportTimeValue = { utc: null, problem: null };

// Refusals of the aircraft, which belong to the tail number.
const AIRCRAFT_REFUSALS: Record<string, (tail: string) => string> = {
  AIRCRAFT_NOT_FOUND: (tail) => `No aircraft has the tail number ${tail}.`,
  AIRCRAFT_INACTIVE: (tail) => `Aircraft ${tail} is inactive, so it cannot have a new visit.`,
  AIRCRAFT_ALREADY_ACTIVE: (tail) => `Aircraft ${tail} already has an active visit.`,
};

const activeVisitsOf = (tail: string) => `/visits?tailNumber=${encodeURIComponent(tail)}`;

/** What the page says about a refusal of the visit for `tail`. */
function refusalErrors(failure: ApiFailure, tail: string): FormError[] {
  const { code = '' } = failure;
  const aircraft = AIRCRAFT_REFUSALS[code];
  if (aircraft) {
    return [{ fieldId: FIELD_IDS.tailNumber, message: aircraft(tail) }];
  }
  if (code === 'VISIT_TIME_ORDER_INVALID') {
    return [{ fieldId: FIELD_IDS.estimatedDepartureAt, message: WRONG_ORDER }];
  }
  return refusedFields(failure).map(({ field = '', message }) => ({
    fieldId: Object.hasOwn(FIELD_IDS, field) ? FIELD_IDS[field as Field] : undefined,
    message,
  }));
}

export interface NewVisitPageProps {
  client: ApiClient;
  /** The airport's IANA zone. */
  timeZone: string;
}

/** Creates a visit for a typed tail number and opens it once the server has confirmed it. */
export function NewVisitPage({ client, timeZone }: NewVisitPageProps) {
  const queryClient = useQueryClient();
  const navigate = useNavigate();
  const action = useVisitAction(
    createVisitMutation(client, queryClient),
    undefined,
    // There is no visit to read, so a discarded request cannot be checked.
    () => false,
  );
  const { state } = action;

  const [tailNumber, setTailNumber] = useState('');
  const [arrival, setArrival] = useState(NO_TIME);
  const [departure, setDeparture] = useState(NO_TIME);
  const [notes, setNotes] = useState('');
  // The tail number that was last sent, which the answer and a discard are about.
  const [sentTail, setSentTail] = useState('');
  const [discarded, setDiscarded] = useState(false);
  const [problems, setProblems] = useState<FormError[]>([]);
  const [failedSubmits, setFailedSubmits] = useState(0);

  // Counted while rendering, so that it changes in the same update that brings the refusal, which
  // ErrorSummary requires.
  const failure: ApiFailure | null = state.status === 'refused' ? state.failure : null;
  const [answer, setAnswer] = useState<{ failure: ApiFailure | null; count: number }>({
    failure: null,
    count: 0,
  });
  if (answer.failure !== failure) {
    setAnswer({ failure, count: answer.count + 1 });
  }

  const visitId = state.status === 'confirmed' ? state.visit.visitId : undefined;
  useEffect(() => {
    if (visitId !== undefined) {
      void navigate(`/visits/${encodeURIComponent(visitId)}`);
    }
  }, [visitId, navigate]);

  // Discard removes the button that was pressed.
  const notice = useRef<HTMLDivElement>(null);
  useEffect(() => {
    if (discarded) {
      notice.current?.focus();
    }
  }, [discarded]);

  const typed =
    tailNumber !== '' ||
    notes !== '' ||
    [arrival, departure].some(({ utc, problem }) => utc !== null || problem !== null);
  const unsent = state.status === 'unknown' || (state.status !== 'confirmed' && typed);

  const errors = problems.length ? problems : failure ? refusalErrors(failure, sentTail) : [];
  const errorAt = (field: Field) =>
    errors.find(({ fieldId }) => fieldId === FIELD_IDS[field])?.message;

  function submit() {
    const found: FormError[] = [];
    const tail = parseTailNumber(tailNumber);
    if (!tail.valid) {
      found.push({
        fieldId: FIELD_IDS.tailNumber,
        message: tail.value ? TAIL_NUMBER_ERROR : 'Enter the tail number.',
      });
    }
    const times = [
      ['estimatedArrivalAt', arrival],
      ['estimatedDepartureAt', departure],
    ] as const;
    for (const [field, { utc, problem }] of times) {
      if (problem || !utc) {
        found.push({
          fieldId: FIELD_IDS[field],
          message: `${LABELS[field]}: ${problem ?? 'Enter a date and time'}.`,
        });
      }
    }
    if (arrival.utc && departure.utc && Date.parse(arrival.utc) >= Date.parse(departure.utc)) {
      found.push({ fieldId: FIELD_IDS.estimatedDepartureAt, message: WRONG_ORDER });
    }
    const trimmedNotes = notes.trim();
    if (!SAVEABLE.test(trimmedNotes)) {
      found.push({
        fieldId: FIELD_IDS.notes,
        message: 'The notes hold a character that cannot be saved.',
      });
    }
    setProblems(found);
    if (found.length || !arrival.utc || !departure.utc) {
      setFailedSubmits(failedSubmits + 1);
      return;
    }
    setSentTail(tail.value);
    setDiscarded(false);
    action.send({
      tailNumber: tail.value,
      estimatedArrivalAt: arrival.utc,
      estimatedDepartureAt: departure.utc,
      notes: trimmedNotes || null,
    });
  }

  const timeField = (
    field: keyof typeof LABELS,
    value: AirportTimeValue,
    onChange: (value: AirportTimeValue) => void,
  ) => (
    <AirportTimeField
      id={FIELD_IDS[field]}
      label={LABELS[field]}
      timeZone={timeZone}
      value={value}
      onChange={onChange}
      // The field says itself what is wrong with a time it cannot read.
      error={value.problem ? undefined : errorAt(field)}
      required
    />
  );

  return (
    <PageLayout title="New visit">
      <Box
        component="form"
        noValidate
        onSubmit={(event) => {
          event.preventDefault();
          submit();
        }}
        sx={{ display: 'flex', flexDirection: 'column', gap: 2, maxWidth: 480 }}
      >
        {discarded && (
          <Alert ref={notice} severity="warning" tabIndex={-1}>
            The visit may have been created. Look for {sentTail} in the{' '}
            <Link component={RouterLink} to={activeVisitsOf(sentTail)} color="inherit">
              active visits
            </Link>{' '}
            before you create it again.
          </Alert>
        )}
        <ErrorSummary errors={errors} attempt={answer.count + failedSubmits} />
        <FormField
          id={FIELD_IDS.tailNumber}
          label="Tail number"
          value={tailNumber}
          onChange={(event) => setTailNumber(event.target.value)}
          error={errorAt('tailNumber')}
          required
        />
        {failure?.code === 'AIRCRAFT_ALREADY_ACTIVE' && problems.length === 0 && (
          <Typography>
            <Link component={RouterLink} to={activeVisitsOf(sentTail)}>
              Show the active visit of {sentTail}
            </Link>
          </Typography>
        )}
        {timeField('estimatedArrivalAt', arrival, setArrival)}
        {timeField('estimatedDepartureAt', departure, setDeparture)}
        <FormField
          id={FIELD_IDS.notes}
          label="Notes"
          value={notes}
          onChange={(event) => setNotes(event.target.value)}
          error={errorAt('notes')}
          helperText="Optional."
          multiline
          minRows={2}
        />
        <UnknownActionResult
          action={{
            state,
            retry: action.retry,
            discard: () => {
              action.discard();
              setDiscarded(true);
            },
          }}
        />
        <Box>
          <Button
            type="submit"
            variant="contained"
            loading={state.status === 'sending'}
            disabled={state.status === 'unknown' || state.status === 'confirmed'}
          >
            Create visit
          </Button>
        </Box>
      </Box>
      <LeaveWarning
        when={unsent}
        message={
          state.status === 'unknown'
            ? 'The visit may or may not have been created. If you leave, what you typed is lost.'
            : 'What you typed is not saved. If you leave, it is lost.'
        }
      />
    </PageLayout>
  );
}
