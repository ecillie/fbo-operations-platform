// @vitest-environment node
import { describe, expect, it } from 'vitest';

import { demoAddress } from './demoAddress';

describe('demoAddress', () => {
  it.each([undefined, ''])('gives the default address for %j', (value) => {
    expect(demoAddress(value)).toBe('http://localhost:5173');
  });

  it.each(['http://localhost:4173', 'http://127.0.0.1:5173', 'http://[::1]:5173'])(
    'accepts the local address %s',
    (value) => {
      expect(demoAddress(value)).toBe(value);
    },
  );

  it.each([
    ['a foreign host', 'https://fbo.example.com'],
    ['a foreign host that starts with a local name', 'http://localhost.example.com:5173'],
    ['a foreign host after a local user name', 'http://localhost@example.com'],
    ['a text that is no address', 'not an address'],
  ])('refuses %s', (_case, value) => {
    expect(() => demoAddress(value)).toThrow(
      `Demo data goes only to a local app, not to FBO_DEMO_URL=${value}`,
    );
  });
});
