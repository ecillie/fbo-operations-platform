/*
 * Freshness and polling rules (docs/api-contract.md section 9). A query factory spreads one into
 * its options.
 */

/** The ramp board and work queues: polled while the page is visible. */
export const activeWorkPreset = {
  staleTime: 5_000,
  refetchInterval: 10_000,
  refetchIntervalInBackground: false,
  // 'always' refetches even when the last answer is still fresh.
  refetchOnWindowFocus: 'always',
  refetchOnReconnect: 'always',
} as const;

/** One record's detail view. */
export const detailPreset = { staleTime: 15_000 } as const;

/** Reference catalogs. */
export const referencePreset = { staleTime: 5 * 60_000 } as const;

/** Retained history. */
export const historyPreset = { staleTime: 60_000 } as const;
