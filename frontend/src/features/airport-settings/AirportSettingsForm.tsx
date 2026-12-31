import { zodResolver } from '@hookform/resolvers/zod';
import Autocomplete from '@mui/material/Autocomplete';
import Box from '@mui/material/Box';
import Button from '@mui/material/Button';
import { useState } from 'react';
import { type Control, useController, useForm } from 'react-hook-form';
import { z } from 'zod';

import type { Schemas } from '../../api';
import {
  ErrorSummary,
  type FormError,
  FormField,
  type FormFieldProps,
  SAVEABLE,
} from '../../shared';

// The limits of AirportSettingsRequest, applied to the trimmed value. The server counts characters
// as code points, hence regular expressions with the u flag rather than max(), which counts UTF-16
// units. The summary lists the fields in this order.
const SCHEMA = z.object({
  icaoCode: z
    .string()
    .trim()
    .regex(/^[A-Za-z0-9]{4}$/, 'The ICAO code must be 4 letters or digits.'),
  name: z
    .string()
    .trim()
    .regex(SAVEABLE, 'The airport name holds a character that cannot be saved.')
    .regex(/^.{1,160}$/su, 'The airport name must be 1 to 160 characters.'),
  iataCode: z
    .string()
    .trim()
    .regex(/^([A-Za-z0-9]{3})?$/, 'The IATA code must be 3 letters or digits, or left empty.')
    .transform((code) => code || null),
  timezone: z.string().min(1, 'Choose a timezone.'),
  reason: z
    .string()
    .trim()
    .regex(SAVEABLE, 'The reason holds a character that cannot be saved.')
    .regex(/^.{1,500}$/su, 'The reason must be 1 to 500 characters.'),
});

type Values = z.input<typeof SCHEMA>;
type Body = z.output<typeof SCHEMA>;
type Field = keyof Values;

const FIELDS = Object.keys(SCHEMA.shape) as Field[];

const fieldId = (field: Field) => `airport-${field}`;

const isField = (field: string | undefined): field is Field =>
  field !== undefined && Object.hasOwn(SCHEMA.shape, field);

function TextControl({
  control,
  field,
  ...props
}: Omit<FormFieldProps, 'id'> & { control: Control<Values, unknown, Body>; field: Field }) {
  const {
    field: { value, onChange, onBlur },
  } = useController({ control, name: field });
  return (
    <FormField {...props} id={fieldId(field)} value={value} onChange={onChange} onBlur={onBlur} />
  );
}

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
  const { control, formState, handleSubmit } = useForm({
    resolver: zodResolver(SCHEMA),
    defaultValues: {
      icaoCode: saved?.icaoCode ?? '',
      name: saved?.name ?? '',
      iataCode: saved?.iataCode ?? '',
      timezone: saved?.timezone ?? '',
      reason: '',
    },
    // Errors change only on Save, and focus goes to the summary rather than to a field.
    reValidateMode: 'onSubmit',
    shouldFocusError: false,
  });
  const { field: timezone } = useController({ control, name: 'timezone' });
  const [timezones] = useState(() => {
    const known = Intl.supportedValuesOf('timeZone');
    // The server accepts names this browser may not list, such as UTC or a newer zone.
    return !saved || known.includes(saved.timezone) ? known : [saved.timezone, ...known];
  });

  const invalid: FormError[] = FIELDS.flatMap((field) => {
    const message = formState.errors[field]?.message;
    return message ? [{ fieldId: fieldId(field), message }] : [];
  });
  const errors: FormError[] = invalid.length
    ? invalid
    : serverErrors.map(({ field, message }) => ({
        fieldId: isField(field) ? fieldId(field) : undefined,
        message,
      }));

  // The number of the last Save that failed these checks. Set while rendering, so that it changes in
  // the same update that brings the errors, which ErrorSummary requires.
  const { submitCount } = formState;
  const [failedSubmit, setFailedSubmit] = useState(0);
  if (invalid.length && failedSubmit !== submitCount) {
    setFailedSubmit(submitCount);
  }

  const errorFor = (field: Field) =>
    errors.find((error) => error.fieldId === fieldId(field))?.message;

  const textProps = (field: Field) => ({ control, field, error: errorFor(field) });

  return (
    <Box
      component="form"
      noValidate
      onSubmit={(event) => void handleSubmit((body) => onSubmit(body))(event)}
      sx={{ display: 'flex', flexDirection: 'column', gap: 2, maxWidth: 480 }}
    >
      <ErrorSummary errors={errors} attempt={attempt + failedSubmit} />
      <TextControl
        {...textProps('icaoCode')}
        // Opening the form removes the control that had focus. This is the first editable field.
        autoFocus={!saved}
        label="ICAO code"
        required
        helperText={saved ? 'Fixed when the airport was set up.' : '4 letters or digits.'}
        slotProps={{ htmlInput: { readOnly: Boolean(saved) } }}
      />
      <TextControl {...textProps('name')} label="Name" autoFocus={Boolean(saved)} required />
      <TextControl {...textProps('iataCode')} label="IATA code" helperText="Optional." />
      <Autocomplete
        id={fieldId('timezone')}
        options={timezones}
        value={timezone.value || null}
        onChange={(_, zone) => timezone.onChange(zone ?? '')}
        onBlur={timezone.onBlur}
        // A list portalled to the body would be outside every landmark.
        disablePortal
        renderInput={(params) => (
          <FormField
            {...params}
            id={fieldId('timezone')}
            error={errorFor('timezone')}
            label="Timezone"
            required
          />
        )}
      />
      <TextControl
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
