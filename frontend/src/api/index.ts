import type { components } from './generated/v1.d';

/** The schemas of the HTTP contract, by name: `Schemas['AirportSettingsRequest']`. */
export type Schemas = components['schemas'];

export { createApiClient } from './client';
export type { ApiClient, ApiClientOptions, SessionProvider } from './client';
export { unwrapEnvelope } from './envelope';
export { ApiFailure, apiFailureFromResponse } from './failure';
export type { ApiFailureInit, ApiFailureKind, FieldError } from './failure';
export { createIdempotentAction } from './idempotency';
export type { IdempotentAction } from './idempotency';
export { createQueryClient } from './queryClient';
export { activeWorkPreset, detailPreset, historyPreset, referencePreset } from './queryPresets';
