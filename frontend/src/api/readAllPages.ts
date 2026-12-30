import type { components } from './generated/v1.d';

type PageMetadata = components['schemas']['PageMetadata'];

const MAX_READS = 3;

/**
 * Every item of a paged list once, in the server's order. `readPage` counts pages from 0. One
 * failed page fails the whole read.
 *
 * An item added or removed between two pages moves the others, so that one can be listed twice or
 * missed. One removed and another added can do that without a doubled item or a changed total, so
 * only a second read shows it. A list of several pages is therefore read whole until two reads in a
 * row give the same keys in the same order, which costs two reads even when it holds still. When
 * it never does, the last read is returned, for the next poll to put right. A list of one page
 * comes from a single request and is read once.
 */
export async function readAllPages<Item>(
  readPage: (page: number) => Promise<{ items: readonly Item[]; page: PageMetadata }>,
  keyOf: (item: Item) => string,
): Promise<Item[]> {
  let previousKeys: string | undefined;
  for (let read = 1; ; read += 1) {
    const pages = await readOnce(readPage);
    const listed = pages.flatMap(({ items }) => items);
    const keys = JSON.stringify(listed.map(keyOf));
    if (pages.length === 1 || keys === previousKeys || read === MAX_READS) {
      return [...new Map(listed.map((item) => [keyOf(item), item])).values()];
    }
    previousKeys = keys;
  }
}

async function readOnce<Item>(
  readPage: (page: number) => Promise<{ items: readonly Item[]; page: PageMetadata }>,
) {
  const pages = [await readPage(0)];
  // The first page sets the count, so that a list that keeps growing cannot prolong the read.
  for (let next = 1; next < pages[0].page.totalPages; next += 1) {
    pages.push(await readPage(next));
  }
  return pages;
}
