import FormControl from '@mui/material/FormControl';
import FormControlLabel from '@mui/material/FormControlLabel';
import FormLabel from '@mui/material/FormLabel';
import Radio from '@mui/material/Radio';
import RadioGroup from '@mui/material/RadioGroup';
import Stack from '@mui/material/Stack';
import { useEffect, useEffectEvent, useState } from 'react';

import { AirportTimeError, airportLocalToUtc, utcToAirportLocal } from '../format/airportLocalTime';
import { FormField } from './FormField';

// A form must not send while problem is set. Both null means the field is empty.
export type AirportTimeValue = { utc: string | null; problem: string | null };

export type AirportTimeFieldProps = {
  // The ErrorSummary entry for this field names the same id as its fieldId.
  id: string;
  label: string;
  // The airport's IANA zone, such as "America/New_York".
  timeZone: string;
  value: AirportTimeValue;
  // Also called once, with a problem, for a given time that the field cannot show.
  onChange: (value: AirportTimeValue) => void;
  // Shown in place of the field's own problem and of helperText.
  error?: string;
  helperText?: string;
  required?: boolean;
  disabled?: boolean;
};

const INCOMPLETE = 'Enter a full date and time';
const SKIPPED = 'This time does not exist at the airport: the clocks skip it';
const REPEATED = 'This time occurs twice at the airport: choose which one you mean';
const OUTSIDE_YEARS = 'Enter a time in the years 1 to 9999';

// A datetime-local input also accepts years of five and six digits.
const FOUR_DIGIT_YEAR = /^\d{4}-/;

// Null for a time outside the years 1 to 9999, because an error while rendering breaks the page.
function convertOrNull<T>(
  convert: (time: string, timeZone: string) => T,
  time: string,
  timeZone: string,
): T | null {
  try {
    return convert(time, timeZone);
  } catch (error) {
    if (error instanceof AirportTimeError) {
      return null;
    }
    throw error;
  }
}

// The offset at which the airport's clocks show `local` at the moment `utc`, such as "UTC-04:00".
function offsetName(local: string, utc: string): string {
  const minutes = Math.round((Date.parse(`${local}Z`) - Date.parse(utc)) / 60_000);
  const size = Math.abs(minutes);
  const pad = (part: number) => String(part).padStart(2, '0');
  return `UTC${minutes < 0 ? '-' : '+'}${pad(Math.floor(size / 60))}:${pad(size % 60)}`;
}

export function AirportTimeField({
  id,
  label,
  timeZone,
  value,
  onChange,
  error,
  helperText,
  required,
  disabled,
}: AirportTimeFieldProps) {
  // What the person last typed. A time with no single moment cannot be rebuilt from the value.
  const [typed, setTyped] = useState<{ local: string; value: AirportTimeValue }>();
  const typedIsShown =
    typed && typed.value.utc === value.utc && typed.value.problem === value.problem;
  // The form gave another value, so a later one with the same content is not what was typed either.
  if (typed && !typedIsShown) {
    setTyped(undefined);
  }
  const converted = typedIsShown
    ? typed.local
    : value.utc
      ? convertOrNull(utcToAirportLocal, value.utc, timeZone)
      : '';
  const local = converted ?? '';
  const moments =
    (FOUR_DIGIT_YEAR.test(local) && convertOrNull(airportLocalToUtc, local, timeZone)) || [];
  const problem = value.problem ?? (converted === null ? OUTSIDE_YEARS : undefined);
  // To the minute, because a given value may carry seconds.
  const chosen = moments.find((moment) => moment.slice(0, 16) === value.utc?.slice(0, 16));

  // Without this the form would send a time that the person cannot see. A problem that the form
  // gave with the time stays. Not through report, because nobody typed this.
  const notShown = converted === null ? value.utc : null;
  const reportNotShown = useEffectEvent(() =>
    onChange({ utc: null, problem: value.problem ?? OUTSIDE_YEARS }),
  );
  useEffect(() => {
    if (notShown) {
      reportNotShown();
    }
  }, [notShown]);

  function report(nextLocal: string, next: AirportTimeValue) {
    setTyped({ local: nextLocal, value: next });
    onChange(next);
  }

  function read(input: HTMLInputElement) {
    const next = input.value;
    if (input.validity.badInput || (next && !FOUR_DIGIT_YEAR.test(next))) {
      report(next, { utc: null, problem: INCOMPLETE });
    } else if (!next) {
      report(next, { utc: null, problem: null });
    } else {
      const found = convertOrNull(airportLocalToUtc, next, timeZone);
      const [first, second] = found ?? [];
      if (!found) {
        report(next, { utc: null, problem: OUTSIDE_YEARS });
      } else if (!first) {
        report(next, { utc: null, problem: SKIPPED });
      } else if (second) {
        report(next, { utc: null, problem: REPEATED });
      } else {
        report(next, { utc: first, problem: null });
      }
    }
  }

  // A half-typed time leaves the input's value empty, so no change event announces it.
  // The form can set the same problem itself, so only what the person typed counts as reported.
  function readIfHalfTyped(input: HTMLInputElement) {
    const halfTyped = input.validity.badInput;
    const reported = typedIsShown && value.problem === INCOMPLETE;
    if (halfTyped ? !reported : !input.value && reported) {
      read(input);
    }
  }

  return (
    <Stack spacing={1}>
      <FormField
        id={id}
        label={`${label} (${timeZone})`}
        type="datetime-local"
        value={local}
        onChange={(event) => read(event.target as HTMLInputElement)}
        onBlur={(event) => readIfHalfTyped(event.target as HTMLInputElement)}
        onKeyDown={(event) => {
          // Enter sends the form without leaving the field.
          if (event.key === 'Enter') {
            readIfHalfTyped(event.target as HTMLInputElement);
          }
        }}
        error={error || problem}
        helperText={helperText}
        required={required}
        disabled={disabled}
      />
      {moments.length > 1 && (
        <FormControl component="fieldset" required={required} disabled={disabled}>
          <FormLabel component="legend">Which of the two times?</FormLabel>
          <RadioGroup
            row
            name={`${id}-moment`}
            value={chosen ?? ''}
            onChange={(event) => report(local, { utc: event.target.value, problem: null })}
          >
            {moments.map((moment) => (
              <FormControlLabel
                key={moment}
                value={moment}
                control={<Radio />}
                label={offsetName(local, moment)}
              />
            ))}
          </RadioGroup>
        </FormControl>
      )}
    </Stack>
  );
}
