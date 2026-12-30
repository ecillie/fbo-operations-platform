import type { components } from './generated/v1.d';

type PageMetadata = components['schemas']['PageMetadata'];

const MAX_READS = 3;

/**
 * Every item of a paged list once, in the server's order. `readPage` counts pages from 0. One
 * failed page fails the whole read.
 *
 * An item added or removed between two pages moves the others, so that one can be listed twice or
 * missed. The list is then read again from its first page. When it changes during every read, the
 * last one is returned as it is, for the next poll to put right.
 */
export async function readAllPages<Item>(
  readPage: (page: number) => Promise<{ items: readonly Item[]; page: PageMetadata }>,
  keyOf: (item: Item) => string,
): Promise<Item[]> {
  for (let read = 1; ; read += 1) {
    const { items, changed } = await readOnce(readPage, keyOf);
    if (!changed || read === MAX_READS) {
      return items;
    }
  }
}

async function readOnce<Item>(
  readPage: (page: number) => Promise<{ items: readonly Item[]; page: PageMetadata }>,
  keyOf: (item: Item) => string,
) {
  const pages = [await readPage(0)];
  // The first page sets the count, so that a list that keeps growing cannot prolong the read.
  for (let next = 1; next < pages[0].page.totalPages; next += 1) {
    pages.push(await readPage(next));
  }

  const listed = pages.flatMap(({ items }) => items);
  const byKey = new Map(listed.map((item) => [keyOf(item), item]));
  return {
    items: [...byKey.values()],
    changed:
      byKey.size !== listed.length ||
      pages.some(({ page }) => page.totalElements !== listed.length),
  };
}
