import { zodResolver } from '@hookform/resolvers/zod';
import Box from '@mui/material/Box';
import Button from '@mui/material/Button';
import MenuItem from '@mui/material/MenuItem';
import Typography from '@mui/material/Typography';
import { useEffect, useRef, useState } from 'react';
import { type Control, useController, useForm } from 'react-hook-form';
import { z } from 'zod';

import type { ApiFailure, Schemas } from '../../api';
import { ErrorSummary, type FormError, FormField, type FormFieldProps } from '../../shared';

type ParkingArea = Schemas['ParkingArea'];

// The limits of the parking requests, applied to the trimmed value. The server counts characters as
// code points, hence the u flag. The summary lists the fields in this order.
const SHAPE = {
  code: z
    .string()
    .trim()
    .regex(
      /^[A-Za-z0-9][A-Za-z0-9_-]{0,31}$/,
      'The code must be 1 to 32 letters, digits, hyphens or underscores, starting with a letter or digit.',
    ),
  area: z.string(),
  name: z
    .string()
    .trim()
    .regex(/^[^\0]{1,120}$/u, 'The name must be 1 to 120 characters.'),
  notes: z
    .string()
    .trim()
    .regex(/^[^\0]*$/, 'The notes hold a character that cannot be saved.')
    .transform((notes) => notes || null),
};
const OPTIONAL_AREA = z.object(SHAPE);
const REQUIRED_AREA = z.object({ ...SHAPE, area: z.string().min(1, 'Choose an area.') });

type Values = z.input<typeof OPTIONAL_AREA>;
type Body = z.output<typeof OPTIONAL_AREA>;
type Field = keyof Values;

const FIELDS = Object.keys(SHAPE) as Field[];

const isField = (field: string | undefined): field is Field =>
  field !== undefined && Object.hasOwn(SHAPE, field);

// The page shows these: the save may have worked, or trying again is the way out.
const LEFT_TO_PAGE: ReadonlySet<ApiFailure['kind']> = new Set([
  'unknown-outcome',
  'network',
  'timeout',
]);

/** What the form says about a refusal, routed by its code because every 409 has the same kind. */
function refusalErrors(
  { kind, code, fieldErrors, details, message }: ApiFailure,
  isNew: boolean,
): { field?: string; message: string }[] {
  if (code === 'CONCURRENT_MODIFICATION' || LEFT_TO_PAGE.has(kind)) {
    return [];
  }
  if (code === 'PARKING_CONFLICT') {
    // The server does not say which of the two is taken. An existing code cannot change.
    const taken = isNew ? 'The code or the name' : 'The name';
    return [{ message: `${taken} is already used.` }];
  }
  if (code === 'PARKING_SPOT_OCCUPIED' && details?.parkingSpotCodes) {
    const spots = details.parkingSpotCodes.split(',').join(', ');
    return [{ message: `The save would close occupied spots: ${spots}.` }];
  }
  return fieldErrors.length ? [...fieldErrors] : [{ field: details?.field, message }];
}

/** Every area in tree order with its full path, without the omitted area and those inside it. */
function areaPaths(
  areas: ParkingArea[],
  omit: string | undefined,
  above = '',
): { code: string; path: string }[] {
  return areas.flatMap(({ code, name, children }) => {
    if (code === omit) {
      return [];
    }
    const path = above + name;
    return [{ code, path }, ...areaPaths(children, omit, `${path} / `)];
  });
}

function TextControl({
  control,
  field,
  ...props
}: FormFieldProps & { control: Control<Values, unknown, Body>; field: Field }) {
  const {
    field: { value, onChange, onBlur },
  } = useController({ control, name: field });
  return <FormField {...props} value={value} onChange={onChange} onBlur={onBlur} />;
}

