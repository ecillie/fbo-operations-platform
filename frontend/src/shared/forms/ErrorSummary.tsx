import Alert from '@mui/material/Alert';
import AlertTitle from '@mui/material/AlertTitle';
import Box from '@mui/material/Box';
import Link from '@mui/material/Link';
import { useEffect, useId, useRef } from 'react';

export type FormError = {
  // Left out for a problem that no single field can fix.
  fieldId?: string;
  message: string;
};

export function ErrorSummary({ errors, attempt }: { errors: FormError[]; attempt: number }) {
  const summary = useRef<HTMLDivElement>(null);
  const titleId = useId();
  const handledAttempt = useRef(0);

  // Keyed on the attempt alone, so that editing a field never pulls focus back here. Errors must
  // therefore arrive in the same update that raises the attempt. Mounting with errors at attempt 0
  // leaves focus alone, since nothing has been submitted.
  useEffect(() => {
    if (handledAttempt.current !== attempt) {
      handledAttempt.current = attempt;
      summary.current?.focus();
    }
  }, [attempt]);

  if (errors.length === 0) {
    return null;
  }

  return (
    <Alert ref={summary} severity="error" tabIndex={-1} aria-labelledby={titleId} sx={{ mb: 3 }}>
      <AlertTitle id={titleId}>There is a problem</AlertTitle>
      <Box component="ul" sx={{ m: 0, pl: 2 }}>
        {errors.map(({ fieldId, message }, index) => (
          <li key={index}>
            {fieldId ? (
              <Link
                href={`#${fieldId}`}
                color="inherit"
                onClick={(event) => {
                  // Following the fragment would change the route's URL.
                  event.preventDefault();
                  document.getElementById(fieldId)?.focus();
                }}
              >
                {message}
              </Link>
            ) : (
              message
            )}
          </li>
        ))}
      </Box>
    </Alert>
  );
}
