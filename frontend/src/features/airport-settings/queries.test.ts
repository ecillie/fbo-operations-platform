import { afterEach, describe, expect, it, vi } from 'vitest';

import { ApiFailure, createApiClient, createQueryClient } from '../../api';
import { settingsResponse } from '../../shared/testing/airportSettings';
import { stubContractFetch } from '../../shared/testing/contract';
import { airportSettingsKeys, airportSettingsQuery } from './index';

const { data: settings, meta } = settingsResponse;

function queryFor(status: number, body: unknown) {
  const fetch = stubContractFetch('/api/v1/airport-settings', 'get', status, body);
  const session = { getCsrfToken: () => undefined, onUnauthorized: vi.fn() };
  return { fetch, query: airportSettingsQuery(createApiClient({ session, fetch })) };
}

afterEach(() => {
  vi.useRealTimers();
});

describe('airportSettingsQuery', () => {
  it('returns the airport settings under the key the feature owns', async () => {
    const { query } = queryFor(200, settingsResponse);
    const cache = createQueryClient();

    await expect(cache.fetchQuery(query)).resolves.toEqual(settings);

    expect(cache.getQueryData(airportSettingsKeys.detail())).toEqual(settings);
    expect(query.queryKey.slice(0, 1)).toEqual(airportSettingsKeys.all);
  });

  it('serves a second read from the cache for the reference-data fresh time', async () => {
    vi.useFakeTimers();
    const { fetch, query } = queryFor(200, settingsResponse);
    const cache = createQueryClient();

    await cache.fetchQuery(query);
    await vi.advanceTimersByTimeAsync(5 * 60_000 - 1);
    await cache.fetchQuery(query);
    expect(fetch).toHaveBeenCalledTimes(1);

    await vi.advanceTimersByTimeAsync(1);
    await cache.fetchQuery(query);
    expect(fetch).toHaveBeenCalledTimes(2);
  });

  it.each([null, {}])('fails as unexpected when a 200 answers %j', async (body) => {
    const fetch = vi.fn(() => Promise.resolve(Response.json(body)));
    const session = { getCsrfToken: () => undefined, onUnauthorized: vi.fn() };
    const query = airportSettingsQuery(createApiClient({ session, fetch }));

    await expect(createQueryClient().fetchQuery({ ...query, retry: false })).rejects.toMatchObject({
      kind: 'unexpected',
      status: 200,
    });
  });

  it('fails as not found, without retrying, when no settings are recorded', async () => {
    const { fetch, query } = queryFor(404, {
      error: {
        status: 404,
        code: 'AIRPORT_SETTINGS_NOT_FOUND',
        message: 'No airport settings have been configured.',
        ...meta,
        retryable: false,
      },
    });

    const failure = await createQueryClient()
      .fetchQuery(query)
      .catch((error: unknown) => error);

    expect(failure).toBeInstanceOf(ApiFailure);
    expect(failure).toMatchObject({ kind: 'not-found', status: 404 });
    expect(fetch).toHaveBeenCalledTimes(1);
  });
});
