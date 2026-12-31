import type { QueryClient, QueryKey } from '@tanstack/react-query';

/**
 * The step after a change: stops the reads under `queryKeys` that are still under way, lets `update`
 * put the server's answer in the cache, and then reads those keys again.
 */
export async function readAgain(
  queryClient: QueryClient,
  queryKeys: readonly QueryKey[],
  update?: () => void,
) {
  // A read still in flight would otherwise be kept, and could predate the change.
  await Promise.all(queryKeys.map((queryKey) => queryClient.cancelQueries({ queryKey })));
  update?.();
  // Not awaited: the answer is in, however long these reads take.
  for (const queryKey of queryKeys) {
    void queryClient.invalidateQueries({ queryKey });
  }
}
