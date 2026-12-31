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
  signOutPhase: SignOutPhase;
}

// formatInstant refuses a bare offset such as "+05:00", which Intl may accept.
function namedZone(timeZone: string | undefined): string {
  if (!timeZone || /^[+-]/.test(timeZone)) {
    return 'UTC';
  }
  try {
    new Intl.DateTimeFormat('en-US', { timeZone });
    return timeZone;
  } catch {
    return 'UTC';
  }
}

/** A confirmed answer wins over a later failed read, so the app stays up through one. */
export function toSessionState({ data, error, lost, signOutPhase }: SessionFacts): SessionState {
  if (data === null) {
    if (signOutPhase !== 'none') {
      return { status: 'signed-out', reason: 'by-choice' };
    }
    return { status: 'signed-out', reason: lost ? 'ended' : undefined };
  }
  if (data) {
    const { workerId, role, capabilities } = data;
    const airportTimezone = namedZone(data.airportTimezone);
    return { status: 'signed-in', workerId, role, capabilities, airportTimezone };
  }
  if (error) {
    return {
      status: 'unavailable',
      requestId: error instanceof ApiFailure ? error.requestId : undefined,
    };
  }
  return { status: 'loading' };
}
