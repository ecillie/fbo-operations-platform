import { describe, expect, it } from 'vitest';

import { saveRequest } from '../shared/testing/airportSettings';
import { contractHandler, server } from '../shared/testing/server';
import { ApiFailure, apiFailureFromResponse } from './failure';

const requestId = '0198a6c1-2f31-7b0e-8a44-0242ac120002';

const error = (status: number, code: string, retryable = false) => ({
  status,
  code,
  message: `Refused with ${code}.`,
  requestId,
  timestamp: '2026-08-09T14:18:02.511Z',
  retryable,
});

async function failureFor(
  method: 'get' | 'put',
  status: number,
  body: object,
  headers?: Record<string, string>,
) {
  server.use(contractHandler('/api/v1/airport-settings', method, status, body, headers));
  const response = await fetch(
    `${window.location.origin}/api/v1/airport-settings`,
    method === 'put' ? { method: 'PUT', body: JSON.stringify(saveRequest) } : undefined,
  );
  return apiFailureFromResponse(response, { unsafe: false });
}

describe('apiFailureFromResponse', () => {
  it.each([
    ['get', 401, 'unauthenticated', 'AUTHENTICATION_REQUIRED', false],
    ['get', 403, 'forbidden', 'CAPABILITY_REQUIRED', false],
    ['get', 404, 'not-found', 'AIRPORT_NOT_CONFIGURED', false],
    ['put', 409, 'conflict', 'CONCURRENT_MODIFICATION', true],
    ['put', 422, 'rule-violation', 'TRANSITION_NOT_ALLOWED', false],
    ['get', 429, 'rate-limited', 'RATE_LIMITED', true],
    ['get', 500, 'server-error', 'INTERNAL_ERROR', false],
    ['get', 503, 'unavailable', 'DATABASE_UNAVAILABLE', true],
    ['put', 415, 'unexpected', 'UNSUPPORTED_MEDIA_TYPE', false],
  ] as const)('turns %s %i into %s', async (method, status, kind, code, retryable) => {
    const failure = await failureFor(method, status, { error: error(status, code, retryable) });

    expect(failure).toBeInstanceOf(ApiFailure);
    expect(failure).toBeInstanceOf(Error);
    expect(failure).toMatchObject({
      kind,
      status,
      code,
      requestId,
      retryable,
      message: `Refused with ${code}.`,
      fieldErrors: [],
    });
    expect(failure.retryAfterSeconds).toBeUndefined();
  });

  it('keeps the field errors and details', async () => {
    const fieldErrors = [{ field: 'name', code: 'REQUIRED', message: 'Enter a name.' }];
    const details = { capability: 'ADMINISTRATION_WRITE' };

    const failure = await failureFor('put', 400, {
      error: { ...error(400, 'REQUEST_VALIDATION_FAILED'), fieldErrors, details },
    });

    expect(failure).toMatchObject({ kind: 'invalid-request', fieldErrors, details });
  });

  it('reads the retry-after delay', async () => {
    const failure = await failureFor(
      'put',
      409,
      { error: error(409, 'CONCURRENT_MODIFICATION', true) },
      { 'Retry-After': '7' },
    );

    expect(failure.retryAfterSeconds).toBe(7);
  });

  it.each([
    ['an empty body', null],
    ['text that is not JSON', '<html>Bad gateway</html>'],
    ['JSON without an error', '{"message":"no"}'],
    ['an error missing its fields', '{"error":{"code":"HALF_AN_ENVELOPE"}}'],
  ])('still types the failure for %s', async (_name, body) => {
    const response = new Response(body, {
      status: 503,
      headers: { 'X-Request-Id': requestId, 'Retry-After': 'Wed, 21 Oct 2026 07:28:00 GMT' },
    });

    const failure = await apiFailureFromResponse(response, { unsafe: false });

    expect(failure).toBeInstanceOf(ApiFailure);
    expect(failure).toMatchObject({
      kind: 'unavailable',
      status: 503,
      requestId,
      retryable: false,
      message: 'The request failed with status 503',
      fieldErrors: [],
    });
    expect(failure.code).toBeUndefined();
    expect(failure.retryAfterSeconds).toBeUndefined();
  });
});

describe('apiFailureFromResponse for an unsafe request', () => {
  const failureOf = (status: number, body: object | null) =>
    apiFailureFromResponse(new Response(body && JSON.stringify(body), { status }), {
      unsafe: true,
    });

  it.each([500, 502, 503, 504])('leaves the outcome of a bare %i unknown', async (status) => {
    await expect(failureOf(status, null)).resolves.toMatchObject({
      kind: 'unknown-outcome',
      status,
    });
  });

  it.each([
    [500, false, 'server-error'],
    [503, false, 'unavailable'],
    [503, true, 'unknown-outcome'],
    [409, true, 'conflict'],
    [422, false, 'rule-violation'],
    [501, true, 'unexpected'],
  ])('reads a %i marked retryable %s as %s', async (status, retryable, kind) => {
    const body = { error: error(status, 'ANY_CODE', retryable) };

    await expect(failureOf(status, body)).resolves.toMatchObject({ kind, retryable });
  });
});
