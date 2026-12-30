import Typography from '@mui/material/Typography';

import { UnknownOutcomeState } from '../../shared';
import type { useVisitAction } from './useVisitAction';

type Action = Pick<ReturnType<typeof useVisitAction<unknown>>, 'state' | 'retry' | 'discard'>;

/** What a form shows while the result of its action is unknown, and nothing otherwise. */
export function UnknownActionResult({ action }: { action: Action }) {
  const { state } = action;
  if (state.status !== 'unknown') {
    return null;
  }

  return (
    <>
      <UnknownOutcomeState
        // Left out until the time the server asked to wait for has passed.
        onRetry={state.retryAt === undefined ? action.retry : undefined}
        onDiscard={action.discard}
        retrying={state.retrying}
      />
      {state.failure && (
        <Typography>The last retry did not get through: {state.failure.message}</Typography>
      )}
      {state.retryAt !== undefined && (
        <Typography>Retry will be offered after a short wait.</Typography>
      )}
    </>
  );
}
