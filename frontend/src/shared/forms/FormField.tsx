import TextField, { type TextFieldProps } from '@mui/material/TextField';

export type FormFieldProps = Omit<TextFieldProps, 'id' | 'label' | 'error'> & {
  // The ErrorSummary entry for this field names the same id as its fieldId.
  id: string;
  label: string;
  // Shown in place of helperText while the field is invalid.
  error?: string;
};

export function FormField({ id, error, helperText, select, slotProps, ...props }: FormFieldProps) {
  return (
    <TextField
      {...props}
      id={id}
      select={select}
      error={Boolean(error)}
      helperText={error || helperText}
      // A select's focusable element does not take the field's id by itself.
      slotProps={
        select ? { ...slotProps, select: { SelectDisplayProps: { id } } } : (slotProps ?? {})
      }
    />
  );
}
