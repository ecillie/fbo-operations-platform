import { Ajv } from 'ajv';
import { vi } from 'vitest';
import { parse } from 'yaml';

import contractSource from '../../../../contracts/openapi/v1.yaml?raw';

type Method = 'get' | 'put' | 'post';

interface ResponseObject {
  $ref?: string;
  content?: { 'application/json'?: { schema: object } };
}

interface Contract {
  openapi: string;
  paths: Record<string, Partial<Record<Method, { responses: Record<string, ResponseObject> }>>>;
  components: { responses: Record<string, ResponseObject> };
}

export const contract = parse(contractSource) as Contract;

// Not strict, to accept OpenAPI's own keywords. Formats go unchecked: the contract's timestamps
// also carry a pattern.
const ajv = new Ajv({ strict: false, validateFormats: false, allErrors: true });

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
 * A fetch that answers every call with `body`, after checking it against the contract's schema for
 * that operation and status. Leave `body` out for a response the contract gives no body.
 * `extraHeaders` go on the response unchecked.
 */
export function stubContractFetch(
  path: string,
  method: Method,
  status: number,
  body?: unknown,
  extraHeaders: Record<string, string> = {},
) {
  const schema = findResponse(path, method, status).content?.['application/json']?.schema;
  const example = `The example for ${method} ${path} ${status}`;

  if (schema) {
    // The components travel with the schema so that its "#/components/..." references resolve.
    const validate = ajv.compile({ ...schema, components: contract.components });
    if (!validate(body)) {
      const problems = ajv.errorsText(validate.errors, { dataVar: 'body' });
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
  return vi.fn<typeof fetch>(() => Promise.resolve(new Response(payload, { status, headers })));
}
