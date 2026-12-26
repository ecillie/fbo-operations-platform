import type { Client } from 'openapi-fetch';
import { describe, expect, it, vi } from 'vitest';

import { stubContractFetch } from '../shared/testing/contract';
import { createApiClient, createIdempotentAction, type IdempotentAction } from './index';

// No contract operation is marked idempotent yet, so this one stands in, typed as a marked one
// would be generated.
interface TestPaths {
  '/api/v1/test-commands': {
    post: {
      parameters: { header: { 'Idempotency-Key': string } };
      requestBody: { content: { 'application/json': { note: string } } };
      responses: { 201: { content: { 'application/json': { note: string } } } };
    };
  };
}

// The key rule of docs/api-contract.md.
const keyPattern = /^[A-Za-z0-9._:-]{16,128}$/;

const session = { getCsrfToken: () => 'csrf-token', onUnauthorized: vi.fn() };

const answer = () => Promise.resolve(Response.json({ note: 'done' }, { status: 201 }));
const lose = () => Promise.reject(new TypeError('Failed to fetch'));

function setUp() {
  const fetch = vi.fn<typeof globalThis.fetch>(answer);
  const client = createApiClient({ session, fetch }) as unknown as Client<TestPaths>;
  const send = (action: IdempotentAction<{ note: string }>) =>
    client.POST('/api/v1/test-commands', {
      params: { header: action.header },
      body: action.variables,
    });
  const sent = (header: string) =>
    fetch.mock.calls.map(([input]) => (input as Request).headers.get(header));
  return { fetch, send, sent };
}

describe('createIdempotentAction', () => {
  it('sends a key that meets the documented length and characters', async () => {
    const { send, sent } = setUp();

    await send(createIdempotentAction({ note: 'first' }));

    expect(sent('Idempotency-Key')).toEqual([expect.stringMatching(keyPattern)]);
  });

  it('sends the original key with a new request ID on an explicit retry', async () => {
    const { fetch, send, sent } = setUp();
    fetch.mockImplementationOnce(lose);
    const action = createIdempotentAction({ note: 'first' });

    await expect(send(action)).rejects.toMatchObject({ kind: 'unknown-outcome' });
    expect(fetch).toHaveBeenCalledOnce();
    await send(action);

    const [firstKey, retryKey] = sent('Idempotency-Key');
    expect(retryKey).toBe(firstKey);
    expect(new Set(sent('X-Request-Id')).size).toBe(2);
  });

  it('gives a new user action a new key, even for the same input', async () => {
    const { send, sent } = setUp();
    const input = { note: 'first' };

    await send(createIdempotentAction(input));
    await send(createIdempotentAction(input));

    expect(new Set(sent('Idempotency-Key')).size).toBe(2);
  });
});

describe('an operation not marked idempotent', () => {
  it('sends no key', async () => {
    const save = stubContractFetch('/api/v1/airport-settings', 'put', 200, {
      data: {
        icaoCode: 'KSYN',
        name: 'Synthetic Field',
        iataCode: null,
        timezone: 'America/New_York',
        createdAt: '2026-08-09T14:03:27.125Z',
        updatedAt: '2026-08-09T14:03:27.125Z',
      },
      meta: {
        requestId: '0198a6c1-2f31-7b0e-8a44-0242ac120002',
        timestamp: '2026-08-09T14:18:02.511Z',
      },
    });
    const logout = stubContractFetch('/auth/logout', 'post', 204);

    await createApiClient({ session, fetch: save }).PUT('/api/v1/airport-settings', {
      body: {
        icaoCode: 'KSYN',
        name: 'Synthetic Field',
        iataCode: null,
        timezone: 'America/New_York',
        reason: 'Initial setup of the airport.',
      },
    });
    await createApiClient({ session, fetch: logout }).POST('/auth/logout');

    for (const [input] of [...save.mock.calls, ...logout.mock.calls]) {
      expect((input as Request).headers.has('Idempotency-Key')).toBe(false);
    }
    expect(save).toHaveBeenCalledOnce();
    expect(logout).toHaveBeenCalledOnce();
  });
});
