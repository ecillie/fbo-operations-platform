import type { Client } from 'openapi-fetch';
import { describe, expect, it, vi } from 'vitest';

import { contract, stubContractFetch } from '../shared/testing/contract';
import { createApiClientFor, type BrowserPaths } from './client';
import { IDEMPOTENT_OPERATIONS } from './idempotency';
import {
  createApiClient,
  createIdempotentAction,
  type ApiClient,
  type IdempotentAction,
} from './index';

// No contract operation is marked idempotent yet, so these stand in, typed as they would be
// generated.
interface TestPaths {
  '/api/v1/test-commands': {
    post: {
      parameters: { header: { 'Idempotency-Key': string } };
      requestBody: { content: { 'application/json': { note: string } } };
      responses: { 201: { content: { 'application/json': { note: string } } } };
    };
  };
  '/api/v1/test-tasks': {
    post: {
      parameters: { header: { Origin: string; 'Idempotency-Key'?: string } };
      responses: { 204: { content?: never } };
    };
  };
  '/api/v1/test-notes': {
    put: {
      parameters: { header: { 'If-Match': string } };
      responses: { 204: { content?: never } };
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
  const client = createApiClientFor(
    { session, fetch },
    new Set(['POST /api/v1/test-commands']),
  ) as unknown as Client<BrowserPaths<TestPaths>>;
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
  it('adds no key to a save or a logout that passes none', async () => {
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

interface Parameter {
  $ref?: string;
  in?: string;
  name?: string;
}

interface DeclaredContract {
  paths: Record<string, object>;
  components: { parameters?: Record<string, Parameter> };
}

/** The operations of a contract that declare an Idempotency-Key header parameter. */
function markedOperations({ paths, components }: DeclaredContract) {
  const isKey = (parameter: Parameter) => {
    const shared = parameter.$ref?.replace('#/components/parameters/', '');
    const { in: location, name } = (shared && components.parameters?.[shared]) || parameter;
    return location === 'header' && name?.toLowerCase() === 'idempotency-key';
  };
  return Object.entries(paths).flatMap(([path, item]) => {
    const { parameters = [], ...members } = item as { parameters?: Parameter[] };
    return Object.entries(members as Record<string, { parameters?: Parameter[] }>)
      .filter(([, operation]) => [...parameters, ...(operation.parameters ?? [])].some(isKey))
      .map(([method]) => `${method.toUpperCase()} ${path}`);
  });
}

describe('the marked operations', () => {
  it('are the ones the contract declares an Idempotency-Key header on', () => {
    expect([...IDEMPOTENT_OPERATIONS].sort()).toEqual(
      markedOperations(contract as unknown as DeclaredContract).sort(),
    );
  });

  // The contract marks none yet, so the comparison above needs this to mean anything.
  it('are found whether the parameter is inline, shared, or declared on the path', () => {
    const key = { in: 'header', name: 'Idempotency-Key' };
    const shared = { $ref: '#/components/parameters/Key' };

    const found = markedOperations({
      paths: {
        '/inline': { post: { parameters: [key] }, get: {} },
        '/shared': { put: { parameters: [shared] } },
        '/path': { parameters: [shared], post: {} },
      },
      components: { parameters: { Key: key } },
    });

    expect(found).toEqual(['POST /inline', 'PUT /shared', 'POST /path']);
  });
});

describe('a key on an operation not marked idempotent', () => {
  const spellings = ['Idempotency-Key', 'idempotency-key', 'IDEMPOTENCY-KEY'];
  const ways = ['params.header', 'headers'] as const;
  const cases = spellings.flatMap((name) => ways.map((way) => [name, way] as const));

  const withKey = (name: string, way: (typeof ways)[number]) => {
    const header = { [name]: 'key-0123456789abcdef' };
    // The types refuse some of these, and the point here is what happens when they do not.
    return (way === 'headers' ? { headers: header } : { params: { header } }) as Record<
      string,
      unknown
    >;
  };

  it.each(cases)('is never sent, spelled %s in %s', async (name, way) => {
    const fetch = vi.fn<typeof globalThis.fetch>(answer);
    const client = createApiClient({ session, fetch });
    const standIn = client as unknown as Client<BrowserPaths<TestPaths>>;
    const body = {
      icaoCode: 'KSYN',
      name: 'Synthetic Field',
      iataCode: null,
      timezone: 'America/New_York',
      reason: 'Initial setup of the airport.',
    };
    const refused = { name: 'ApiFailure', kind: 'idempotency-key-not-allowed' };

    await expect(
      client.PUT('/api/v1/airport-settings', { body, ...withKey(name, way) }),
    ).rejects.toMatchObject(refused);
    await expect(client.POST('/auth/logout', withKey(name, way))).rejects.toMatchObject(refused);
    await expect(client.GET('/api/v1/airport-settings', withKey(name, way))).rejects.toMatchObject(
      refused,
    );
    // Marked only in the tests that say so.
    await expect(
      standIn.POST('/api/v1/test-commands', {
        body: { note: 'first' },
        ...(withKey(name, way) as { params: { header: { 'Idempotency-Key': string } } }),
      }),
    ).rejects.toMatchObject(refused);
    expect(fetch).not.toHaveBeenCalled();
  });

  it.each(cases)('is sent to a marked operation, spelled %s in %s', async (name, way) => {
    const { fetch, sent } = setUp();
    const client = createApiClientFor({ session, fetch }, new Set(['POST /auth/logout']));

    await client.POST('/auth/logout', withKey(name, way));

    expect(sent('Idempotency-Key')).toEqual(['key-0123456789abcdef']);
  });
});

// Checked by typecheck and never called. An unused ts-expect-error fails it.
export function idempotencyKeyTypes(client: ApiClient, standIn: Client<BrowserPaths<TestPaths>>) {
  const key = { 'Idempotency-Key': 'key-0123456789abcdef' };
  const version = { 'If-Match': '"1"' };
  const body = {
    icaoCode: 'KSYN',
    name: 'Synthetic Field',
    iataCode: null,
    timezone: 'America/New_York',
    reason: 'Initial setup of the airport.',
  };

  return [
    standIn.POST('/api/v1/test-commands', { params: { header: key }, body: { note: 'first' } }),
    standIn.POST('/api/v1/test-tasks', { params: { header: key } }),
    standIn.PUT('/api/v1/test-notes', { params: { header: version } }),
    standIn.PUT('/api/v1/test-notes', {
      // @ts-expect-error -- other header parameters, no key declared
      params: { header: { ...version, ...key } },
    }),
    client.PUT('/api/v1/airport-settings', {
      // @ts-expect-error -- a contract operation with other header parameters
      params: { header: { 'X-Request-Id': 'request-0123456789', ...key } },
      body,
    }),
    client.POST('/auth/logout', {
      // @ts-expect-error -- a contract operation with no header parameters
      params: { header: key },
    }),
    createApiClient({
      session,
      // @ts-expect-error -- only the contract says which operations are marked
      idempotentOperations: new Set(['POST /auth/logout']),
    }),
  ];
}
