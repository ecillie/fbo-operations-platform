import Box from '@mui/material/Box';
import Button from '@mui/material/Button';
import Typography from '@mui/material/Typography';
import { type ReactNode, useState } from 'react';

import type { ApiFailure, Schemas } from '../../api';
import {
  AirportTimeField,
  type AirportTimeValue,
  AppDialog,
  ErrorSummary,
  type FormError,
  formatDatedInstant,
  FormField,
  UnknownOutcomeState,
} from '../../shared';
import type { useVisitAction } from './useVisitAction';

type Visit = Schemas['AircraftVisit'];
type Departure = { visitId: string; body: Schemas['AircraftVisitDepartureRequest'] };
type Cancellation = { visitId: string; body: Schemas['AircraftVisitCancellationRequest'] };
type Action<Variables> = ReturnType<typeof useVisitAction<Variables>>;

// Refusals of the departure time that name no field.
const TIME_CODES = new Set(['VISIT_TIME_ORDER_INVALID', 'ACTUAL_TIME_IN_FUTURE']);
// The server counts characters as code points, hence the u flag.
const REASON_FITS = /^[\s\S]{0,500}$/u;

/** What the two forms share. Each has one field, and a step that cannot be undone. */
function EndVisitDialog<Variables>({
  title,
  warning,
  submitLabel,
  action,
  onClose,
  fieldId,
  serverField,
  check,
  children,
}: {
  title: string;
  warning: string;
  submitLabel: string;
  action: Action<Variables>;
  onClose: () => void;
  fieldId: string;
  /** The name the server gives the field. */
  serverField: string;
  check: () => { problem: string } | { variables: Variables };
  children: (error: string | undefined) => ReactNode;
}) {
  const { state } = action;
  const [problem, setProblem] = useState<string>();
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

  let errors: FormError[] = [];
  if (problem) {
    errors = [{ fieldId, message: problem }];
  } else if (failure?.fieldErrors.length) {
    errors = failure.fieldErrors.map(({ field, message }) => ({
      fieldId: field === serverField ? fieldId : undefined,
      message,
    }));
  } else if (failure) {
    const atField = TIME_CODES.has(failure.code ?? '');
    errors = [{ fieldId: atField ? fieldId : undefined, message: failure.message }];
  }

  function submit() {
    const checked = check();
    if ('problem' in checked) {
      setProblem(checked.problem);
      setFailedSubmits(failedSubmits + 1);
    } else {
      setProblem(undefined);
      action.send(checked.variables);
    }
  }

  return (
    <AppDialog open title={title} onClose={onClose}>
      <Box
        component="form"
        noValidate
        onSubmit={(event) => {
          event.preventDefault();
          submit();
        }}
        sx={{ display: 'flex', flexDirection: 'column', gap: 2, pt: 1 }}
      >
        <ErrorSummary errors={errors} attempt={answer.count + failedSubmits} />
        <Typography>{warning}</Typography>
        {children(errors.find((error) => error.fieldId === fieldId)?.message)}
        {state.status === 'unknown' && (
          <>
            <UnknownOutcomeState
              // Left out until the time the server asked to wait for has passed.
              onRetry={state.retryAt === undefined ? action.retry : undefined}
              onDiscard={action.discard}
              retrying={state.retrying}
            />
            {state.failure && (
              <Typography>The last retry did not get through: {state.failure.message}</Typography>
            )}
            {state.retryAt !== undefined && (
              <Typography>Retry will be offered after a short wait.</Typography>
            )}
          </>
        )}
        <Box>
          <Button
            type="submit"
            variant="contained"
            loading={state.status === 'sending'}
            disabled={state.status === 'unknown' || state.status === 'confirmed'}
          >
            {submitLabel}
          </Button>
        </Box>
      </Box>
    </AppDialog>
  );
}

export function DepartureForm({
  visit,
  timeZone,
  action,
  onClose,
}: {
  visit: Visit;
  // The airport's IANA zone.
  timeZone: string;
  action: Action<Departure>;
  onClose: () => void;
}) {
  const [time, setTime] = useState<AirportTimeValue>(() => ({
    utc: new Date().toISOString(),
    problem: null,
  }));

  return (
    <EndVisitDialog
      title={`Record departure of ${visit.tailNumber}`}
      warning="Recording the departure ends the visit. This cannot be undone."
      submitLabel="Record departure"
      action={action}
      onClose={onClose}
      fieldId="departure-time"
      serverField="actualDepartureAt"
      check={() => {
        const { utc, problem } = time;
        if (!utc) {
          return { problem: problem ?? 'Enter the departure time.' };
        }
        const arrival = visit.actualArrivalAt;
        if (arrival && Date.parse(utc) < Date.parse(arrival)) {
          const arrived = formatDatedInstant(arrival, timeZone);
          return { problem: `The departure time cannot be before the arrival, ${arrived}.` };
        }
        return { variables: { visitId: visit.visitId, body: { actualDepartureAt: utc } } };
      }}
    >
      {(error) => (
        <AirportTimeField
          id="departure-time"
          label="Departure time"
          timeZone={timeZone}
          value={time}
          onChange={setTime}
          error={error}
          required
        />
      )}
    </EndVisitDialog>
  );
}

export function CancelVisitForm({
  visit,
  action,
  onClose,
}: {
  visit: Visit;
  action: Action<Cancellation>;
  onClose: () => void;
}) {
  const [typed, setTyped] = useState('');

  return (
    <EndVisitDialog
      title={`Cancel the visit of ${visit.tailNumber}`}
      warning="Cancelling ends the visit. This cannot be undone."
      submitLabel="Cancel visit"
      action={action}
      onClose={onClose}
      fieldId="cancellation-reason"
      serverField="reason"
      check={() => {
        const reason = typed.trim();
        if (!REASON_FITS.test(reason)) {
          return { problem: 'The reason must be 500 characters or fewer.' };
        }
        return { variables: { visitId: visit.visitId, body: reason ? { reason } : {} } };
      }}
    >
      {(error) => (
        <FormField
          id="cancellation-reason"
          label="Reason"
          helperText="Optional."
          error={error}
          value={typed}
          onChange={(event) => setTyped(event.target.value)}
          multiline
          minRows={2}
        />
      )}
    </EndVisitDialog>
  );
}
