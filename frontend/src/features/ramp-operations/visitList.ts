import type { Schemas } from '../../api';
import type { StatusTone } from '../../shared';

export const STATUSES: Record<Schemas['VisitStatus'], { label: string; tone: StatusTone }> = {
  EXPECTED: { label: 'Expected', tone: 'neutral' },
  INBOUND: { label: 'Inbound', tone: 'info' },
  ON_RAMP: { label: 'On ramp', tone: 'success' },
  DEPARTED: { label: 'Departed', tone: 'neutral' },
  CANCELLED: { label: 'Cancelled', tone: 'error' },
};

/** Whether a status is that of an ended visit, which cannot change any more. */
export function hasEnded(
  status: string | undefined,
): status is Extract<Schemas['VisitStatus'], 'DEPARTED' | 'CANCELLED'> {
  return status === 'DEPARTED' || status === 'CANCELLED';
}

export const TAIL_NUMBER_ERROR =
  'Enter the whole tail number: 2 to 12 letters, digits or hyphens, starting with a letter or digit.';

export const WRONG_ORDER = 'The estimated departure must be after the estimated arrival.';
