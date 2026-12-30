import { describe, expect, it, vi } from 'vitest';

import { readAllPages } from './index';

const SIZE = 2;

/**
 * A list served two items to a page. Each request is answered from the next of `states`, and once
 * they run out, from the last one.
 */
function listOf(...states: string[][]) {
  let requests = 0;
  return vi.fn((number: number) => {
    const list = states[Math.min(requests, states.length - 1)];
    requests += 1;
    return Promise.resolve({
      items: list.slice(number * SIZE, (number + 1) * SIZE).map((code) => ({ code })),
      page: {
        number,
        size: SIZE,
        totalElements: list.length,
        totalPages: Math.ceil(list.length / SIZE),
        sort: ['code,asc'],
      },
    });
  });
}

const read = async (readPage: ReturnType<typeof listOf>) =>
  (await readAllPages(readPage, ({ code }) => code)).map(({ code }) => code);

const pagesRead = (readPage: ReturnType<typeof listOf>) =>
  readPage.mock.calls.map(([page]) => page);

describe('readAllPages', () => {
  it('reads a list of several pages twice, in order, when it holds still', async () => {
    const readPage = listOf(['A', 'B', 'C', 'D', 'E']);

    await expect(read(readPage)).resolves.toEqual(['A', 'B', 'C', 'D', 'E']);
    expect(pagesRead(readPage)).toEqual([0, 1, 2, 0, 1, 2]);
  });

  it.each([[[]], [['A', 'B']]])('reads a list of one page once: %j', async (list) => {
    const readPage = listOf(list);

    await expect(read(readPage)).resolves.toEqual(list);
    expect(pagesRead(readPage)).toEqual([0]);
  });

  it('reads again when an item was removed between two pages, which hides another', async () => {
    // Without A, C moves to the page that was already read.
    const readPage = listOf(['A', 'B', 'C', 'D'], ['B', 'C', 'D']);

    await expect(read(readPage)).resolves.toEqual(['B', 'C', 'D']);
    expect(pagesRead(readPage)).toEqual([0, 1, 0, 1, 0, 1]);
  });

  it('reads again when an item was added between two pages, which doubles another', async () => {
    const readPage = listOf(['B', 'C', 'D'], ['A', 'B', 'C', 'D']);

    await expect(read(readPage)).resolves.toEqual(['A', 'B', 'C', 'D']);
    expect(pagesRead(readPage)).toEqual([0, 1, 0, 1, 0, 1]);
  });

  it('reads again when one item was removed and another added between two pages', async () => {
    // The first read gives A, B, D, E: no item twice and the right total, but C is missing.
    const readPage = listOf(['A', 'B', 'C', 'D'], ['B', 'C', 'D', 'E']);

    await expect(read(readPage)).resolves.toEqual(['B', 'C', 'D', 'E']);
    expect(pagesRead(readPage)).toEqual([0, 1, 0, 1, 0, 1]);
  });

  it('gives the third read without doubles when the list never holds still', async () => {
    const readPage = listOf(
      ['F', 'G', 'H'],
      ['E', 'F', 'G', 'H'],
      ['D', 'E', 'F', 'G'],
      ['C', 'D', 'E', 'F', 'G'],
      ['B', 'C', 'D'],
      ['A', 'B', 'C', 'D'],
    );

    await expect(read(readPage)).resolves.toEqual(['B', 'C', 'D']);
    expect(pagesRead(readPage)).toEqual([0, 1, 0, 1, 0, 1]);
  });

  it('ends each read at the page count it started with when the list keeps growing', async () => {
    // Every request finds the list one page longer than the request before.
    const states = Array.from({ length: 50 }, (_, request) =>
      Array.from({ length: SIZE * (request + 2) }, (_, item) => String(item)),
    );
    const readPage = listOf(...states);

    await read(readPage);

    expect(pagesRead(readPage)).toEqual([0, 1, 0, 1, 2, 3, 0, 1, 2, 3, 4, 5, 6, 7]);
  });

  it('fails as a whole when a later page cannot be read', async () => {
    const readPage = listOf(['A', 'B', 'C']);
    const failure = new Error('The second page failed.');
    readPage.mockImplementation((number) =>
      number === 0 ? listOf(['A', 'B', 'C'])(0) : Promise.reject(failure),
    );

    await expect(read(readPage)).rejects.toBe(failure);
    expect(pagesRead(readPage)).toEqual([0, 1]);
  });
});
