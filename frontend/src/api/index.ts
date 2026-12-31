import type { components } from './generated/v1.d';

/** The schemas of the HTTP contract, by name: `Schemas['AirportSettingsRequest']`. */
export type Schemas = components['schemas'];

export { createApiClient } from './client';
export type { ApiClient, ApiClientOptions, SessionProvider } from './client';
export { unwrapEnvelope } from './envelope';
export { ApiFailure } from './failure';
export type { ApiFailureKind, FieldError } from './failure';
export { createIdempotentAction } from './idempotency';
export type { IdempotentAction } from './idempotency';
export { createQueryClient } from './queryClient';
export { activeWorkPreset, detailPreset, historyPreset, referencePreset } from './queryPresets';
export { readAgain } from './readAgain';
export { readAllPages } from './readAllPages';
export { refusedFields } from './refusedFields';
