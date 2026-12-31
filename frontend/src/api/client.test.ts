import { afterEach, describe, expect, it, vi } from 'vitest';

import {
  saveRequest as update,
  settingsResponse as settings,
} from '../shared/testing/airportSettings';
import { contract } from '../shared/testing/contract';
import {
  contractHandler,
  networkFailureHandler,
  offContractHandler,
  server,
  type OffContractAnswer,
} from '../shared/testing/server';
import { ApiFailure, createApiClient, type ApiClient, type SessionProvider } from './index';

const csrfToken = '0123456789abcdef'.repeat(4);
const { meta } = settings;
const requestIdPattern = new RegExp(
  (contract as unknown as { components: { schemas: { RequestIdentifier: { pattern: string } } } })
    .components.schemas.RequestIdentifier.pattern,
);

function clientFor(
  fetch: ReturnType<typeof vi.fn<typeof globalThis.fetch>>,
  token: string | undefined = csrfToken,
  timeoutMs?: number,
) {
  const session = {
    getCsrfToken: vi.fn<SessionProvider['getCsrfToken']>(() => token),
    onRefused: vi.fn<SessionProvider['onRefused']>(),
  };
  return { client: createApiClient({ session, fetch, timeoutMs }), session };
}

// The real fetch, which MSW answers, with the client's calls to it on record.
const spyFetch = () => vi.fn<typeof globalThis.fetch>((input, init) => fetch(input, init));

function contractFetch(...example: Parameters<typeof contractHandler>) {
  server.use(contractHandler(...example));
  return spyFetch();
}

const sentRequests = (fetch: ReturnType<typeof spyFetch>) =>
  fetch.mock.calls.map(([input]) => input as Request);

const stubRead = () => contractFetch('/api/v1/airport-settings', 'get', 200, settings);
const stubSave = () => contractFetch('/api/v1/airport-settings', 'put', 200, settings);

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
    const logout = contractFetch('/auth/logout', 'post', 204);

    await clientFor(save).client.PUT('/api/v1/airport-settings', { body: update });
    await clientFor(logout).client.POST('/auth/logout', { redirect: 'follow' });

    for (const request of [...sentRequests(save), ...sentRequests(logout)]) {
      expect(request.headers.get('X-CSRF-Token')).toBe(csrfToken);
      expect(request.headers.get('X-Request-Id')).toMatch(requestIdPattern);
      expect(request.credentials).toBe('same-origin');
      expect(request.redirect).toBe('error');
    }
  });

  it('sends no write to another origin', async () => {
    const fetch = stubSave();
    const { client } = clientFor(fetch);

    const failure = await client
      .PUT('/api/v1/airport-settings', { body: update, baseUrl: 'https://other.example' })
      .catch((error: unknown) => error);

    expect(failure).toBeInstanceOf(ApiFailure);
    expect(failure).toMatchObject({ kind: 'foreign-origin', status: undefined });
    expect(fetch).not.toHaveBeenCalled();
  });

  it.each([undefined, ''])('sends nothing unsafe when the token is %j', async (token) => {
    const fetch = stubSave();
    const session = { getCsrfToken: () => token, onRefused: vi.fn() };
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

  it.each([
    [401, 'AUTHENTICATION_REQUIRED', 'unauthenticated'],
    [403, 'CAPABILITY_REQUIRED', 'forbidden'],
  ] as const)(
    'reports a %i to the provider and throws the same failure',
    async (status, code, kind) => {
      const fetch = contractFetch('/api/v1/airport-settings', 'get', status, refusal(status, code));
      const { client, session } = clientFor(fetch);

      const failure = await client.GET('/api/v1/airport-settings').catch((error: unknown) => error);

      expect(failure).toBeInstanceOf(ApiFailure);
      expect(failure).toMatchObject({ kind, status, code });
      expect(session.onRefused).toHaveBeenCalledExactlyOnceWith(
        failure,
        '/api/v1/airport-settings',
        undefined,
      );
    },
  );

  it('reports a refusal with the sender at the time of sending', async () => {
    const fetch = contractFetch(
      '/api/v1/airport-settings',
      'put',
      403,
      refusal(403, 'CSRF_TOKEN_INVALID'),
    );
    let sender = '7';
    const onRefused = vi.fn<SessionProvider['onRefused']>();
    const client = createApiClient({
      session: { getCsrfToken: () => csrfToken, getSender: () => sender, onRefused },
      fetch: (input, init) => {
        sender = '8';
        return fetch(input, init);
      },
    });

    const failure = await client
      .PUT('/api/v1/airport-settings', { body: update })
      .catch((error: unknown) => error);

    expect(onRefused).toHaveBeenCalledExactlyOnceWith(failure, '/api/v1/airport-settings', '7');
  });

  it('throws other failures without reporting them as a refusal', async () => {
    const fetch = contractFetch(
      '/api/v1/airport-settings',
      'get',
      404,
      refusal(404, 'RESOURCE_NOT_FOUND'),
    );
    const { client, session } = clientFor(fetch);

    await expect(client.GET('/api/v1/airport-settings')).rejects.toBeInstanceOf(ApiFailure);
    expect(session.onRefused).not.toHaveBeenCalled();
  });
});

