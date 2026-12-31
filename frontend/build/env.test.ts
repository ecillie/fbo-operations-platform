import { describe, expect, it } from 'vitest';
import { z } from 'zod';

import { validatePublicEnv } from './env';

// No variable is declared today, so these rules are proved against a sample allow-list.
const sample = z.strictObject({
  VITE_REQUIRED: z.enum(['on', 'off']),
  VITE_OPTIONAL: z.string().optional(),
});

function failure(env: Record<string, string>, schema?: z.ZodType): string {
  try {
    validatePublicEnv(env, schema);
  } catch (error) {
    return String(error);
  }
  throw new Error('expected the configuration to be rejected');
}

describe('validatePublicEnv', () => {
  it('accepts an empty environment', () => {
    expect(() => {
      validatePublicEnv({});
    }).not.toThrow();
  });

  it('accepts declared values', () => {
    expect(() => {
      validatePublicEnv({ VITE_REQUIRED: 'on' }, sample);
    }).not.toThrow();
  });

  it.each(['development', 'production', 'test'])('accepts the Node mode %s set by Vite', (mode) => {
    expect(() => {
      validatePublicEnv({ VITE_USER_NODE_ENV: mode });
    }).not.toThrow();
  });

  it('rejects any other Node mode value without printing it', () => {
    const message = failure({ VITE_USER_NODE_ENV: 'hunter2' });

    expect(message).toContain('NODE_ENV in an .env file has an invalid value');
    expect(message).not.toContain('hunter2');
  });

  it('names every undeclared variable without printing its value', () => {
    const message = failure({ VITE_SECRET: 'hunter2', VITE_TOKEN: 'swordfish' });

    expect(message).toContain('VITE_SECRET is not a declared public variable');
    expect(message).toContain('VITE_TOKEN is not a declared public variable');
    expect(message).not.toMatch(/hunter2|swordfish/);
  });

  it('names a variable with a bad value without printing the value', () => {
    const message = failure({ VITE_REQUIRED: 'hunter2' }, sample);

    expect(message).toContain('VITE_REQUIRED has an invalid value');
    expect(message).not.toContain('hunter2');
  });

  it('names a missing required variable', () => {
    expect(failure({}, sample)).toContain('VITE_REQUIRED is missing');
  });
});
