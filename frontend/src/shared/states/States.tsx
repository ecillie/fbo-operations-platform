import Alert from '@mui/material/Alert';
import Box from '@mui/material/Box';
import Button from '@mui/material/Button';
import CircularProgress from '@mui/material/CircularProgress';
import Typography from '@mui/material/Typography';
import { type ReactNode, useEffect, useState } from 'react';

// Screen readers can miss text that arrives together with its live region. Inside a region,
// this leaves it empty on mount and adds the children in a later task.
export function FilledAfterMount({ children }: { children: ReactNode }) {
  const [mounted, setMounted] = useState(false);
  useEffect(() => {
    const timer = setTimeout(() => setMounted(true));
    return () => clearTimeout(timer);
  }, []);

  return mounted && children;
}

export function LoadingState({ message }: { message: string }) {
  return (
    <Box role="status" sx={{ display: 'flex', alignItems: 'center', gap: 2 }}>
      {/* The message already says what is happening, so the spinner is decoration. */}
      <CircularProgress size={24} aria-hidden />
      <Typography color="text.secondary">
        <FilledAfterMount>{message}</FilledAfterMount>
      </Typography>
    </Box>
  );
}

export function EmptyState({ message }: { message: string }) {
  return <Typography color="text.secondary">{message}</Typography>;
}

export function UnavailableState({
  message,
  requestId,
  onRetry,
}: {
  message: string;
  requestId?: string;
  onRetry?: () => void;
}) {
  return (
    <Alert
      severity="error"
      action={
        onRetry && (
          <Button color="inherit" onClick={onRetry}>
            Retry
          </Button>
        )
      }
    >
      {message}
      {requestId && (
        <Typography variant="body2" sx={{ overflowWrap: 'anywhere' }}>
          Request ID: {requestId}
        </Typography>
      )}
    </Alert>
  );
}
