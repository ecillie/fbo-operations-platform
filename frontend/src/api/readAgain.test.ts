import { type QueryClient, type QueryKey, QueryObserver } from '@tanstack/react-query';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { createQueryClient, readAgain } from './index';

let queryClient: QueryClient;

beforeEach(() => {
  queryClient = createQueryClient();
});

afterEach(() => {
  queryClient.clear();
});

/** Watches a query as a mounted component would. Each read waits until the test answers it. */
function watch(queryKey: QueryKey) {
  const answers: ((data: string) => void)[] = [];
  const queryFn = vi.fn(() => new Promise<string>((resolve) => answers.push(resolve)));
  const unsubscribe = new QueryObserver(queryClient, { queryKey, queryFn }).subscribe(() => {});
  return { answers, queryFn, unsubscribe, data: () => queryClient.getQueryData(queryKey) };
}

describe('readAgain', () => {
  it('stops a read under way, applies the answer, and then reads again', async () => {
    const spot = watch(['spots', 'A1']);
    const update = vi.fn(() => {
      expect(queryClient.isFetching()).toBe(0);
      expect(spot.queryFn).toHaveBeenCalledTimes(1);
      queryClient.setQueryData(['spots', 'A1'], 'the answer');
    });

    // Resolves although the new read has no answer yet.
    await readAgain(queryClient, [['spots']], update);

    expect(update).toHaveBeenCalledTimes(1);
    expect(spot.queryFn).toHaveBeenCalledTimes(2);

    spot.answers[0]('from before the change');
    await new Promise((resolve) => setTimeout(resolve));
    expect(spot.data()).toBe('the answer');

    spot.answers[1]('from after the change');
    await vi.waitFor(() => expect(spot.data()).toBe('from after the change'));
    spot.unsubscribe();
  });

  it('reads every named key again without an answer to apply, and no other key', async () => {
    const [area, spot, visit] = [['areas'], ['spots'], ['visits']].map(watch);
    for (const { answers } of [area, spot, visit]) {
      answers[0]('first');
    }
    await vi.waitFor(() => expect(queryClient.isFetching()).toBe(0));

    await readAgain(queryClient, [['areas'], ['spots']]);

    expect(area.queryFn).toHaveBeenCalledTimes(2);
    expect(spot.queryFn).toHaveBeenCalledTimes(2);
    expect(visit.queryFn).toHaveBeenCalledTimes(1);
    for (const { unsubscribe } of [area, spot, visit]) {
      unsubscribe();
    }
  });
});
