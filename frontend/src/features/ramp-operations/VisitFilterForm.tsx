import Box from '@mui/material/Box';
import Button from '@mui/material/Button';
import MenuItem from '@mui/material/MenuItem';
import { type ReactNode, type SubmitEvent, useId, useState } from 'react';

import type { Schemas } from '../../api';
import { FormField, type FormFieldProps } from '../../shared';
import { parseTailNumber } from './tailNumber';
import { STATUSES, TAIL_NUMBER_ERROR } from './visitList';

/** The filters that every visit list has. */
interface CommonFields {
  tailNumber: string;
  status: string;
}

/** The tail number to send, or the message that keeps it from being sent. Neither when empty. */
export function checkTailNumber(tailNumber: string): {
  filters: { tailNumber?: string };
  errors: { tailNumber?: string };
} {
  if (!tailNumber) {
    return { filters: {}, errors: {} };
  }
  const { value, valid } = parseTailNumber(tailNumber);
  return valid
    ? { filters: { tailNumber: value }, errors: {} }
    : { filters: {}, errors: { tailNumber: TAIL_NUMBER_ERROR } };
}

/** The filters of a visit list. What is typed is applied only on confirming. */
export function VisitFilterForm<Fields extends CommonFields & Record<keyof Fields, string>>({
  applied,
  errors,
  statuses,
  allStatusesLabel,
  statusWidth,
  onApply,
  children,
}: {
  /** The fields as the address has them. */
  applied: Fields;
  errors: Partial<Record<keyof Fields, string>>;
  statuses: readonly Schemas['VisitStatus'][];
  /** The choice that leaves the status open. */
  allStatusesLabel: string;
  statusWidth: number;
  onApply: (fields: Fields) => void;
  /** Draws the list's other fields, from the props of a field by its name. */
  children?: (
    field: (
      name: keyof Fields & string,
    ) => Pick<FormFieldProps, 'id' | 'value' | 'error' | 'onChange'>,
  ) => ReactNode;
}) {
  const id = useId();
  const source = JSON.stringify(applied);
  const [draft, setDraft] = useState({ source, fields: applied });
  // The address changed under the form, as on going back. Remounting instead would drop the focus.
  if (draft.source !== source) {
    setDraft({ source, fields: applied });
  }

  const field = (name: keyof Fields & string) => ({
    id: `${id}-${name}`,
    value: draft.fields[name],
    error: errors[name],
    onChange: ({ target }: { target: { value: string } }) =>
      setDraft((current) => ({
        ...current,
        fields: { ...current.fields, [name]: target.value },
      })),
  });

  const submit = (event: SubmitEvent) => {
    event.preventDefault();
    onApply(draft.fields);
  };

  return (
    <Box
      component="form"
      noValidate
      aria-label="Filters"
      onSubmit={submit}
      sx={{ display: 'flex', flexWrap: 'wrap', alignItems: 'flex-start', gap: 2, mb: 3 }}
    >
      <FormField
        {...field('tailNumber')}
        label="Tail number"
        helperText="The whole tail number, such as N172SP."
        sx={{ width: 280 }}
      />
      <FormField
        {...field('status')}
        label="Status"
        select
        value={draft.fields.status || 'ALL'}
        // A list portalled to the body would be outside every landmark.
        slotProps={{ select: { MenuProps: { disablePortal: true } } }}
        sx={{ width: statusWidth }}
      >
        <MenuItem value="ALL">{allStatusesLabel}</MenuItem>
        {statuses.map((status) => (
          <MenuItem key={status} value={status}>
            {STATUSES[status].label}
          </MenuItem>
        ))}
      </FormField>
      {children?.(field)}
      <Button type="submit" variant="contained">
        Apply filters
      </Button>
    </Box>
  );
}
