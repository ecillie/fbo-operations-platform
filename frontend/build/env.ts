import { z } from 'zod';

// The allow-list: every VITE_ variable is compiled into the public bundle, so each one is declared
// here. The app reads none today.
const publicEnvSchema = z.strictObject({});

// Vite sets this itself when an .env file defines NODE_ENV.
const SET_BY_VITE = 'VITE_USER_NODE_ENV';

// The message names variables only, because a rejected value may be a secret.
export function validatePublicEnv(
  env: Record<string, string>,
  schema: z.ZodType = publicEnvSchema,
): void {
  const declared = Object.fromEntries(Object.entries(env).filter(([name]) => name !== SET_BY_VITE));
  const result = schema.safeParse(declared);
  if (result.success) return;

  const problems = result.error.issues.flatMap((issue) => {
    if (issue.code === 'unrecognized_keys') {
      return issue.keys.map((name) => `${name} is not a declared public variable`);
    }
    const name = String(issue.path[0]);
    return [`${name} ${Object.hasOwn(declared, name) ? 'has an invalid value' : 'is missing'}`];
  });
  throw new Error(`Invalid public configuration (see build/env.ts): ${problems.join('; ')}.`);
}
