import { createContext, type ReactNode, useContext } from 'react';

// `shared` cannot import the contract types. The type check fails where the app hands the session's
// capabilities to the provider, if the contract adds one that is missing here.
export type Capability =
  | 'ADMINISTRATION_READ'
  | 'ADMINISTRATION_WRITE'
  | 'AIRCRAFT_READ'
  | 'AIRCRAFT_WRITE'
  | 'PARKING_READ'
  | 'PARKING_WRITE'
  | 'VISITS_READ'
  | 'VISITS_WRITE'
  | 'SERVICES_READ'
  | 'SERVICES_WRITE'
  | 'FLEET_READ'
  | 'FLEET_WRITE'
  | 'FUEL_READ'
  | 'FUEL_WRITE'
  | 'WORKFORCE_READ'
  | 'WORKFORCE_WRITE'
  | 'TASKS_READ'
  | 'TASKS_WRITE'
  | 'OPERATIONS_READ';

const CapabilitiesContext = createContext<readonly Capability[] | undefined>(undefined);

export function CapabilitiesProvider({
  capabilities,
  children,
}: {
  capabilities: readonly Capability[];
  children: ReactNode;
}) {
  return (
    <CapabilitiesContext.Provider value={capabilities}>{children}</CapabilitiesContext.Provider>
  );
}

/**
 * Whether the signed-in worker has a capability. It only decides what to show: the backend
 * authorizes.
 */
export function useCan() {
  const capabilities = useContext(CapabilitiesContext);
  if (!capabilities) {
    throw new Error('useCan needs a CapabilitiesProvider above it');
  }
  return (capability: Capability) => capabilities.includes(capability);
}
