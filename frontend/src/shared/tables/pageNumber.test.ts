import { describe, expect, it } from 'vitest';

import { pageNumber } from '../index';

describe('pageNumber', () => {
  it.each([
    ['0', 0],
    ['3', 3],
    ['85899345', 85899345],
  ])('reads page "%s"', (value, page) => {
    expect(pageNumber(value)).toBe(page);
  });

  it.each([null, '', 'abc', '1.5', '-1', '85899346'])('gives the first page for %j', (value) => {
    expect(pageNumber(value)).toBe(0);
  });
});
