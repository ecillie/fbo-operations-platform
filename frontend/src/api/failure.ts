import type { components } from './generated/v1.d';

type ApiError = components['schemas']['ApiError'];
export type FieldError = components['schemas']['FieldError'];

const KINDS_BY_STATUS = {
  400: 'invalid-request',
  401: 'unauthenticated',
  403: 'forbidden',
  404: 'not-found',
  409: 'conflict',
  422: 'rule-violation',
  429: 'rate-limited',
  500: 'server-error',
  503: 'unavailable',
} as const;

// The server errors that can follow a write that already took effect.
const UNCERTAIN_STATUSES = new Set([500, 502, 503, 504]);

export type ApiFailureKind =
  | (typeof KINDS_BY_STATUS)[keyof typeof KINDS_BY_STATUS]
  // An unsafe request that was not sent, because the session had no CSRF token for it.
  | 'csrf-token-missing'
  // A request that was not sent, because its URL was not on the app's own origin.
  | 'foreign-origin'
  // A request that was not sent, because it had an Idempotency-Key its operation does not take.
  | 'idempotency-key-not-allowed'
  // A request that was not sent, because its time limit was outside the accepted range.
  | 'invalid-time-limit'
  // An unsafe request that may have taken effect. It must not be reported as a failed write.
  | 'unknown-outcome'
  // A safe request that got no answer: the connection failed, or the time limit passed.
  | 'network'
  | 'timeout'
  | 'unexpected';

export interface ApiFailureInit {
  kind: ApiFailureKind;
  message: string;
  status?: number;
  code?: string;
  requestId?: string;
  retryable?: boolean;
  fieldErrors?: readonly FieldError[];
  details?: ApiError['details'];
  retryAfterSeconds?: number;
}

/** The one failure the API layer throws. */
export class ApiFailure extends Error {
  override readonly name = 'ApiFailure';
  readonly kind: ApiFailureKind;
  readonly status: number | undefined;
  readonly code: string | undefined;
  readonly requestId: string | undefined;
  readonly retryable: boolean;
  readonly fieldErrors: readonly FieldError[];
  readonly details: ApiError['details'];
  readonly retryAfterSeconds: number | undefined;

  constructor(init: ApiFailureInit) {
    super(init.message);
    this.kind = init.kind;
    this.status = init.status;
    this.code = init.code;
    this.requestId = init.requestId;
    this.retryable = init.retryable ?? false;
    this.fieldErrors = init.fieldErrors ?? [];
    this.details = init.details;
    this.retryAfterSeconds = init.retryAfterSeconds;
  }
}

function isObject(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

function isFieldError(value: unknown): value is FieldError {
  return (
    isObject(value) &&
    typeof value.field === 'string' &&
    typeof value.code === 'string' &&
    typeof value.message === 'string'
  );
}

function isDetails(value: unknown): value is Record<string, string> {
  return isObject(value) && Object.values(value).every((item) => typeof item === 'string');
}

/** The envelope's fields that a failure carries, or nothing when the body is not an envelope. */
async function readEnvelope(response: Response) {
  const body: unknown = await response.json().catch(() => undefined);
  if (!isObject(body) || !isObject(body.error)) {
    return undefined;
  }
  const { code, message, requestId, retryable, fieldErrors, details } = body.error;
  if (
    typeof code !== 'string' ||
    typeof message !== 'string' ||
    typeof requestId !== 'string' ||
    typeof retryable !== 'boolean'
  ) {
    return undefined;
  }
  return {
    code,
    message,
    requestId,
    retryable,
    fieldErrors: Array.isArray(fieldErrors) ? fieldErrors.filter(isFieldError) : undefined,
    details: isDetails(details) ? details : undefined,
  };
}

/** Reads the delay form of Retry-After, the only one the contract declares. */
function readRetryAfter(headers: Headers): number | undefined {
  const value = headers.get('Retry-After');
  return value !== null && /^\d+$/.test(value) ? Number(value) : undefined;
}

function kindForStatus(status: number): ApiFailureKind {
  return status in KINDS_BY_STATUS
    ? KINDS_BY_STATUS[status as keyof typeof KINDS_BY_STATUS]
    : 'unexpected';
}

/**
 * Builds the failure for an error response, consuming its body. For an unsafe request, a server
 * error that the server did not mark as not retryable leaves the outcome unknown.
 */
export async function apiFailureFromResponse(
  response: Response,
  { unsafe = false }: { unsafe?: boolean } = {},
): Promise<ApiFailure> {
  const { status, headers } = response;
  const envelope = await readEnvelope(response);
  const unknown = unsafe && UNCERTAIN_STATUSES.has(status) && envelope?.retryable !== false;

  return new ApiFailure({
    message: `The request failed with status ${status}`,
    requestId: headers.get('X-Request-Id') ?? undefined,
    ...envelope,
    kind: unknown ? 'unknown-outcome' : kindForStatus(status),
    status,
    retryAfterSeconds: readRetryAfter(headers),
  });
}
