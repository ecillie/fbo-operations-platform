import Alert from '@mui/material/Alert';
import Button from '@mui/material/Button';
import type { ReactNode } from 'react';

import { FilledAfterMount } from './States';

// The live region holds only the message, so it is empty on mount and excludes the action.
export function OutcomeAlert({
  severity,
  action,
  children,
}: {
  severity: 'info' | 'success' | 'warning';
  action?: ReactNode;
  children: ReactNode;
}) {
  return (
    // Without a role of its own, Alert would be an assertive role="alert".
    <Alert role="none" severity={severity} action={action}>
      <div role="status">
        <FilledAfterMount>{children}</FilledAfterMount>
      </div>
    </Alert>
  );
}

export function SavedState() {
  return <OutcomeAlert severity="success">Saved</OutcomeAlert>;
}

export function ConflictState({ onReload }: { onReload: () => void }) {
  return (
    <OutcomeAlert
      severity="warning"
      action={
        <Button color="inherit" onClick={onReload}>
          Reload
        </Button>
      }
    >
      Your change was not saved because this record changed after you opened it. Reload to see the
      latest version.
    </OutcomeAlert>
  );
}

export function StaleDataState({
  lastUpdated,
  onRefresh,
}: {
  lastUpdated: string;
  onRefresh: () => void;
}) {
  return (
    <OutcomeAlert
      severity="info"
      action={
        <Button color="inherit" onClick={onRefresh}>
          Refresh
        </Button>
      }
    >
      {`This data may be out of date. Last updated ${lastUpdated}.`}
    </OutcomeAlert>
  );
}

// Retry becomes busy under the user's own press. The `disabled` attribute would drop the keyboard
// focus then, so a busy button only says that it is disabled and ignores the press.
function UnknownOutcomeButton({
  busy,
  onClick,
  children,
}: {
  busy: boolean;
  onClick: () => void;
  children: ReactNode;
}) {
  return (
    <Button
      color="inherit"
      aria-disabled={busy}
      disableRipple={busy}
      onClick={busy ? undefined : onClick}
      sx={{
        '&[aria-disabled="true"]': {
          color: 'action.disabled',
          backgroundColor: 'transparent',
          cursor: 'default',
        },
      }}
    >
      {children}
    </Button>
  );
}

export function UnknownOutcomeState({
  onRetry,
  onDiscard,
  retrying = false,
}: {
  onRetry?: () => void;
  onDiscard?: () => void;
  retrying?: boolean;
}) {
  const hasActions = Boolean(onRetry || onDiscard);
  const busy = hasActions && retrying;
  const advice = busy
    ? 'The request is being sent again.'
    : 'Check the current record before trying again.';
  const discardWarning = onDiscard
    ? ' If you discard it, the first request can still take effect.'
    : '';

  return (
    <OutcomeAlert
      severity="warning"
      action={
        hasActions && (
          <>
            {onRetry && (
              <UnknownOutcomeButton busy={busy} onClick={onRetry}>
                Retry
              </UnknownOutcomeButton>
            )}
            {onDiscard && (
              <UnknownOutcomeButton busy={busy} onClick={onDiscard}>
                Discard
              </UnknownOutcomeButton>
            )}
          </>
        )
      }
    >
      {`The change may or may not have happened. ${advice}${discardWarning}`}
    </OutcomeAlert>
  );
}
