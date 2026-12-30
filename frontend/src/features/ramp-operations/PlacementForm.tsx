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
  FormField,
} from '../../shared';
import { UnknownActionResult } from './UnknownActionResult';
import type { useVisitAction } from './useVisitAction';

type Arrival = { visitId: string; body: Schemas['AircraftVisitArrivalRequest'] };
type Move = { visitId: string; body: Schemas['AircraftVisitParkingRequest'] };
type Action<Variables> = ReturnType<typeof useVisitAction<Variables>>;

/** What a spot picker tells the form. `passesOver` names the preferred spot the choice skips. */
export type PlacementChoice = { spotCode: string | null; passesOver: string | null };

export type PlacementPickerProps = {
  id: string;
  categoryCode: string;
  // The spot the aircraft stands on.
  currentSpotCode: string | null;
  value: string | null;
  onChange: (choice: PlacementChoice) => void;
  error?: string;
  disabled?: boolean;
};

export type PlacementFormProps = {
  detail: Schemas['AircraftVisitDetail'];
  // The airport's IANA zone.
  timeZone: string;
  renderSpotPicker: (props: PlacementPickerProps) => ReactNode;
  onClose: () => void;
} & ({ kind: 'arrival'; action: Action<Arrival> } | { kind: 'move'; action: Action<Move> });

const TIME_ID = 'placement-time';
const SPOT_ID = 'placement-spot';
const REASON_ID = 'placement-reason';
// The server counts characters as code points, hence the u flag.
const REASON_FITS = /^[\s\S]{0,500}$/u;

// Refusals that mean the chosen spot cannot be had.
const SPOT_REFUSALS: Record<string, (spot: string) => string> = {
  PARKING_SPOT_OCCUPIED: (spot) => `Spot ${spot} was just taken`,
  PARKING_SPOT_OUT_OF_SERVICE: (spot) => `Spot ${spot} is out of service`,
  PARKING_AREA_CLOSED: (spot) => `The area of spot ${spot} is closed`,
  PARKING_SPOT_NOT_FOUND: (spot) => `Spot ${spot} is no longer listed`,
};

// `cleared` tells a choice that was lost from one that was never made.
type HeldChoice = PlacementChoice & { cleared: boolean };

// passesOver outlives a cleared spot, so that the reason field stays with what was typed.
const clearSpot = (held: HeldChoice): HeldChoice => ({ ...held, spotCode: null, cleared: true });

