import { useMutation, type UseMutationOptions } from '@tanstack/react-query';
import { useEffect, useRef, useState } from 'react';

import { ApiFailure, createIdempotentAction, type IdempotentAction, type Schemas } from '../../api';

type Visit = Schemas['AircraftVisit'];

export type VisitActionState =
  | { status: 'idle' }
  | { status: 'sending' }
  | { status: 'confirmed'; visit: Visit }
  | { status: 'refused'; failure: ApiFailure }
  /**
   * The request may or may not have taken effect, also while `retrying` sends it again. `retryAt`,
   * in milliseconds since the epoch, is set until the time the server asked to wait for has passed.
   * `failure` says why the last retry did not get through.
   */
  | { status: 'unknown'; retrying: boolean; retryAt?: number; failure?: ApiFailure };

function leavesOutcomeUnknown({ kind, code }: ApiFailure) {
  return kind === 'unknown-outcome' || code === 'IDEMPOTENCY_IN_PROGRESS';
}

// The kinds with which the server rules on the request itself.
const VERDICTS = new Set<ApiFailure['kind']>([
  'invalid-request',
  'not-found',
  'conflict',
  'rule-violation',
]);
// Conflicts that are about the key, and so say nothing of what the first request did.
const KEY_CONFLICTS = new Set(['IDEMPOTENCY_IN_PROGRESS', 'IDEMPOTENCY_KEY_REUSED']);

/** Whether a retry's failure shows that the request will not take effect. */
function endsRetry({ kind, code }: ApiFailure) {
  return VERDICTS.has(kind) && !KEY_CONFLICTS.has(code ?? '');
}

/**
 * One kind of change to one visit, followed from sending until its result is known. It shows
 * nothing. A component that moves to another visit must be remounted.
 *
 * `options` comes from one of the keyed factories in `./mutations`, `visit` is the visit as last
 * read, or undefined for a new one, and `tookEffect` says whether a visit shows what a request asked
 * for.
 */
export function useVisitAction<Variables>(
  options: UseMutationOptions<Visit, Error, IdempotentAction<Variables>>,
  visit: Visit | undefined,
  tookEffect: (visit: Visit, variables: Variables) => boolean,
) {
  const { mutate } = useMutation(options);
  const [state, setState] = useState<VisitActionState>({ status: 'idle' });
  // A discarded request that the visit did not show when it was discarded.
  const [discarded, setDiscarded] = useState<{ variables: Variables }>();
  // The action without a result. A ref, so that a second press before a render sends nothing.
  const open = useRef<{ action: IdempotentAction<Variables>; inFlight: boolean }>(null);
  const retryAt = state.status === 'unknown' ? state.retryAt : undefined;

  useEffect(() => {
    if (retryAt === undefined) return;
    const timer = setTimeout(
      () => setState((now) => ({ ...now, retryAt: undefined })),
      retryAt - Date.now(),
    );
    return () => clearTimeout(timer);
  }, [retryAt]);

  function attempt(action: IdempotentAction<Variables>, isRetry = false) {
    open.current = { action, inFlight: true };
    mutate(action, {
      onSuccess: (confirmed) => {
        open.current = null;
        setState({ status: 'confirmed', visit: confirmed });
      },
      onError: (error) => {
        const failure = error as ApiFailure;
        if (isRetry ? endsRetry(failure) : !leavesOutcomeUnknown(failure)) {
          open.current = null;
          setState({ status: 'refused', failure });
          return;
        }
        open.current = { action, inFlight: false };
        const wait = failure.retryAfterSeconds;
        setState({
          status: 'unknown',
          retrying: false,
          retryAt: wait === undefined ? undefined : Date.now() + wait * 1_000,
          failure: isRetry ? failure : undefined,
        });
      },
    });
  }

  return {
    state,
    /** Starts a new action. Does nothing while the last one has no result. */
    send: (variables: Variables) => {
      if (open.current) return;
      setDiscarded(undefined);
      setState({ status: 'sending' });
      attempt(createIdempotentAction(variables));
    },
    /** Sends the unknown request again, with its key. */
    retry: () => {
      if (!open.current || open.current.inFlight || retryAt !== undefined) return;
      setState({ status: 'unknown', retrying: true });
      attempt(open.current.action, true);
    },
    /** Drops the unknown request. It can still take effect. */
    discard: () => {
      if (!open.current || open.current.inFlight) return;
      const { variables } = open.current.action;
      open.current = null;
      setState({ status: 'idle' });
      setDiscarded(visit && !tookEffect(visit, variables) ? { variables } : undefined);
    },
    /** The visit now shows what a discarded request asked for, though it did not at the discard. */
    tookEffectLate:
      discarded !== undefined && visit !== undefined && tookEffect(visit, discarded.variables),
    dismissTookEffectLate: () => {
      setDiscarded(undefined);
    },
  };
}
