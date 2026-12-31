// The API refuses a page whose first row is past 2147483647. Every list that reads its page from
// the address has 25 rows a page.
const LAST_PAGE = Math.floor(2147483647 / 25);

/** The page of the list an address names, or the first page when it names none. */
export function pageNumber(value: string | null) {
  const page = /^\d+$/.test(value ?? '') ? Number(value) : 0;
  return page <= LAST_PAGE ? page : 0;
}
