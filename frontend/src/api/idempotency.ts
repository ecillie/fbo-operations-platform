/**
 * The operations the contract marks idempotent, each written as its method and contract path, such
 * as "POST /api/v1/things". The client sends an Idempotency-Key to these only. A test holds the set
 * equal to the contract's declarations.
 */
export const IDEMPOTENT_OPERATIONS: ReadonlySet<string> = new Set<string>([
  'POST /api/v1/aircraft-visits',
  'POST /api/v1/aircraft-visits/{visitId}/inbound',
  'POST /api/v1/aircraft-visits/{visitId}/arrival',
  'POST /api/v1/aircraft-visits/{visitId}/parking',
  'POST /api/v1/aircraft-visits/{visitId}/departure',
  'POST /api/v1/aircraft-visits/{visitId}/cancellation',
  'POST /api/v1/aircraft-visits/{visitId}/service-requests',
  'POST /api/v1/service-requests/{serviceRequestId}/start',
  'POST /api/v1/service-requests/{serviceRequestId}/completion',
  'POST /api/v1/service-requests/{serviceRequestId}/cancellation',
]);

/**
 * One user action on an operation that the contract marks idempotent by declaring its
 * Idempotency-Key header. The call passes `header` as its `params.header`. Make one action for each
 * new intent. To retry an unknown outcome, send the same action again when the user asks to; nothing
 * retries it by itself.
 */
export interface IdempotentAction<Variables> {
  readonly variables: Variables;
  readonly header: { readonly 'Idempotency-Key': string };
}

export function createIdempotentAction<Variables>(
  variables: Variables,
): IdempotentAction<Variables> {
  return { variables, header: { 'Idempotency-Key': crypto.randomUUID() } };
}
