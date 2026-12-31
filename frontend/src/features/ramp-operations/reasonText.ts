import { SAVEABLE } from '../../shared';

// The server counts characters as code points, hence the u flag.
const REASON_FITS = /^[\s\S]{0,500}$/u;

/** What stops a trimmed reason from being saved, if anything does. An empty reason passes. */
export function reasonProblem(reason: string): string | undefined {
  if (!SAVEABLE.test(reason)) {
    return 'The reason holds a character that cannot be saved.';
  }
  return REASON_FITS.test(reason) ? undefined : 'The reason must be 500 characters or fewer.';
}
