import Autocomplete from '@mui/material/Autocomplete';
import Box from '@mui/material/Box';
import Button from '@mui/material/Button';
import { type FormEvent, useState } from 'react';

import type { Schemas } from '../../api';
import { ErrorSummary, type FormError, FormField } from '../../shared';

type Field = keyof Schemas['AirportSettingsRequest'];

// The limits of AirportSettingsRequest, applied to the trimmed value. The server counts characters
// as code points, hence the u flag.
const RULES: Record<Field, [RegExp, string]> = {
  icaoCode: [/^[A-Za-z0-9]{4}$/, 'The ICAO code must be 4 letters or digits.'],
  name: [/^[^\0]{1,160}$/u, 'The airport name must be 1 to 160 characters.'],
  iataCode: [/^([A-Za-z0-9]{3})?$/, 'The IATA code must be 3 letters or digits, or left empty.'],
  timezone: [/./, 'Choose a timezone.'],
  reason: [/^[^\0]{1,500}$/u, 'The reason must be 1 to 500 characters.'],
};

const fieldId = (field: Field) => `airport-${field}`;

const isField = (field: string | undefined): field is Field =>
  field !== undefined && Object.hasOwn(RULES, field);

export function AirportSettingsForm({
  settings,
  onSubmit,
  onCancel,
  pending = false,
  serverErrors = [],
  attempt = 0,
}: {
  // Left out on first setup.
  settings?: Schemas['AirportSettings'];
  onSubmit: (body: Schemas['AirportSettingsRequest']) => void;
  onCancel: () => void;
  pending?: boolean;
  serverErrors?: { field?: string; message: string }[];
  // Raised by the caller in the same update that brings new server errors.
  attempt?: number;
}) {
  // Read once: a later read must not replace what the worker has typed, or lock a first setup.
  const [saved] = useState(settings);
  const [values, setValues] = useState<Record<Field, string>>({
    icaoCode: saved?.icaoCode ?? '',
    name: saved?.name ?? '',
    iataCode: saved?.iataCode ?? '',
    timezone: saved?.timezone ?? '',
    reason: '',
  });
  const [invalid, setInvalid] = useState<FormError[]>([]);
  const [failedChecks, setFailedChecks] = useState(0);
  const [timezones] = useState(() => {
    const known = Intl.supportedValuesOf('timeZone');
    // The server accepts names this browser may not list, such as UTC or a newer zone.
    return !saved || known.includes(saved.timezone) ? known : [saved.timezone, ...known];
  });

  const errors: FormError[] = invalid.length
    ? invalid
    : serverErrors.map(({ field, message }) => ({
        fieldId: isField(field) ? fieldId(field) : undefined,
        message,
      }));

  const set = (field: Field, value: string) =>
    setValues((previous) => ({ ...previous, [field]: value }));

  const fieldProps = (field: Field) => ({
    id: fieldId(field),
    error: errors.find((error) => error.fieldId === fieldId(field))?.message,
  });

  const textProps = (field: Field) => ({
    ...fieldProps(field),
    value: values[field],
    onChange: (event: { target: { value: string } }) => set(field, event.target.value),
  });

  function submit(event: FormEvent) {
    event.preventDefault();
    const icaoCode = values.icaoCode.trim();
    const name = values.name.trim();
    const iataCode = values.iataCode.trim();
    const timezone = values.timezone;
    const reason = values.reason.trim();
    const trimmed = { icaoCode, name, iataCode, timezone, reason };
    const failed = (Object.keys(RULES) as Field[])
      .filter((field) => !RULES[field][0].test(trimmed[field]))
      .map((field) => ({ fieldId: fieldId(field), message: RULES[field][1] }));
    setInvalid(failed);
    if (failed.length) {
      setFailedChecks((previous) => previous + 1);
      return;
    }
    onSubmit({ ...trimmed, iataCode: iataCode || null });
  }

  return (
    <Box
      component="form"
      noValidate
      onSubmit={submit}
      sx={{ display: 'flex', flexDirection: 'column', gap: 2, maxWidth: 480 }}
    >
      <ErrorSummary errors={errors} attempt={attempt + failedChecks} />
      <FormField
        {...textProps('icaoCode')}
        // Opening the form removes the control that had focus. This is the first editable field.
        autoFocus={!saved}
        label="ICAO code"
        required
        helperText={saved ? 'Fixed when the airport was set up.' : '4 letters or digits.'}
        slotProps={{ htmlInput: { readOnly: Boolean(saved) } }}
      />
      <FormField {...textProps('name')} label="Name" autoFocus={Boolean(saved)} required />
      <FormField {...textProps('iataCode')} label="IATA code" helperText="Optional." />
      <Autocomplete
        id={fieldId('timezone')}
        options={timezones}
        value={values.timezone || null}
        onChange={(_, timezone) => set('timezone', timezone ?? '')}
        renderInput={(params) => (
          <FormField {...params} {...fieldProps('timezone')} label="Timezone" required />
        )}
      />
      <FormField
        {...textProps('reason')}
        label="Reason for the change"
        helperText="Kept in the audit record."
        required
        multiline
        minRows={2}
      />
      <Box sx={{ display: 'flex', gap: 2 }}>
        <Button type="submit" variant="contained" loading={pending}>
          Save
        </Button>
        {/* Cancelling a save in flight would hide its refusal. */}
        <Button color="inherit" onClick={onCancel} disabled={pending}>
          Cancel
        </Button>
      </Box>
    </Box>
  );
}
