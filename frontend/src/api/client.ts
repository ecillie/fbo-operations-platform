import createClient, { type Middleware } from 'openapi-fetch';

import { ApiFailure, apiFailureFromResponse } from './failure';
import type { paths } from './generated/v1.d';
import { IDEMPOTENT_OPERATIONS } from './idempotency';

declare global {
  interface RequestInit {
    /**
     * This request's own time limit, in place of the client's. Only the client from createApiClient
     * reads it; a bare fetch ignores it.
     */
    timeoutMs?: number;
  }
}

/** The session facts the client needs, supplied by whatever owns the session. */
export interface SessionProvider {
  /** The current CSRF token, read again for every unsafe request. */
  getCsrfToken: () => string | undefined;
  /** Who is sending, read once for every request, when it is sent. */
  getSender?: () => string | undefined;
  /**
   * Called on every 401 and 403 response, just before its failure is thrown. It is not awaited.
   * schemaPath is the contract path of the refused request. sender is what getSender gave when the
   * request was sent: the session can be another worker's by the time the refusal arrives.
   */
  onRefused: (failure: ApiFailure, schemaPath: string, sender: string | undefined) => void;
}

export interface ApiClientOptions {
  session: SessionProvider;
  fetch?: typeof fetch;
  /**
   * How long a request may take, response body included, before it is aborted. One request can set
   * its own limit with the timeoutMs of that call. Either limit is from 1 to 2147483647
   * milliseconds; a request with any other is not sent.
   */
  timeoutMs?: number;
}

const DEFAULT_TIMEOUT_MS = 30_000;

// The longest delay a timer holds. It fires at once when given a longer one.
const MAX_TIMEOUT_MS = 2_147_483_647;

// The abort reason that tells the time limit apart from the caller's own abort.
const TIMED_OUT = Symbol('timed out');

// The contract requires Origin on some operations. The browser sets it, so callers must not.
type WithoutOrigin<Operation> = Operation extends {
  parameters: infer Parameters extends { header: { Origin: string } };
}
  ? Omit<Operation, 'parameters'> & {
      parameters: Omit<Parameters, 'header'> & { header?: Omit<Parameters['header'], 'Origin'> };
    }
  : Operation;

// openapi-fetch lets a header object carry members its operation does not declare, so an operation
// that is not marked idempotent has to declare the key as never to refuse it.
type OnlyDeclaredKey<Header> = Header extends unknown
  ? 'Idempotency-Key' extends keyof Header
    ? Header
    : Header & { 'Idempotency-Key'?: never }
  : never;

type WithOnlyDeclaredKey<Operation> = Operation extends { parameters: infer Parameters }
  ? Omit<Operation, 'parameters'> & {
      parameters: {
        [Location in keyof Parameters]: Location extends 'header'
          ? OnlyDeclaredKey<Parameters[Location]>
          : Parameters[Location];
      };
    }
  : Operation;

/** The paths as browser code may call them. */
export type BrowserPaths<Paths> = {
  [Path in keyof Paths]: {
    [Member in keyof Paths[Path]]: WithOnlyDeclaredKey<WithoutOrigin<Paths[Path][Member]>>;
  };
};

// The methods the backend's CSRF rule exempts.
const SAFE_METHODS = new Set(['GET', 'HEAD', 'OPTIONS', 'TRACE']);

/** The failure for a request that was sent and got no usable answer. */
function lostAnswer(request: Request, safeKind: 'network' | 'timeout' | 'unexpected') {
  return new ApiFailure({
    kind: SAFE_METHODS.has(request.method) ? safeKind : 'unknown-outcome',
    message: 'The request was sent, but no usable answer came back',
    requestId: request.headers.get('X-Request-Id') ?? undefined,
  });
}

/**
 * What to throw when sending or reading fails. A caller that aborts its own safe request gets
 * nothing back, so that the abort reaches it unchanged.
 */
function transportFailure(request: Request, signal: AbortSignal) {
  if (signal.reason === TIMED_OUT) {
    return lostAnswer(request, 'timeout');
  }
  if (signal.aborted && SAFE_METHODS.has(request.method)) {
    return undefined;
  }
  return lostAnswer(request, 'network');
}

function isJson(text: string) {
  try {
    JSON.parse(text);
    return true;
  } catch {
    return false;
  }
}

// One call can override the client's baseUrl, which would take the CSRF token with it.
function refuseForeignOrigin(request: Request) {
  if (new URL(request.url).origin !== window.location.origin) {
    throw new ApiFailure({
      kind: 'foreign-origin',
      message: "The request was not sent because its URL is not on the app's own origin",
    });
  }
}

function refuseUnmarkedIdempotencyKey(
  request: Request,
  schemaPath: string,
  idempotentOperations: ReadonlySet<string>,
) {
  // Headers ignores casing and already holds both params.header and the headers option.
  if (
    request.headers.has('Idempotency-Key') &&
    !idempotentOperations.has(`${request.method} ${schemaPath}`)
  ) {
    throw new ApiFailure({
      kind: 'idempotency-key-not-allowed',
      message: 'The request was not sent because its operation takes no Idempotency-Key',
    });
  }
}

