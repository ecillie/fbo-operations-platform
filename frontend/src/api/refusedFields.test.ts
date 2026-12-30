import { describe, expect, it } from 'vitest';

import { ApiFailure, refusedFields } from './index';

const refusal = { kind: 'rule-violation', message: 'The save was refused.' } as const;

describe('refusedFields', () => {
  it('gives every field the server lists, even when the details name one too', () => {
    const failure = new ApiFailure({
      ...refusal,
      fieldErrors: [
        { field: 'code', code: 'REQUIRED', message: 'Enter a code.' },
        { field: 'name', code: 'TOO_LONG', message: 'Shorten the name.' },
      ],
      details: { field: 'notes' },
    });

    expect(refusedFields(failure)).toEqual([
      { field: 'code', message: 'Enter a code.' },
      { field: 'name', message: 'Shorten the name.' },
    ]);
  });

  it('gives the one field the details name when none are listed', () => {
    const failure = new ApiFailure({ ...refusal, details: { field: 'departedAt' } });

    expect(refusedFields(failure)).toEqual([
      { field: 'departedAt', message: 'The save was refused.' },
    ]);
  });

  it.each([
    ['no details', undefined],
    ['details without a field', { capability: 'PARKING_WRITE' }],
  ])('gives only the message for %s', (_, details) => {
    const failure = new ApiFailure({ ...refusal, details });

    // Strict, because toEqual would accept a field that is undefined.
    expect(refusedFields(failure)).toStrictEqual([{ message: 'The save was refused.' }]);
  });
});
