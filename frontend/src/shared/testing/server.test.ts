import createClient from 'openapi-fetch';
import { describe, expect, it } from 'vitest';

import { saveRequest, settingsResponse as settings } from './airportSettings';
import {
  contractHandler,
  networkFailureHandler,
  offContractHandler,
  receivedRequests,
  server,
  verifyRequests,
} from './server';

const PATH = '/api/v1/airport-settings';

// Created when this file is imported and given no fetch, as createApiClient creates its own.
const client = createClient<
  Record<typeof PATH, Record<'get' | 'put', { responses: { 200: never } }>>
>({ baseUrl: window.location.origin });

const save = (body: object) => client.PUT(PATH, { body: body as never });

describe('contractHandler', () => {
  it('answers a client that was created before the test ran, on every call', async () => {
    server.use(contractHandler(PATH, 'get', 200, settings, { 'Retry-After': '3' }));

    for (const result of [await client.GET(PATH), await client.GET(PATH)]) {
      expect(result.response.status).toBe(200);
      expect(result.response.headers.get('Retry-After')).toBe('3');
      expect(result.data).toEqual(settings);
    }
  });

  it('lets a test read the requests received', async () => {
    server.use(contractHandler(PATH, 'put', 200, settings));

    await client.PUT(PATH, { body: saveRequest as never, headers: { 'X-Request-Id': 'one' } });

    const [request, ...others] = receivedRequests();
    expect(others).toEqual([]);
    expect(request.method).toBe('PUT');
    expect(request.url).toBe(`${window.location.origin}${PATH}`);
    expect(request.headers.get('X-Request-Id')).toBe('one');
    expect(JSON.parse(request.body)).toEqual(saveRequest);
    expect(verifyRequests).not.toThrow();
  });

  it('refuses a response that does not match the contract, naming the endpoint', () => {
    expect(() => contractHandler(PATH, 'get', 200, {})).toThrow(
      `The example for get ${PATH} 200 does not match the contract`,
    );
  });

  it('checks an undeclared 422 against the shared error schema', () => {
    expect(() => contractHandler(PATH, 'put', 422, {})).toThrow(
      "body must have required property 'error'",
    );
  });

  it.each([
    ['does not match', { ...saveRequest, icaoCode: 'KS' }, 'body/icaoCode must match'],
    ['lacks a field', { ...saveRequest, reason: undefined }, "required property 'reason'"],
  ])('fails the test when a request body %s', async (_, body, problem) => {
    server.use(contractHandler(PATH, 'put', 200, settings));

    await save(body);

    expect(verifyRequests).toThrow(
      new RegExp(`request body for put ${PATH} does not match.*${problem}`),
    );
  });

  it('fails the test when a required request body is missing', async () => {
    server.use(contractHandler(PATH, 'put', 200, settings));

    await client.PUT(PATH, {});

    expect(verifyRequests).toThrow(`The request body for put ${PATH} is missing`);
  });

  it('matches any value of a path parameter', async () => {
    server.use(offContractHandler('/api/v1/things/{id}', 'get', () => new Response('seven')));

    const response = await fetch('/api/v1/things/7');

    await expect(response.text()).resolves.toBe('seven');
  });
});

describe('the escapes from the contract', () => {
  it('answers off the contract when a test says so, and still checks the request', async () => {
    server.use(offContractHandler(PATH, 'put', () => new Response('{}', { status: 418 })));

    const { response } = await save({});

    expect(response.status).toBe(418);
    expect(verifyRequests).toThrow('does not match the contract');
  });

  it('fails a request as a lost connection does', async () => {
    server.use(networkFailureHandler(PATH, 'get'));

    await expect(client.GET(PATH)).rejects.toThrow(TypeError);
    expect(receivedRequests()).toHaveLength(1);
  });
});

describe('a request without a handler', () => {
  it('fails, and fails the test', async () => {
    await expect(client.GET(PATH)).rejects.toThrow(TypeError);

    expect(verifyRequests).toThrow(`No handler for GET ${window.location.origin}${PATH}`);
  });

  it('includes one that only an earlier test had a handler for', async () => {
    await expect(client.GET(PATH)).rejects.toThrow(TypeError);

    expect(verifyRequests).toThrow('No handler for GET');
  });
});
