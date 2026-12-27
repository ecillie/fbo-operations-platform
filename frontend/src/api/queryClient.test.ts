import { onlineManager } from '@tanstack/react-query';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { ApiFailure, type ApiFailureInit } from './failure';
import { createQueryClient } from './queryClient';

function failure(init: Omit<ApiFailureInit, 'message'>) {
  return new ApiFailure({ message: 'failed', ...init });
}

/** A read that always fails with `error`, started on a fresh client. */
function failingRead(error: Error) {
  const queryFn = vi.fn(() => Promise.reject(error));
  const result = createQueryClient().fetchQuery({ queryKey: ['read'], queryFn });
  const rejected = expect(result).rejects.toBe(error);
  return { queryFn, rejected };
}

beforeEach(() => {
  vi.useFakeTimers();
});

afterEach(() => {
  vi.useRealTimers();
  vi.restoreAllMocks();
});

describe('importing the API layer', () => {
  it('registers no window listener', async () => {
    // A fresh module graph, so that the modules' top-level code runs again under the spy.
    vi.resetModules();
    const addEventListener = vi.spyOn(window, 'addEventListener');

    await import('.');

    expect(addEventListener).not.toHaveBeenCalled();
  });
});

describe('query retries', () => {
  it.each([
    ['network loss', failure({ kind: 'network' })],
    ['a passed time limit', failure({ kind: 'timeout' })],
    ['408', failure({ kind: 'unexpected', status: 408 })],
    ['429', failure({ kind: 'rate-limited', status: 429 })],
    ['500', failure({ kind: 'server-error', status: 500 })],
    ['502', failure({ kind: 'unexpected', status: 502 })],
    ['503', failure({ kind: 'unavailable', status: 503 })],
  ])('retries a read twice after %s', async (_, error) => {
    const { queryFn, rejected } = failingRead(error);

    await vi.runAllTimersAsync();

    await rejected;
    expect(queryFn).toHaveBeenCalledTimes(3);
  });

  it.each([
    ['400', failure({ kind: 'invalid-request', status: 400 })],
    ['401', failure({ kind: 'unauthenticated', status: 401 })],
    ['403', failure({ kind: 'forbidden', status: 403 })],
    ['404', failure({ kind: 'not-found', status: 404 })],
    ['409', failure({ kind: 'conflict', status: 409 })],
    ['422', failure({ kind: 'rule-violation', status: 422 })],
    ['an unreadable answer', failure({ kind: 'unexpected' })],
    ['a request never sent', failure({ kind: 'csrf-token-missing' })],
    ['a refused key', failure({ kind: 'idempotency-key-not-allowed' })],
    ["a caller's abort", new DOMException('aborted', 'AbortError')],
  ])('does not retry a read after %s', async (_, error) => {
    const { queryFn, rejected } = failingRead(error);

    await vi.runAllTimersAsync();

    await rejected;
    expect(queryFn).toHaveBeenCalledTimes(1);
  });

  it.each([
    [0, [500, 1_000]],
    [0.5, [750, 1_500]],
  ])('backs off with jitter when the random draw is %d', async (draw, [first, second]) => {
    vi.spyOn(Math, 'random').mockReturnValue(draw);
    const { queryFn, rejected } = failingRead(failure({ kind: 'network' }));

    await vi.advanceTimersByTimeAsync(first - 1);
    expect(queryFn).toHaveBeenCalledTimes(1);
    await vi.advanceTimersByTimeAsync(1);
    expect(queryFn).toHaveBeenCalledTimes(2);
    await vi.advanceTimersByTimeAsync(second - 1);
    expect(queryFn).toHaveBeenCalledTimes(2);
    await vi.advanceTimersByTimeAsync(1);
    expect(queryFn).toHaveBeenCalledTimes(3);
    await rejected;
  });

  it('waits at least the Retry-After delay, even past the backoff cap', async () => {
    const { queryFn, rejected } = failingRead(
      failure({ kind: 'rate-limited', status: 429, retryAfterSeconds: 60 }),
    );

    await vi.advanceTimersByTimeAsync(59_999);
    expect(queryFn).toHaveBeenCalledTimes(1);
    await vi.advanceTimersByTimeAsync(1);
    expect(queryFn).toHaveBeenCalledTimes(2);
    await vi.runAllTimersAsync();
    await rejected;
  });
});

describe('mutation retries', () => {
  it.each([
    ['network loss', failure({ kind: 'unknown-outcome' })],
    ['503', failure({ kind: 'unavailable', status: 503 })],
    ['429', failure({ kind: 'rate-limited', status: 429 })],
  ])('sends a mutation once when it fails with %s', async (_, error) => {
    const client = createQueryClient();
    const mutationFn = vi.fn(() => Promise.reject(error));
    const result = client.getMutationCache().build(client, { mutationFn }).execute(undefined);
    const rejected = expect(result).rejects.toBe(error);

    await vi.runAllTimersAsync();

    await rejected;
    expect(mutationFn).toHaveBeenCalledTimes(1);
  });
});

describe('mutations while offline', () => {
  afterEach(() => {
    onlineManager.setOnline(true);
  });

  it('fails a save at once and does not send it when the network returns', async () => {
    const client = createQueryClient();
    // A mounted client is what resumes paused mutations on reconnect.
    client.mount();
    onlineManager.setOnline(false);
    const error = failure({ kind: 'unknown-outcome' });
    const mutationFn = vi.fn(() => Promise.reject(error));
    const mutation = client.getMutationCache().build(client, { mutationFn });
    const rejected = expect(mutation.execute(undefined)).rejects.toBe(error);

    await vi.advanceTimersByTimeAsync(0);
    expect(mutationFn).toHaveBeenCalledTimes(1);
    expect(mutation.state).toMatchObject({ status: 'error', isPaused: false });
    await rejected;

    onlineManager.setOnline(true);
    await vi.runAllTimersAsync();
    expect(mutationFn).toHaveBeenCalledTimes(1);
    client.unmount();
  });
});
