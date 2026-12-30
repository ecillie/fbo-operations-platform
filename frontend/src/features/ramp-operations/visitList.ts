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

// The API refuses a page whose first row is past this.
const LAST_PAGE = Math.floor(2147483647 / 25);

/** The page of the list an address names, or the first page when it names none. */
export function pageNumber(value: string | null) {
  const page = /^\d+$/.test(value ?? '') ? Number(value) : 0;
  return page <= LAST_PAGE ? page : 0;
}
