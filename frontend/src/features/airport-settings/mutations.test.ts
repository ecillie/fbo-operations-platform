import { QueryObserver } from '@tanstack/react-query';
import { afterEach, describe, expect, it, vi } from 'vitest';

import { activeWorkPreset, ApiFailure, createApiClient, createQueryClient } from '../../api';
import { stubContractFetch } from '../../shared/testing/contract';
import { airportSettingsKeys, updateAirportSettingsMutation } from './index';

const meta = {
  requestId: '0198a6c1-2f31-7b0e-8a44-0242ac120002',
  timestamp: '2026-08-09T14:03:27.131Z',
};
const saved = {
  icaoCode: 'KSYN',
  name: 'Synthetic Field',
  iataCode: null,
  timezone: 'America/New_York',
  createdAt: '2026-08-09T14:03:27.125Z',
  updatedAt: '2026-08-09T14:03:27.125Z',
};
const previous = { ...saved, name: 'Old Field' };
const request = {
  icaoCode: 'KSYN',
  name: 'Synthetic Field',
  iataCode: null,
  timezone: 'America/New_York',
  reason: 'Initial setup of the airport.',
};
const csrfToken = 'a'.repeat(64);

function setUp(status = 200, body: unknown = { data: saved, meta }, alsoRefetch?: string[][]) {
  const fetch = stubContractFetch('/api/v1/airport-settings', 'put', status, body);
  const session = { getCsrfToken: () => csrfToken, onUnauthorized: vi.fn() };
  const cache = createQueryClient();
  const options = updateAirportSettingsMutation(createApiClient({ session, fetch }), cache, {
    alsoRefetch,
  });
  const save = () => cache.getMutationCache().build(cache, options).execute(request);
  return { fetch, cache, save };
}

afterEach(() => {
  vi.useRealTimers();
});

