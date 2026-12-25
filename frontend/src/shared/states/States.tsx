import Alert from '@mui/material/Alert';
import Box from '@mui/material/Box';
import Button from '@mui/material/Button';
import CircularProgress from '@mui/material/CircularProgress';
import Typography from '@mui/material/Typography';

export function LoadingState({ message }: { message: string }) {
  return (
    <Box role="status" sx={{ display: 'flex', alignItems: 'center', gap: 2 }}>
      {/* The message already says what is happening, so the spinner is decoration. */}
      <CircularProgress size={24} aria-hidden />
      <Typography color="text.secondary">{message}</Typography>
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
