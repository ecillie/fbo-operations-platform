import { type QueryClient, QueryObserver, type QueryObserverOptions } from '@tanstack/react-query';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { createQueryClient } from './queryClient';
import { activeWorkPreset, detailPreset, historyPreset, referencePreset } from './queryPresets';

let client: QueryClient;

/** Subscribes to a query as a mounted component would, and lets its first read finish. */
async function watch(preset: Pick<QueryObserverOptions<string>, 'staleTime'>) {
  const queryFn = vi.fn(() => Promise.resolve('data'));
  const observer = new QueryObserver(client, { ...preset, queryKey: ['read'], queryFn });
  const unsubscribe = observer.subscribe(() => {});
  await vi.advanceTimersByTimeAsync(0);
  return { queryFn, observer, unsubscribe };
}

async function setVisibility(state: DocumentVisibilityState) {
  vi.spyOn(document, 'visibilityState', 'get').mockReturnValue(state);
  window.dispatchEvent(new Event('visibilitychange'));
  await vi.advanceTimersByTimeAsync(0);
}

async function reconnect() {
  window.dispatchEvent(new Event('offline'));
  window.dispatchEvent(new Event('online'));
  await vi.advanceTimersByTimeAsync(0);
}

beforeEach(() => {
  vi.useFakeTimers();
  client = createQueryClient();
  // Only a mounted client listens for focus and reconnect.
  client.mount();
});

afterEach(async () => {
  await setVisibility('visible');
  client.unmount();
  client.clear();
  vi.useRealTimers();
  vi.restoreAllMocks();
});

describe('activeWorkPreset', () => {
  it('refetches every 10 seconds while the page is visible', async () => {
    const { queryFn, unsubscribe } = await watch(activeWorkPreset);

    await vi.advanceTimersByTimeAsync(9_999);
    expect(queryFn).toHaveBeenCalledTimes(1);
    await vi.advanceTimersByTimeAsync(1);
    expect(queryFn).toHaveBeenCalledTimes(2);
    await vi.advanceTimersByTimeAsync(10_000);
    expect(queryFn).toHaveBeenCalledTimes(3);
    unsubscribe();
  });

  it('stops polling while the page is hidden', async () => {
    const { queryFn, unsubscribe } = await watch(activeWorkPreset);

    await setVisibility('hidden');
    await vi.advanceTimersByTimeAsync(60_000);

    expect(queryFn).toHaveBeenCalledTimes(1);
    unsubscribe();
  });

  it('refetches at once when the page is shown again, even while still fresh', async () => {
    const { queryFn, unsubscribe } = await watch(activeWorkPreset);

    await setVisibility('hidden');
    await setVisibility('visible');

    expect(queryFn).toHaveBeenCalledTimes(2);
    unsubscribe();
  });

  it('refetches at once when the visible window regains focus, even while still fresh', async () => {
    const { queryFn, unsubscribe } = await watch(activeWorkPreset);

    window.dispatchEvent(new Event('focus'));
    await vi.advanceTimersByTimeAsync(0);

    expect(queryFn).toHaveBeenCalledTimes(2);
    unsubscribe();
  });

  it('does not refetch on focus while the page is hidden', async () => {
    const { queryFn, unsubscribe } = await watch(activeWorkPreset);

    await setVisibility('hidden');
    window.dispatchEvent(new Event('focus'));
    await vi.advanceTimersByTimeAsync(0);

    expect(queryFn).toHaveBeenCalledTimes(1);
    unsubscribe();
  });

  it('refetches once when a return to the tab fires both visibility and focus', async () => {
    const { queryFn, unsubscribe } = await watch(activeWorkPreset);

    await setVisibility('hidden');
    vi.spyOn(document, 'visibilityState', 'get').mockReturnValue('visible');
    window.dispatchEvent(new Event('visibilitychange'));
    window.dispatchEvent(new Event('focus'));
    await vi.advanceTimersByTimeAsync(0);

    expect(queryFn).toHaveBeenCalledTimes(2);
    unsubscribe();
  });

  it('refetches at once when the network reconnects, even while still fresh', async () => {
    const { queryFn, unsubscribe } = await watch(activeWorkPreset);

    await reconnect();

    expect(queryFn).toHaveBeenCalledTimes(2);
    unsubscribe();
  });
});

describe.each([
  ['detailPreset', detailPreset, 15_000],
  ['referencePreset', referencePreset, 300_000],
  ['historyPreset', historyPreset, 60_000],
])('%s', (_, preset, freshFor) => {
  it(`is fresh for ${freshFor} ms and is not polled`, async () => {
    const { queryFn, observer, unsubscribe } = await watch(preset);

    await vi.advanceTimersByTimeAsync(freshFor - 1);
    expect(observer.getCurrentResult().isStale).toBe(false);
    // The observer marks the result stale 1 ms after the stale time has passed.
    await vi.advanceTimersByTimeAsync(2);
    expect(observer.getCurrentResult().isStale).toBe(true);
    await vi.advanceTimersByTimeAsync(freshFor);
    expect(queryFn).toHaveBeenCalledTimes(1);
    unsubscribe();
  });
});
