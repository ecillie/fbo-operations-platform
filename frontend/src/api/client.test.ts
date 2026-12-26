import { describe, expect, it, vi } from 'vitest';

import { contract, stubContractFetch } from '../shared/testing/contract';
import { ApiFailure, createApiClient, type SessionProvider } from './index';

const csrfToken = '0123456789abcdef'.repeat(4);
const meta = {
  requestId: '0198a6c1-2f31-7b0e-8a44-0242ac120002',
  timestamp: '2026-08-09T14:18:02.511Z',
};
const settings = {
  data: {
    icaoCode: 'KSYN',
    name: 'Synthetic Field',
    iataCode: null,
    timezone: 'America/New_York',
    createdAt: '2026-08-09T14:03:27.125Z',
    updatedAt: '2026-08-09T14:03:27.125Z',
  },
  meta,
};
const update = {
  icaoCode: 'KSYN',
  name: 'Synthetic Field',
  iataCode: null,
  timezone: 'America/New_York',
  reason: 'Initial setup of the airport.',
};
const requestIdPattern = new RegExp(
  (contract as unknown as { components: { schemas: { RequestIdentifier: { pattern: string } } } })
    .components.schemas.RequestIdentifier.pattern,
);

function clientFor(
  fetch: ReturnType<typeof stubContractFetch>,
  token: string | undefined = csrfToken,
) {
  const session = {
    getCsrfToken: vi.fn<SessionProvider['getCsrfToken']>(() => token),
    onUnauthorized: vi.fn<SessionProvider['onUnauthorized']>(),
  };
  return { client: createApiClient({ session, fetch }), session };
}

const sentRequests = (fetch: ReturnType<typeof stubContractFetch>) =>
  fetch.mock.calls.map(([input]) => input as Request);

const stubRead = () => stubContractFetch('/api/v1/airport-settings', 'get', 200, settings);
const stubSave = () => stubContractFetch('/api/v1/airport-settings', 'put', 200, settings);

describe('createApiClient', () => {
  it('sends same-origin credentials and a fresh request ID on every request', async () => {
    const fetch = stubRead();
    const { client } = clientFor(fetch);

    const { data } = await client.GET('/api/v1/airport-settings');
    await client.GET('/api/v1/airport-settings');

    expect(data).toEqual(settings);
    const requests = sentRequests(fetch);
    for (const request of requests) {
      expect(request.url).toBe(`${window.location.origin}/api/v1/airport-settings`);
      expect(request.credentials).toBe('same-origin');
      expect(request.headers.get('X-Request-Id')).toMatch(requestIdPattern);
    }
    const ids = requests.map((request) => request.headers.get('X-Request-Id'));
    expect(new Set(ids).size).toBe(2);
  });

  it('leaves the CSRF header off a safe request', async () => {
    const fetch = stubRead();
    const { client } = clientFor(fetch);

    await client.GET('/api/v1/airport-settings');

    expect(sentRequests(fetch)[0]?.headers.has('X-CSRF-Token')).toBe(false);
  });

  it("puts the provider's CSRF token on unsafe requests", async () => {
    const save = stubSave();
    const logout = stubContractFetch('/auth/logout', 'post', 204);

    await clientFor(save).client.PUT('/api/v1/airport-settings', { body: update });
    await clientFor(logout).client.POST('/auth/logout');

    for (const request of [...sentRequests(save), ...sentRequests(logout)]) {
      expect(request.headers.get('X-CSRF-Token')).toBe(csrfToken);
      expect(request.headers.get('X-Request-Id')).toMatch(requestIdPattern);
      expect(request.credentials).toBe('same-origin');
    }
  });

  it.each([undefined, ''])('sends nothing unsafe when the token is %j', async (token) => {
    const fetch = stubSave();
    const session = { getCsrfToken: () => token, onUnauthorized: vi.fn() };
    const client = createApiClient({ session, fetch });

    const failure = await client
      .PUT('/api/v1/airport-settings', { body: update })
      .catch((error: unknown) => error);

    expect(failure).toBeInstanceOf(ApiFailure);
    expect(failure).toMatchObject({ kind: 'csrf-token-missing', status: undefined });
    expect(fetch).not.toHaveBeenCalled();
  });

  const refusal = (status: number, code: string) => ({
    error: { status, code, message: `Refused with ${code}.`, retryable: false, ...meta },
  });

  it('reports a 401 to the provider and still throws the failure', async () => {
    const fetch = stubContractFetch(
      '/api/v1/airport-settings',
      'get',
      401,
      refusal(401, 'AUTHENTICATION_REQUIRED'),
    );
    const { client, session } = clientFor(fetch);

    await expect(client.GET('/api/v1/airport-settings')).rejects.toMatchObject({
      name: 'ApiFailure',
      kind: 'unauthenticated',
      code: 'AUTHENTICATION_REQUIRED',
    });
    expect(session.onUnauthorized).toHaveBeenCalledOnce();
  });

  it('throws other refusals without reporting them as a lost session', async () => {
    const fetch = stubContractFetch(
      '/api/v1/airport-settings',
      'get',
      403,
      refusal(403, 'CAPABILITY_REQUIRED'),
    );
    const { client, session } = clientFor(fetch);

    await expect(client.GET('/api/v1/airport-settings')).rejects.toBeInstanceOf(ApiFailure);
    expect(session.onUnauthorized).not.toHaveBeenCalled();
  });
});
