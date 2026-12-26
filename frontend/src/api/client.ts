import createClient, { type Middleware } from 'openapi-fetch';

import { ApiFailure, apiFailureFromResponse } from './failure';
import type { paths } from './generated/v1.d';

/** The session facts the client needs, supplied by whatever owns the session. */
export interface SessionProvider {
  /** The current CSRF token, read again for every unsafe request. */
  getCsrfToken: () => string | undefined;
  /** Called on every 401 response, before its failure is thrown. */
  onUnauthorized: () => void;
}

export interface ApiClientOptions {
  session: SessionProvider;
  fetch?: typeof fetch;
}

// The contract requires Origin on some operations. The browser sets it, so callers must not.
type WithoutOrigin<Operation> = Operation extends {
  parameters: infer Parameters extends { header: { Origin: string } };
}
  ? Omit<Operation, 'parameters'> & {
      parameters: Omit<Parameters, 'header'> & { header?: Omit<Parameters['header'], 'Origin'> };
    }
  : Operation;

type BrowserPaths = {
  [Path in keyof paths]: { [Member in keyof paths[Path]]: WithoutOrigin<paths[Path][Member]> };
};

// The methods the backend's CSRF rule exempts.
const SAFE_METHODS = new Set(['GET', 'HEAD', 'OPTIONS', 'TRACE']);

function sessionMiddleware(session: SessionProvider): Middleware {
  return {
    onRequest({ request }) {
      request.headers.set('X-Request-Id', crypto.randomUUID());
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
    },
    async onResponse({ response }) {
      if (response.ok) {
        return;
      }
      if (response.status === 401) {
        session.onUnauthorized();
      }
      throw await apiFailureFromResponse(response);
    },
  };
}

/** The HTTP client for the v1 contract. A response outside 2xx is thrown as an ApiFailure. */
export function createApiClient({ session, fetch }: ApiClientOptions) {
  const client = createClient<BrowserPaths>({
    // The page's own origin, spelled out because Request outside a browser refuses a relative URL.
    baseUrl: window.location.origin,
    credentials: 'same-origin',
    fetch,
  });
  client.use(sessionMiddleware(session));
  return client;
}

export type ApiClient = ReturnType<typeof createApiClient>;