/** Parks an arriving aircraft, or moves a parked one. */
export function PlacementForm(props: PlacementFormProps) {
  const { detail, kind, action, timeZone, renderSpotPicker, onClose } = props;
  const { visit, aircraft } = detail;
  const { state } = action;
  const arriving = kind === 'arrival';

  const [time, setTime] = useState<AirportTimeValue>(() => ({
    utc: new Date().toISOString(),
    problem: null,
  }));
  const [choice, setChoice] = useState<HeldChoice>({
    spotCode: null,
    passesOver: null,
    cleared: false,
  });
  // The spot for which the server asked for a reason.
  const [demandedFor, setDemandedFor] = useState<string | null>(null);
  const [reason, setReason] = useState('');
  // What was last sent, which the refusal of it is about.
  const [sent, setSent] = useState<PlacementChoice>();
  const [problems, setProblems] = useState<FormError[]>([]);
  const [failedSubmits, setFailedSubmits] = useState(0);

  // Handled while rendering, so that the count changes in the same update that brings the refusal,
  // which ErrorSummary requires.
  const failure: ApiFailure | null = state.status === 'refused' ? state.failure : null;
  const [answer, setAnswer] = useState<{ failure: ApiFailure | null; count: number }>({
    failure: null,
    count: 0,
  });
  if (answer.failure !== failure) {
    setAnswer({ failure, count: answer.count + 1 });
    const code = failure?.code ?? '';
    if (code in SPOT_REFUSALS) {
      setChoice(clearSpot);
    } else if (code === 'PARKING_OVERRIDE_REASON_REQUIRED') {
      setDemandedFor(choice.spotCode);
    }
  }

  const asksReason =
    choice.passesOver !== null ||
    (demandedFor !== null && (choice.spotCode ?? demandedFor) === demandedFor);

  function refusalError(refused: ApiFailure): FormError[] {
    const { code = '', details, message, fieldErrors } = refused;
    const reasonId = asksReason ? REASON_ID : undefined;
    if (fieldErrors.length) {
      const ids: Record<string, string | undefined> = {
        actualArrivalAt: TIME_ID,
        parkingSpotCode: SPOT_ID,
        overrideReason: reasonId,
      };
      return fieldErrors.map((error) => ({ fieldId: ids[error.field], message: error.message }));
    }
    const lost = SPOT_REFUSALS[code];
    if (lost) {
      const spot = String(details?.parkingSpotCode ?? sent?.spotCode ?? '');
      const outcome = arriving ? 'parked' : 'moved';
      return [
        {
          fieldId: SPOT_ID,
          message: `${lost(spot)}, so the aircraft was not ${outcome}. Choose another spot.`,
        },
      ];
    }
    if (code === 'CAPABILITY_REQUIRED' && details?.capability === 'DISPATCH_OVERRIDE') {
      const preferred = sent?.passesOver ? `preferred spot ${sent.passesOver}` : 'a preferred spot';
      return [
        {
          fieldId: SPOT_ID,
          message: `You may not pass over ${preferred}. Choose another spot.`,
        },
      ];
    }
    if (code === 'PARKING_OVERRIDE_REASON_REQUIRED') {
      return [{ fieldId: reasonId, message }];
    }
    return [{ fieldId: code === 'ACTUAL_TIME_IN_FUTURE' ? TIME_ID : undefined, message }];
  }

  const errors = problems.length ? problems : failure ? refusalError(failure) : [];
  const errorAt = (id: string) => errors.find(({ fieldId }) => fieldId === id)?.message;

  function submit() {
    const found: FormError[] = [];
    if (arriving && !time.utc) {
      found.push({ fieldId: TIME_ID, message: time.problem ?? 'Enter the arrival time.' });
    }
    const { spotCode } = choice;
    if (!spotCode) {
      found.push({
        fieldId: SPOT_ID,
        message: choice.cleared ? 'Choose another parking spot.' : 'Choose a parking spot.',
      });
    } else if (spotCode === visit.parkingSpotCode) {
      // The picker does not offer this spot, but a refresh can put the aircraft on the chosen one.
      found.push({
        fieldId: SPOT_ID,
        message: `The aircraft already stands on spot ${spotCode}. Choose another spot.`,
      });
    }
    const overrideReason = reason.trim();
    if (asksReason && !overrideReason) {
      found.push({ fieldId: REASON_ID, message: 'Enter why the preferred spot is passed over.' });
    } else if (asksReason && !REASON_FITS.test(overrideReason)) {
      found.push({ fieldId: REASON_ID, message: 'The reason must be 500 characters or fewer.' });
    }
    setProblems(found);
    if (found.length || !spotCode) {
      setFailedSubmits(failedSubmits + 1);
      return;
    }
    setSent(choice);
    const spot = { parkingSpotCode: spotCode, ...(asksReason && { overrideReason }) };
    const { visitId } = visit;
    if (props.kind === 'move') {
      props.action.send({ visitId, body: spot });
    } else if (time.utc) {
      props.action.send({ visitId, body: { actualArrivalAt: time.utc, ...spot } });
    }
  }

  // With a request out, the picker could take its own effect for another aircraft's.
  const settled = state.status === 'idle' || state.status === 'refused';

  return (
    <AppDialog
      open
      title={`${arriving ? 'Record arrival of' : 'Move'} ${visit.tailNumber}`}
      onClose={onClose}
    >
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
        {arriving && (
          <AirportTimeField
            id={TIME_ID}
            label="Arrival time"
            timeZone={timeZone}
            value={time}
            onChange={setTime}
            error={errorAt(TIME_ID)}
            required
          />
        )}
        {settled
          ? renderSpotPicker({
              id: SPOT_ID,
              categoryCode: aircraft.categoryCode,
              currentSpotCode: visit.parkingSpotCode,
              value: choice.spotCode,
              onChange: ({ spotCode, passesOver }) =>
                setChoice(spotCode === null ? clearSpot : { spotCode, passesOver, cleared: false }),
              error: errorAt(SPOT_ID),
            })
          : choice.spotCode && <Typography>Chosen spot: {choice.spotCode}</Typography>}
        {asksReason && (
          <FormField
            id={REASON_ID}
            label="Reason for passing over a preferred spot"
            error={errorAt(REASON_ID)}
            value={reason}
            onChange={(event) => setReason(event.target.value)}
            multiline
            minRows={2}
            required
          />
        )}
        <UnknownActionResult action={action} />
        <Box>
          <Button
            type="submit"
            variant="contained"
            loading={state.status === 'sending'}
            disabled={state.status === 'unknown' || state.status === 'confirmed'}
          >
            {arriving ? 'Park aircraft' : 'Move aircraft'}
          </Button>
        </Box>
      </Box>
    </AppDialog>
  );
}