/** The fields and refusals that the area and spot forms share. */
export function ParkingRecordForm({
  idPrefix,
  record,
  areas,
  areaSelect,
  saving,
  failure,
  onSubmit,
  onUnsavedChange,
}: {
  idPrefix: string;
  // Left out for a new record.
  record?: { code: string; area: string; name: string; notes: string | null };
  areas: ParkingArea[];
  areaSelect: {
    // The name the server gives the field.
    field: string;
    label: string;
    // The text of the choice of no area, left out when the record needs one.
    none?: string;
    omit?: string;
  };
  saving: boolean;
  failure: ApiFailure | null;
  onSubmit: (body: Body) => void;
  onUnsavedChange?: (unsaved: boolean) => void;
}) {
  // Read once: a later read must not replace what the worker has typed.
  const [saved] = useState(record);
  const { control, formState, handleSubmit } = useForm({
    resolver: zodResolver(areaSelect.none === undefined ? REQUIRED_AREA : OPTIONAL_AREA),
    defaultValues: {
      code: saved?.code ?? '',
      area: saved?.area ?? '',
      name: saved?.name ?? '',
      notes: saved?.notes ?? '',
    },
    // Errors change only on Save, and focus goes to the summary rather than to a field.
    reValidateMode: 'onSubmit',
    shouldFocusError: false,
  });

  const fieldId = (field: Field) => `${idPrefix}-${field}`;

  const { isDirty } = formState;
  const reported = useRef(false);
  useEffect(() => {
    if (reported.current !== isDirty) {
      reported.current = isDirty;
      onUnsavedChange?.(isDirty);
    }
  }, [isDirty, onUnsavedChange]);

  const invalid: FormError[] = FIELDS.flatMap((field) => {
    const message = formState.errors[field]?.message;
    return message ? [{ fieldId: fieldId(field), message }] : [];
  });
  const refused = failure ? refusalErrors(failure, !saved) : [];
  const errors: FormError[] = invalid.length
    ? invalid
    : refused.map(({ field, message }) => {
        const name = field === areaSelect.field ? 'area' : field;
        // An existing code is text, with no field to go to.
        const shown = isField(name) && !(saved && name === 'code');
        return { fieldId: shown ? fieldId(name) : undefined, message };
      });

  // Both counters are set while rendering, so that they change in the same update that brings the
  // errors, which ErrorSummary requires.
  const { submitCount } = formState;
  const [failedSubmit, setFailedSubmit] = useState(0);
  if (invalid.length && failedSubmit !== submitCount) {
    setFailedSubmit(submitCount);
  }
  const [answer, setAnswer] = useState<{ failure: ApiFailure | null; count: number }>({
    failure: null,
    count: 0,
  });
  if (answer.failure !== failure) {
    setAnswer({ failure, count: answer.count + 1 });
  }

  const textProps = (field: Field) => ({
    control,
    field,
    id: fieldId(field),
    error: errors.find((error) => error.fieldId === fieldId(field))?.message,
  });

  return (
    <Box
      component="form"
      noValidate
      onSubmit={(event) => void handleSubmit((body) => onSubmit(body))(event)}
      sx={{ display: 'flex', flexDirection: 'column', gap: 2, maxWidth: 480 }}
    >
      <ErrorSummary errors={errors} attempt={answer.count + failedSubmit} />
      {saved ? (
        <Typography>Code: {saved.code}</Typography>
      ) : (
        <TextControl
          {...textProps('code')}
          label="Code"
          helperText="Cannot be changed later."
          required
        />
      )}
      <TextControl
        {...textProps('area')}
        label={areaSelect.label}
        required={areaSelect.none === undefined}
        select
        slotProps={{
          // A list portalled to the body would be outside every landmark.
          select: {
            displayEmpty: areaSelect.none !== undefined,
            MenuProps: { disablePortal: true },
          },
          inputLabel: areaSelect.none === undefined ? undefined : { shrink: true },
        }}
      >
        {areaSelect.none !== undefined && <MenuItem value="">{areaSelect.none}</MenuItem>}
        {areaPaths(areas, areaSelect.omit).map(({ code, path }) => (
          <MenuItem key={code} value={code}>
            {path}
          </MenuItem>
        ))}
      </TextControl>
      <TextControl {...textProps('name')} label="Name" required />
      <TextControl
        {...textProps('notes')}
        label="Notes"
        helperText="Optional."
        multiline
        minRows={2}
      />
      <Box>
        <Button type="submit" variant="contained" loading={saving}>
          Save
        </Button>
      </Box>
    </Box>
  );
}

export type AreaFormProps = {
  areas: ParkingArea[];
  saving: boolean;
  failure: ApiFailure | null;
  onUnsavedChange?: (unsaved: boolean) => void;
} & (
  | { record?: undefined; onSubmit: (values: Schemas['ParkingAreaCreateRequest']) => void }
  | { record: ParkingArea; onSubmit: (values: Schemas['ParkingAreaUpdateRequest']) => void }
);

export function AreaForm({ record, onSubmit, ...props }: AreaFormProps) {
  return (
    <ParkingRecordForm
      {...props}
      idPrefix="area"
      record={record && { ...record, area: record.parentAreaCode ?? '' }}
      areaSelect={{
        field: 'parentAreaCode',
        label: 'Parent area',
        none: 'No parent (top-level area)',
        omit: record?.code,
      }}
      onSubmit={({ code, area, name, notes }) => {
        const values = { parentAreaCode: area || null, name, notes };
        if (record) {
          onSubmit(values);
        } else {
          onSubmit({ code, ...values });
        }
      }}
    />
  );
}