/** Puts the CSRF token on an unsafe request, and refuses one that has no token to carry. */
function addCsrfToken(request: Request, session: SessionProvider) {
  if (SAFE_METHODS.has(request.method)) {
    return;
  }
  const token = session.getCsrfToken();
  if (!token) {
    throw new ApiFailure({
      kind: 'csrf-token-missing',
      message: 'The request was not sent because the session has no CSRF token',
    });
  }
  request.headers.set('X-CSRF-Token', token);
}

/** This request's own time limit, or else the client's. One out of range is refused. */
function timeLimitFor(request: Request, defaultTimeoutMs: number) {
  // openapi-fetch copies the options Request does not know onto the Request it builds.
  const { timeoutMs = defaultTimeoutMs } = request as Request & Pick<RequestInit, 'timeoutMs'>;
  // Written so that NaN, which fails every comparison, is refused too.
  if (!(timeoutMs >= 1 && timeoutMs <= MAX_TIMEOUT_MS)) {
    throw new ApiFailure({
      kind: 'invalid-time-limit',
      message: `The request was not sent because its timeoutMs is not from 1 to ${MAX_TIMEOUT_MS}`,
    });
  }
  return timeoutMs;
}

function requestPolicyMiddleware(
  session: SessionProvider,
  defaultTimeoutMs: number,
  idempotentOperations: ReadonlySet<string>,
): Middleware {
  interface InFlight {
    signal: AbortSignal;
    timer: ReturnType<typeof setTimeout>;
    sender: string | undefined;
  }
  const inFlight = new Map<string, InFlight>();

  /**
   * Records who is sending and starts the time limit. The signal it returns also follows the
   * caller's own abort.
   */
  function track(id: string, callerSignal: AbortSignal, timeoutMs: number) {
    const controller = new AbortController();
    callerSignal.addEventListener('abort', () => controller.abort(callerSignal.reason));
    const timer = setTimeout(() => controller.abort(TIMED_OUT), timeoutMs);
    inFlight.set(id, { signal: controller.signal, timer, sender: session.getSender?.() });
    return controller.signal;
  }

  function settle(id: string) {
    const sent = inFlight.get(id);
    clearTimeout(sent?.timer);
    inFlight.delete(id);
    return sent;
  }

  return {
    onRequest({ request, schemaPath, id }) {
      refuseForeignOrigin(request);
      refuseUnmarkedIdempotencyKey(request, schemaPath, idempotentOperations);
      request.headers.set('X-Request-Id', crypto.randomUUID());
      addCsrfToken(request, session);
      // Nothing has been sent yet, so an abort this early is never an unknown outcome.
      request.signal.throwIfAborted();
      const timeoutMs = timeLimitFor(request, defaultTimeoutMs);
      // A followed redirect would carry the CSRF header to wherever it points.
      const redirect = SAFE_METHODS.has(request.method) ? request.redirect : 'error';
      // Tracked last, so that a refused request leaves no timer behind.
      const signal = track(id, request.signal, timeoutMs);
      return new Request(request, { signal, redirect });
    },
    async onResponse({ request, response, schemaPath, options, id }) {
      try {
        if (!response.ok) {
          const failure = await apiFailureFromResponse(response, {
            unsafe: !SAFE_METHODS.has(request.method),
          });
          if (response.status === 401 || response.status === 403) {
            session.onRefused(failure, schemaPath, inFlight.get(id)?.sender);
          }
          throw failure;
        }
        if (options.parseAs === 'stream' || response.status === 204 || request.method === 'HEAD') {
          return;
        }
        // Read a copy here, so that the time limit and these checks cover the body too.
        let body: string;
        try {
          body = await response.clone().text();
        } catch (error) {
          const signal = inFlight.get(id)?.signal ?? request.signal;
          throw transportFailure(request, signal) ?? error;
        }
        if (options.parseAs === 'json' && !isJson(body)) {
          throw lostAnswer(request, 'unexpected');
        }
      } finally {
        settle(id);
      }
    },
    onError({ request, id }) {
      const sent = settle(id);
      return transportFailure(request, sent?.signal ?? request.signal);
    },
  };
}

/**
 * createApiClient with the set of marked operations given by the caller, so that a test can add one
 * of its own. index.ts does not export it.
 */
export function createApiClientFor(
  { session, fetch, timeoutMs = DEFAULT_TIMEOUT_MS }: ApiClientOptions,
  idempotentOperations: ReadonlySet<string>,
) {
  const client = createClient<BrowserPaths<paths>>({
    // The page's own origin, spelled out because Request outside a browser refuses a relative URL.
    baseUrl: window.location.origin,
    credentials: 'same-origin',
    fetch,
  });
  client.use(requestPolicyMiddleware(session, timeoutMs, idempotentOperations));
  return client;
}

/**
 * The HTTP client for the v1 contract. A response outside 2xx, a lost or unreadable answer, a
 * passed time limit, a time limit outside the accepted range, a URL on another origin, and an
 * Idempotency-Key on an operation not marked idempotent are thrown as an ApiFailure.
 */
export function createApiClient(options: ApiClientOptions) {
  return createApiClientFor(options, IDEMPOTENT_OPERATIONS);
}

export type ApiClient = ReturnType<typeof createApiClient>;
