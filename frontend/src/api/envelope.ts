import { ApiFailure } from './failure';

/**
 * The `data` of the envelope in the client's result. A success without one is thrown as an
 * ApiFailure: for an unsafe request the outcome is then unknown.
 */
export function unwrapEnvelope<Data>(
  { data: body, response }: { data?: { data: Data } | null; response: Response },
  { unsafe }: { unsafe: boolean },
): NonNullable<Data> {
  const data = body?.data;
  if (data === undefined || data === null) {
    throw new ApiFailure({
      kind: unsafe ? 'unknown-outcome' : 'unexpected',
      message: 'The request succeeded, but its answer has no response envelope',
      status: response.status,
      requestId: response.headers.get('X-Request-Id') ?? undefined,
    });
  }
  return data;
}
