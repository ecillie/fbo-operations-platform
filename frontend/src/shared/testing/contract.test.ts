import { describe, expect, it } from 'vitest';

import { settingsResponse as settings } from './airportSettings';
import { contract, stubContractFetch } from './contract';

const stubRead = (status: number, body?: unknown) =>
  stubContractFetch('/api/v1/airport-settings', 'get', status, body);

describe('stubContractFetch', () => {
  it('loads the contract file', () => {
    expect(contract.openapi).toBe('3.0.3');
    expect(contract.paths).toHaveProperty(['/api/v1/airport-settings', 'get']);
  });

  it('serves an example that matches the contract, on every call', async () => {
    const fetch = stubRead(200, settings);

    for (const response of [await fetch('/'), await fetch('/')]) {
      expect(response.status).toBe(200);
      expect(response.headers.get('Content-Type')).toBe('application/json');
      await expect(response.json()).resolves.toEqual(settings);
    }
  });

  it('checks an error example against a shared response', async () => {
    const error = {
      status: 401,
      code: 'AUTHENTICATION_REQUIRED',
      message: 'Sign in to continue.',
      requestId: settings.meta.requestId,
      timestamp: settings.meta.timestamp,
      retryable: false,
    };

    const response = await stubRead(401, { error })('/');

    expect(response.status).toBe(401);
    expect(() => stubRead(401, { error: { ...error, retryable: undefined } })).toThrow(
      "body/error must have required property 'retryable'",
    );
  });

  it('serves a response without a body', async () => {
    const response = await stubContractFetch('/auth/logout', 'post', 204)('/');

    expect(response.status).toBe(204);
    expect(response.body).toBeNull();
  });

  it('names a missing required field', () => {
    const data = { ...settings.data, name: undefined };

    expect(() => stubRead(200, { ...settings, data })).toThrow(
      "body/data must have required property 'name'",
    );
  });

  it('names a field whose value breaks its pattern', () => {
    const data = { ...settings.data, icaoCode: 'ksyn' };

    expect(() => stubRead(200, { ...settings, data })).toThrow('body/data/icaoCode must match');
  });

  it('refuses a status the contract does not declare', () => {
    expect(() => stubRead(418, {})).toThrow('declares no 418 response');
  });

  it.each([422, 429])('checks an undeclared %i against the shared error schema', async (status) => {
    const error = {
      status,
      code: 'REFUSED_REQUEST',
      message: 'The request was refused.',
      requestId: settings.meta.requestId,
      timestamp: settings.meta.timestamp,
      retryable: false,
    };

    const response = await stubRead(status, { error })('/');

    expect(response.status).toBe(status);
    expect(() => stubRead(status, {})).toThrow("body must have required property 'error'");
  });

  it('adds the headers it is given', async () => {
    const fetch = stubContractFetch('/auth/logout', 'post', 204, undefined, { 'Retry-After': '3' });

    expect((await fetch('/')).headers.get('Retry-After')).toBe('3');
  });

  it('refuses a body where the contract declares none', () => {
    expect(() => stubContractFetch('/auth/logout', 'post', 204, {})).toThrow('has a body');
  });
});