describe('updateAirportSettingsMutation', () => {
  it('sends the settings with the CSRF token and no idempotency key', async () => {
    const { fetch, save } = setUp();

    await expect(save()).resolves.toEqual(saved);

    expect(fetch).toHaveBeenCalledTimes(1);
    const sent = fetch.mock.calls[0][0] as Request;
    expect(sent.method).toBe('PUT');
    expect(sent.headers.get('X-CSRF-Token')).toBe(csrfToken);
    expect(sent.headers.has('Idempotency-Key')).toBe(false);
    await expect(sent.json()).resolves.toEqual(request);
  });

  it('puts the returned settings in the cache and leaves unrelated entries', async () => {
    const { cache, save } = setUp();
    cache.setQueryData(airportSettingsKeys.detail(), previous);
    cache.setQueryData(['unrelated'], 'kept');

    await save();

    expect(cache.getQueryData(airportSettingsKeys.detail())).toEqual(saved);
    expect(cache.getQueryData(['unrelated'])).toBe('kept');
    expect(cache.getQueryState(['unrelated'])?.isInvalidated).toBe(false);
  });

  it('is not overwritten by a read that was already in flight', async () => {
    const { cache, save } = setUp();
    let answer: (settings: typeof previous) => void = () => {};
    const read = cache.prefetchQuery({
      queryKey: airportSettingsKeys.detail(),
      queryFn: () =>
        new Promise<typeof previous>((resolve) => {
          answer = resolve;
        }),
    });

    await save();
    answer(previous);
    await read;

    expect(cache.getQueryData(airportSettingsKeys.detail())).toEqual(saved);
  });

  it('fails as a conflict and leaves the cached settings unchanged', async () => {
    const { fetch, cache, save } = setUp(409, {
      error: {
        status: 409,
        code: 'ADMINISTRATION_CONFLICT',
        message: 'The save collided with another change.',
        ...meta,
        retryable: false,
      },
    });
    cache.setQueryData(airportSettingsKeys.detail(), previous);

    const failure = await save().catch((error: unknown) => error);

    expect(failure).toBeInstanceOf(ApiFailure);
    expect(failure).toMatchObject({ kind: 'conflict', status: 409 });
    expect(cache.getQueryData(airportSettingsKeys.detail())).toEqual(previous);
    expect(cache.getQueryState(airportSettingsKeys.detail())?.isInvalidated).toBe(false);
    expect(fetch).toHaveBeenCalledTimes(1);
  });

  it.each([null, {}])(
    'fails as an unknown outcome and invalidates the settings when a 200 answers %j',
    async (body) => {
      const fetch = vi.fn(() => Promise.resolve(Response.json(body)));
      const session = { getCsrfToken: () => csrfToken, onUnauthorized: vi.fn() };
      const cache = createQueryClient();
      const options = updateAirportSettingsMutation(createApiClient({ session, fetch }), cache);
      cache.setQueryData(airportSettingsKeys.detail(), previous);

      await expect(
        cache.getMutationCache().build(cache, options).execute(request),
      ).rejects.toMatchObject({ kind: 'unknown-outcome', status: 200 });

      expect(cache.getQueryData(airportSettingsKeys.detail())).toEqual(previous);
      expect(cache.getQueryState(airportSettingsKeys.detail())?.isInvalidated).toBe(true);
    },
  );

  const uncertain = {
    error: {
      status: 503,
      code: 'DATABASE_UNAVAILABLE',
      message: 'The database did not answer.',
      ...meta,
      retryable: true,
    },
  };

  it('invalidates the cached settings and what it names after an unknown outcome', async () => {
    const { fetch, cache, save } = setUp(503, uncertain, [['ramp-board']]);
    cache.setQueryData(airportSettingsKeys.detail(), previous);
    cache.setQueryData(['ramp-board'], 'board');
    cache.setQueryData(['unrelated'], 'kept');

    await expect(save()).rejects.toMatchObject({ kind: 'unknown-outcome', status: 503 });

    expect(cache.getQueryData(airportSettingsKeys.detail())).toEqual(previous);
    expect(cache.getQueryState(airportSettingsKeys.detail())?.isInvalidated).toBe(true);
    expect(cache.getQueryState(['ramp-board'])?.isInvalidated).toBe(true);
    expect(cache.getQueryState(['unrelated'])?.isInvalidated).toBe(false);
    expect(fetch).toHaveBeenCalledTimes(1);
  });

  it.each([
    ['the settings are cached', previous],
    ['the first read is still in flight', undefined],
  ])('refetches active settings at once after an unknown outcome when %s', async (_, cached) => {
    const { cache, save } = setUp(503, uncertain);
    if (cached) {
      cache.setQueryData(airportSettingsKeys.detail(), cached);
    }
    // Never answers, so the save must not wait for it.
    const queryFn = vi.fn(() => new Promise<typeof previous>(() => {}));
    new QueryObserver(cache, {
      queryKey: airportSettingsKeys.detail(),
      queryFn,
      staleTime: Infinity,
    }).subscribe(() => {});
    const readsBefore = queryFn.mock.calls.length;

    await expect(save()).rejects.toMatchObject({ kind: 'unknown-outcome' });

    expect(queryFn).toHaveBeenCalledTimes(readsBefore + 1);
    cache.clear();
  });

  it('refetches at once an active polling query that it names', async () => {
    vi.useFakeTimers();
    const { cache, save } = setUp(200, { data: saved, meta }, [['ramp-board']]);
    const watch = (key: string) => {
      const queryFn = vi.fn(() => Promise.resolve(key));
      new QueryObserver(cache, { ...activeWorkPreset, queryKey: [key], queryFn }).subscribe(
        () => {},
      );
      return queryFn;
    };
    const named = watch('ramp-board');
    const unnamed = watch('work-queue');
    await vi.advanceTimersByTimeAsync(0);

    await save();

    expect(named).toHaveBeenCalledTimes(2);
    expect(unnamed).toHaveBeenCalledTimes(1);
    cache.clear();
  });
});
