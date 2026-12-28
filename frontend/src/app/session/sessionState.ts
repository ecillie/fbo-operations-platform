import { ApiFailure, type Schemas } from '../../api';
import type { SessionState } from './session';

/** How far a sign-out asked for on this page has got. */
export type SignOutPhase = 'none' | 'pending' | 'done';

export interface SessionFacts {
  /** What the session read last confirmed: `null` for nobody, `undefined` for no answer yet. */
  data: Schemas['Session'] | null | undefined;
  error: Error | null;
  /** The page had a session and now finds none. */
  lost: boolean;
  /** Another worker signed in over the one whose data the cache holds. */
  replaced: boolean;
  signOutPhase: SignOutPhase;
}

/** A confirmed answer wins over a later failed read, so the app stays up through one. */
export function toSessionState({
  data,
  error,
  lost,
  replaced,
  signOutPhase,
}: SessionFacts): SessionState {
  if (data === null) {
    if (signOutPhase !== 'none') {
      return { status: 'signed-out', reason: 'by-choice' };
    }
    return { status: 'signed-out', reason: lost ? 'ended' : undefined };
  }
  if (replaced) {
    // Keeps the pages off the screen until the cache is clear, and remounts them.
    return { status: 'loading' };
  }
  if (data) {
    const { workerId, role, capabilities } = data;
    return { status: 'signed-in', workerId, role, capabilities };
  }
  if (error) {
    return {
      status: 'unavailable',
      requestId: error instanceof ApiFailure ? error.requestId : undefined,
    };
  }
  return { status: 'loading' };
}
