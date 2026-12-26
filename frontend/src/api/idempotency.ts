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
