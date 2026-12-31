import { parseTailNumber } from './tailNumber';

/**
 * The address with these filters, on the first page. An empty filter is left out, and a tail number
 * that is not one stays as typed.
 */
export function withFilters(
  address: URLSearchParams,
  filters: { tailNumber: string; [name: string]: string },
) {
  const next = new URLSearchParams(address);
  for (const [name, typed] of Object.entries(filters)) {
    const value = typed.trim();
    if (value === '') {
      next.delete(name);
    } else if (name === 'tailNumber') {
      const tail = parseTailNumber(value);
      next.set(name, tail.valid ? tail.value : value);
    } else {
      next.set(name, value);
    }
  }
  next.delete('page');
  return next;
}

/** The address with this page of the list. */
export function withPage(address: URLSearchParams, page: number) {
  const next = new URLSearchParams(address);
  next.set('page', String(page));
  return next;
}
