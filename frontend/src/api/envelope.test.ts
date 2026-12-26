import { describe, expect, it } from 'vitest';

import { unwrapEnvelope } from './envelope';
import { ApiFailure } from './failure';

const response = new Response(null, { status: 200, headers: { 'X-Request-Id': 'request-1' } });

function thrownBy(run: () => unknown) {
  try {
    run();
  } catch (error) {
    return error;
  }
  return undefined;
}

describe('unwrapEnvelope', () => {
  it.each([{ name: 'Synthetic Field' }, 0, '', false])('returns the data %j', (data) => {
    expect(unwrapEnvelope({ data: { data }, response }, { unsafe: false })).toEqual(data);
  });

  it.each([
    [false, 'unexpected'],
    [true, 'unknown-outcome'],
  ])('fails when unsafe is %s as %s without an envelope', (unsafe, kind) => {
    for (const body of [undefined, null, {} as { data: unknown }, { data: null }]) {
      const failure = thrownBy(() => unwrapEnvelope({ data: body, response }, { unsafe }));

      expect(failure).toBeInstanceOf(ApiFailure);
      expect(failure).toMatchObject({ kind, status: 200, requestId: 'request-1' });
    }
  });
});
