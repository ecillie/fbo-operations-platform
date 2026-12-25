import { z } from 'zod';

// The allow-list: every VITE_ variable is compiled into the public bundle, so each one is declared
// here and on `ImportMetaEnv` in src/vite-env.d.ts. The app reads none today.
const publicEnvSchema = z.strictObject({});

// Vite sets this itself when an .env file defines NODE_ENV, so only a Node mode is exempt.
const SET_BY_VITE = 'VITE_USER_NODE_ENV';
const NODE_MODES = new Set(['development', 'production', 'test']);

// The message names variables only, because a rejected value may be a secret.
export function validatePublicEnv(
  env: Record<string, string>,
  schema: z.ZodType = publicEnvSchema,
): void {
  const { [SET_BY_VITE]: nodeMode, ...declared } = env;
  const result = schema.safeParse(declared);
  const problems = (result.error?.issues ?? []).flatMap((issue) => {
    if (issue.code === 'unrecognized_keys') {
      return issue.keys.map((name) => `${name} is not a declared public variable`);
    }
    const name = String(issue.path[0]);
    return [`${name} ${Object.hasOwn(declared, name) ? 'has an invalid value' : 'is missing'}`];
  });
  if (nodeMode !== undefined && !NODE_MODES.has(nodeMode)) {
    problems.push('NODE_ENV in an .env file has an invalid value');
  }
  if (problems.length === 0) return;
  throw new Error(`Invalid public configuration (see build/env.ts): ${problems.join('; ')}.`);
}
