import { stubContractFetch } from './contract';

const meta = {
  requestId: '0198a6c1-2f31-7b0e-8a44-0242ac120002',
  timestamp: '2026-08-09T14:18:02.511Z',
};

export const requestId = meta.requestId;

export const csrfToken = 'a'.repeat(64);

const worker = { workerId: '7', role: 'VIEWER', capabilities: [] as string[], csrfToken };

/** A session read that finds a worker signed in. */
export const signedInRead = (fields: Partial<typeof worker> = {}) =>
  stubContractFetch('/api/v1/session', 'get', 200, { data: { ...worker, ...fields }, meta });

export const refusal = (status: number, code: string) => ({
  error: { status, code, message: 'The request was refused', retryable: false, ...meta },
});

/** A session read that finds no session. */
export const signedOutRead = () =>
  stubContractFetch('/api/v1/session', 'get', 401, refusal(401, 'AUTHENTICATION_REQUIRED'));
