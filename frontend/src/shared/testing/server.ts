import { http, HttpResponse } from 'msw';
import { setupServer } from 'msw/node';

import { contractResponse, type Method, requestBodyProblem } from './contract';

/** A request a handler from this file received. The body is '' when there was none. */
export interface ReceivedRequest {
  method: string;
  url: string;
  headers: Headers;
  body: string;
}

/** Answers a request in any way at all. Nothing here is checked against the contract. */
export type OffContractAnswer = (request: Request) => Response | Promise<Response>;

/** setup.ts starts it and drops a test's handlers after that test. */
export const server = setupServer();

const received: ReceivedRequest[] = [];
const problems: string[] = [];

server.events.on('request:unhandled', ({ request }) => {
  problems.push(`No handler for ${request.method} ${request.url}`);
});

/** The requests received by this file's handlers in this test, oldest first. */
export function receivedRequests(): readonly ReceivedRequest[] {
  return [...received];
}

/**
 * Throws for every unhandled request and off-contract request body since the last call, and forgets
 * the requests received. setup.ts calls it after each test, which is what fails that test.
 */
export function verifyRequests() {
  const found = problems.splice(0);
  received.length = 0;
  if (found.length > 0) {
    throw new Error(found.join('\n'));
  }
}

function handler(path: string, method: Method, answer: OffContractAnswer) {
  // The contract writes a path parameter as {name}, and MSW as :name.
  return http[method](path.replace(/\{(\w+)\}/g, ':$1'), async ({ request }) => {
    const body = await request.clone().text();
    received.push({ method: request.method, url: request.url, headers: request.headers, body });
    const problem = requestBodyProblem(path, method, body);
    if (problem) {
      problems.push(problem);
    }
    return answer(request);
  });
}

/**
 * Answers an operation with `body`, checked against the contract as stubContractFetch checks it: a
 * response that does not match throws here. The request body is checked when it arrives.
 */
export function contractHandler(
  path: string,
  method: Method,
  status: number,
  body?: unknown,
  extraHeaders?: Record<string, string>,
) {
  return handler(path, method, contractResponse(path, method, status, body, extraHeaders));
}

/**
 * For a test that means to get an answer the contract does not allow, or to decide when it comes.
 * The request body is still checked.
 */
export function offContractHandler(path: string, method: Method, answer: OffContractAnswer) {
  return handler(path, method, answer);
}

/** Fails the request as a lost connection does. The request body is still checked. */
export function networkFailureHandler(path: string, method: Method) {
  return handler(path, method, () => HttpResponse.error());
}
