import TextField, { type TextFieldProps } from '@mui/material/TextField';

export type FormFieldProps = Omit<TextFieldProps, 'id' | 'label' | 'error'> & {
  // The ErrorSummary entry for this field names the same id as its fieldId.
  id: string;
  label: string;
  // Shown in place of helperText while the field is invalid.
  error?: string;
};

// Inputs that draw their own placeholder, which a resting label would sit on top of.
const SELF_LABELLED = ['date', 'datetime-local', 'month', 'time', 'week'];

export function FormField({ id, error, helperText, select, slotProps, ...props }: FormFieldProps) {
  const inputLabel = slotProps?.inputLabel;
  const shrunk = SELF_LABELLED.includes(props.type ?? '') && {
    inputLabel:
      typeof inputLabel === 'function'
        ? (ownerState: Parameters<typeof inputLabel>[0]) => ({
            ...inputLabel(ownerState),
            shrink: true,
          })
        : { ...inputLabel, shrink: true },
  };

  return (
    <TextField
      {...props}
      id={id}
      select={select}
      error={Boolean(error)}
      helperText={error || helperText}
      slotProps={{ ...slotProps, ...shrunk }}
    />
  );
}
