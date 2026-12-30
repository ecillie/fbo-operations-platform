const LOCAL_HOSTS = ['localhost', '127.0.0.1', '[::1]'];

// The address `pnpm demo:data` fills. The host has to match whole, because a foreign name can
// contain a local one.
export function demoAddress(value: string | undefined): string {
  const address = value || 'http://localhost:5173';
  if (!URL.canParse(address) || !LOCAL_HOSTS.includes(new URL(address).hostname)) {
    throw new Error(`Demo data goes only to a local app, not to FBO_DEMO_URL=${address}`);
  }
  return address;
}
