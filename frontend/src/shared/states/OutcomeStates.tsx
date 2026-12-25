import Alert from '@mui/material/Alert';
import Button from '@mui/material/Button';
import { useEffect, useState } from 'react';

export function ConflictState({ onReload }: { onReload: () => void }) {
  return (
    <Alert
      severity="warning"
      action={
        <Button color="inherit" onClick={onReload}>
          Reload
        </Button>
      }
    >
      Your change was not saved because this record changed after you opened it. Reload to see the
      latest version.
    </Alert>
  );
}

export function StaleDataState({
  lastUpdated,
  onRefresh,
}: {
  lastUpdated: string;
  onRefresh: () => void;
}) {
  // As in LoadingState: the polite region mounts empty and its text follows in a later task.
  const [regionMounted, setRegionMounted] = useState(false);
  useEffect(() => {
    const timer = setTimeout(() => setRegionMounted(true));
    return () => clearTimeout(timer);
  }, []);

  return (
    <Alert
      role="status"
      severity="info"
      action={
        <Button color="inherit" onClick={onRefresh}>
          Refresh
        </Button>
      }
    >
      {regionMounted && `This data may be out of date. Last updated ${lastUpdated}.`}
    </Alert>
  );
}

export function UnknownOutcomeState({ onRetry }: { onRetry?: () => void }) {
  return (
    <Alert
      severity="warning"
      action={
        onRetry && (
          <Button color="inherit" onClick={onRetry}>
            Retry
          </Button>
        )
      }
    >
      The change may or may not have happened. Check the current record before trying again.
    </Alert>
  );
}