// Reads and saves of the settings both get `answer`.
function offContractFetch(answer: OffContractAnswer) {
  server.use(
    offContractHandler('/api/v1/airport-settings', 'get', answer),
    offContractHandler('/api/v1/airport-settings', 'put', answer),
  );
  return spyFetch();
}

const hangingFetch = () => offContractFetch(() => new Promise<Response>(() => {}));

const answeringFetch = (status: number, body: BodyInit | null) =>
  offContractFetch(() => new Response(body, { status }));

// Headers arrive, then the body fails the way `breakOff` says.
const brokenBodyFetch = (breakOff: (signal: AbortSignal, fail: () => void) => void) =>
  offContractFetch((request) => {
    const stream = new ReadableStream({
      start(controller) {
        breakOff(request.signal, () => controller.error(new TypeError('terminated')));
      },
    });
    // With a length, the closed connection reads as a body cut short. Without one, undici takes the
    // close for the end of the body and fails an assertion of its own on an aborted request.
    return new Response(stream, { status: 200, headers: { 'Content-Length': '100' } });
  });

describe('requests with no usable answer', () => {
  afterEach(() => {
    vi.useRealTimers();
  });

  const read = (client: ApiClient, signal?: AbortSignal) =>
    client.GET('/api/v1/airport-settings', { signal }).catch((error: unknown) => error);
  const save = (client: ApiClient, signal?: AbortSignal) =>
    client
      .PUT('/api/v1/airport-settings', { body: update, signal })
      .catch((error: unknown) => error);

  const unsafeAndSafe = [
    ['a read', read, 'network', 'timeout', 'unexpected'],
    ['a write', save, 'unknown-outcome', 'unknown-outcome', 'unknown-outcome'],
  ] as const;

  describe.each(unsafeAndSafe)('for %s', (_name, send, lost, late, garbled) => {
    it.each([
      ['the default of 30 seconds', undefined, 30_000],
      ['a shorter limit', 5_000, 5_000],
      ['a longer limit', 90_000, 90_000],
    ])('is aborted after %s', async (_limit, timeoutMs, expected) => {
      vi.useFakeTimers();
      const fetch = hangingFetch();
      const settled = vi.fn();

      const result = send(clientFor(fetch, csrfToken, timeoutMs).client);
      void result.then(settled);
      await vi.advanceTimersByTimeAsync(expected - 1);
      expect(settled).not.toHaveBeenCalled();
      await vi.advanceTimersByTimeAsync(1);

      const failure = await result;
      expect(failure).toBeInstanceOf(ApiFailure);
      expect(failure).toMatchObject({ kind: late, status: undefined });
      expect(sentRequests(fetch)[0]?.signal.aborted).toBe(true);
      expect(vi.getTimerCount()).toBe(0);
    });

    it('reports a lost connection', async () => {
      server.use(
        networkFailureHandler('/api/v1/airport-settings', 'get'),
        networkFailureHandler('/api/v1/airport-settings', 'put'),
      );
      const fetch = spyFetch();

      const failure = await send(clientFor(fetch).client);

      expect(failure).toBeInstanceOf(ApiFailure);
      expect(failure).toMatchObject({
        kind: lost,
        requestId: sentRequests(fetch)[0]?.headers.get('X-Request-Id'),
      });
    });

    it('reports a connection lost in the middle of the body', async () => {
      const fetch = brokenBodyFetch((_signal, fail) => {
        fail();
      });

      await expect(send(clientFor(fetch).client)).resolves.toMatchObject({ kind: lost });
    });

    it('applies the time limit to the body', async () => {
      const fetch = brokenBodyFetch((signal, fail) => {
        signal.addEventListener('abort', fail);
      });

      await expect(send(clientFor(fetch, csrfToken, 10).client)).resolves.toMatchObject({
        kind: late,
      });
    });

    it.each([
      ['text that is not JSON', '<html>Sign in</html>'],
      ['cut-off JSON', '{"data":'],
      ['an empty body', null],
    ])('reports a success carrying %s', async (_body, body) => {
      const failure = await send(clientFor(answeringFetch(200, body)).client);

      expect(failure).toBeInstanceOf(ApiFailure);
      expect(failure).toMatchObject({ kind: garbled });
    });
  });

  it.each([500, 502, 503, 504])(
    'reports a %i with no readable envelope on a write as unknown',
    async (status) => {
      const fetch = answeringFetch(status, '<html>Bad gateway</html>');

      await expect(save(clientFor(fetch).client)).resolves.toMatchObject({
        kind: 'unknown-outcome',
        status,
      });
    },
  );

  const envelope = (status: number, code: string, retryable: boolean) => ({
    error: { status, code, message: `Refused with ${code}.`, retryable, ...meta },
  });

  it.each([
    [500, 'INTERNAL_ERROR', false, 'server-error'],
    [503, 'DATABASE_UNAVAILABLE', true, 'unknown-outcome'],
    [409, 'CONCURRENT_MODIFICATION', true, 'conflict'],
    [422, 'TRANSITION_NOT_ALLOWED', false, 'rule-violation'],
  ])('reports a write answered %i %s, retryable %s, as %s', async (status, code, retry, kind) => {
    const fetch = contractFetch(
      '/api/v1/airport-settings',
      'put',
      status,
      envelope(status, code, retry),
    );

    await expect(save(clientFor(fetch).client)).resolves.toMatchObject({
      kind,
      status,
      code,
      retryable: retry,
    });
  });

  it('keeps the status kind for a server error on a read', async () => {
    const fetch = answeringFetch(503, null);

    await expect(read(clientFor(fetch).client)).resolves.toMatchObject({ kind: 'unavailable' });
  });

  it.each([
    ['shorter', 5_000],
    ['longer', 90_000],
  ])('gives one request a %s limit and leaves the others alone', async (_limit, own) => {
    vi.useFakeTimers();
    const clientWide = 10_000;
    const { client } = clientFor(hangingFetch(), csrfToken, clientWide);
    const ownSettled = vi.fn();
    const otherSettled = vi.fn();
    const limits = [
      [own, ownSettled],
      [clientWide, otherSettled],
    ] as const;

    void client.PUT('/api/v1/airport-settings', { body: update, timeoutMs: own }).catch(ownSettled);
    void client.GET('/api/v1/airport-settings').catch(otherSettled);

    let elapsed = 0;
    for (const [limit, settled] of [...limits].sort(([a], [b]) => a - b)) {
      await vi.advanceTimersByTimeAsync(limit - 1 - elapsed);
      expect(settled).not.toHaveBeenCalled();
      await vi.advanceTimersByTimeAsync(1);
      expect(settled).toHaveBeenCalledOnce();
      elapsed = limit;
    }
    expect(ownSettled).toHaveBeenCalledWith(expect.objectContaining({ kind: 'unknown-outcome' }));
    expect(otherSettled).toHaveBeenCalledWith(expect.objectContaining({ kind: 'timeout' }));
  });

  const unusableLimits = [0, -1, 0.5, Number.NaN, Number.POSITIVE_INFINITY, 2_147_483_648];
  const refused = {
    kind: 'invalid-time-limit',
    message: expect.stringContaining('timeoutMs') as unknown,
  };

  it.each(unusableLimits)('sends nothing when the client is given %d ms', async (timeoutMs) => {
    const fetch = stubRead();

    const failure = await read(clientFor(fetch, csrfToken, timeoutMs).client);

    expect(failure).toBeInstanceOf(ApiFailure);
    expect(failure).toMatchObject(refused);
    expect(fetch).not.toHaveBeenCalled();
  });

  it.each(unusableLimits)('sends nothing when one request is given %d ms', async (timeoutMs) => {
    const fetch = stubSave();

    const failure = await clientFor(fetch)
      .client.PUT('/api/v1/airport-settings', { body: update, timeoutMs })
      .catch((error: unknown) => error);

    expect(failure).toBeInstanceOf(ApiFailure);
    expect(failure).toMatchObject(refused);
    expect(fetch).not.toHaveBeenCalled();
  });

  it.each([1, 2_147_483_647])('accepts %d ms', async (timeoutMs) => {
    vi.useFakeTimers();
    const fetch = stubRead();

    const { data } = await clientFor(fetch, csrfToken, timeoutMs).client.GET(
      '/api/v1/airport-settings',
    );

    expect(data).toEqual(settings);
  });

  it('accepts only a number as the time limit of one request', () => {
    const { client } = clientFor(stubRead());

    // Never called: the type check is the assertion.
    const misTyped = () =>
      // @ts-expect-error -- the limit is a number of milliseconds
      client.GET('/api/v1/airport-settings', { timeoutMs: '90s' });

    expect(misTyped).toBeTypeOf('function');
  });

  it("passes a caller's abort of a read through unchanged", async () => {
    const caller = new AbortController();
    const fetch = hangingFetch();

    const result = read(clientFor(fetch).client, caller.signal);
    await vi.waitFor(() => expect(fetch).toHaveBeenCalled());
    caller.abort();

    const error = await result;
    expect(error).not.toBeInstanceOf(ApiFailure);
    expect(error).toMatchObject({ name: 'AbortError' });
  });

  it('reports a write aborted after it was sent as unknown', async () => {
    const caller = new AbortController();
    const fetch = hangingFetch();

    const result = save(clientFor(fetch).client, caller.signal);
    await vi.waitFor(() => expect(fetch).toHaveBeenCalled());
    caller.abort();

    await expect(result).resolves.toMatchObject({ kind: 'unknown-outcome' });
  });

  it('sends nothing for a write aborted beforehand, and does not call it unknown', async () => {
    const fetch = hangingFetch();

    const error = await save(clientFor(fetch).client, AbortSignal.abort());

    expect(error).toMatchObject({ name: 'AbortError' });
    expect(fetch).not.toHaveBeenCalled();
  });
});
