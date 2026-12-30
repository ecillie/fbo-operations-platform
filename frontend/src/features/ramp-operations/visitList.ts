import type { Schemas } from '../../api';
import type { StatusTone } from '../../shared';

export const STATUSES: Record<Schemas['VisitStatus'], { label: string; tone: StatusTone }> = {
  EXPECTED: { label: 'Expected', tone: 'neutral' },
  INBOUND: { label: 'Inbound', tone: 'info' },
  ON_RAMP: { label: 'On ramp', tone: 'success' },
  DEPARTED: { label: 'Departed', tone: 'neutral' },
  CANCELLED: { label: 'Cancelled', tone: 'error' },
};

export const TAIL_NUMBER_ERROR =
  'Enter the whole tail number: 2 to 12 letters, digits or hyphens, starting with a letter or digit.';
