import '@testing-library/jest-dom/vitest';
import { cleanup, configure } from '@testing-library/react';
import { afterAll, afterEach } from 'vitest';

import { server, verifyRequests } from './server';

// How long findBy and waitFor wait. On a busy computer, a page can take longer than the default 1 s
// to show what it loaded. Stays well below testTimeout, so that a missing element is still named.
configure({ asyncUtilTimeout: 5_000 });

// Started here, not in beforeAll: openapi-fetch keeps the fetch it finds when a client is created,
// and a test file may create one as soon as it is imported.
server.listen({ onUnhandledFrame: 'error' });

afterEach(() => {
  server.resetHandlers();
  verifyRequests();
});
afterAll(() => server.close());

// Testing Library cleans up by itself only when the test globals are enabled.
afterEach(cleanup);
