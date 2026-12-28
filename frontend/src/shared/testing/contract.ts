import { Ajv } from 'ajv';
import { vi } from 'vitest';
import { parse } from 'yaml';

import contractSource from '../../../../contracts/openapi/v1.yaml?raw';

export type Method = 'get' | 'put' | 'post';

interface ResponseObject {
  $ref?: string;
  content?: { 'application/json'?: { schema: object } };
}

interface Operation {
  requestBody?: { required?: boolean; content?: { 'application/json'?: { schema: object } } };
  responses: Record<string, ResponseObject>;
}

interface Contract {
  openapi: string;
  paths: Record<string, Partial<Record<Method, Operation>>>;
  components: { responses: Record<string, ResponseObject> };
}

export const contract = parse(contractSource) as Contract;

// Not strict, to accept OpenAPI's own keywords. Formats go unchecked: the contract's timestamps
// also carry a pattern.
const ajv = new Ajv({ strict: false, validateFormats: false, allErrors: true });

/** Says how `value` breaks `schema`, or gives nothing when it matches. */
function schemaProblems(schema: object, value: unknown) {
  // The components travel with the schema so that its "#/components/..." references resolve.
  const validate = ajv.compile({ ...schema, components: contract.components });
  return validate(value) ? undefined : ajv.errorsText(validate.errors, { dataVar: 'body' });
}

// The API documents these two, but no operation declares them yet, so their bodies are checked
// against the shared error schema.
const UNDECLARED_ERRORS = [422, 429];
const sharedError: ResponseObject = {
  content: { 'application/json': { schema: { $ref: '#/components/schemas/ErrorResponse' } } },
};

function findResponse(path: string, method: Method, status: number): ResponseObject {
  const operation = contract.paths[path]?.[method];
  const response =
    operation?.responses[status] ??
    (operation && UNDECLARED_ERRORS.includes(status) ? sharedError : undefined);
  if (!response) {
    throw new Error(`The contract declares no ${status} response for ${method} ${path}`);
  }
  const shared = response.$ref?.replace('#/components/responses/', '');
  return shared ? contract.components.responses[shared] : response;
}

/**
 * Makes responses with `body`, after checking it against the contract's schema for that operation
 * and status. Leave `body` out for a response the contract gives no body. `extraHeaders` go on the
 * response unchecked.
 */
export function contractResponse(
  path: string,
  method: Method,
  status: number,
  body?: unknown,
  extraHeaders: Record<string, string> = {},
) {
  const schema = findResponse(path, method, status).content?.['application/json']?.schema;
  const example = `The example for ${method} ${path} ${status}`;

  if (schema) {
    const problems = schemaProblems(schema, body);
    if (problems) {
      throw new Error(`${example} does not match the contract: ${problems}`);
    }
  } else if (body !== undefined) {
    throw new Error(`${example} has a body, but the contract declares no JSON body`);
  }

  const payload = schema ? JSON.stringify(body) : null;
  const headers = new Headers(extraHeaders);
  if (schema) {
    headers.set('Content-Type', 'application/json');
  }
  return () => new Response(payload, { status, headers });
}

/**
 * Says how a request body, as text, breaks the contract for that operation. Gives nothing when it
 * matches, or when the contract has no such operation to check it against.
 */
export function requestBodyProblem(path: string, method: Method, text: string) {
  const operation = contract.paths[path]?.[method];
  if (!operation) {
    return undefined;
  }
  const request = `The request body for ${method} ${path}`;
  const schema = operation.requestBody?.content?.['application/json']?.schema;

  if (text === '') {
    return operation.requestBody?.required ? `${request} is missing` : undefined;
  }
  if (!schema) {
    return `${request} was sent, but the contract declares no JSON body`;
  }
  let body: unknown;
  try {
    body = JSON.parse(text);
  } catch {
    return `${request} is not JSON`;
  }
  const problems = schemaProblems(schema, body);
  return problems && `${request} does not match the contract: ${problems}`;
}

/** A fetch that answers every call with the response contractResponse makes. */
export function stubContractFetch(...example: Parameters<typeof contractResponse>) {
  const respond = contractResponse(...example);
  return vi.fn<typeof fetch>(() => Promise.resolve(respond()));
}
