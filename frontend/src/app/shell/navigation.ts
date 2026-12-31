import { type Capability, useCan } from '../../shared';

export interface NavigationEntry {
  path: string;
  label: string;
  /** What a worker needs to see the section. Without one, every signed-in worker sees it. */
  capability?: Capability;
}

export const navigation: readonly NavigationEntry[] = [
  { path: '/operations', label: 'Operations', capability: 'OPERATIONS_READ' },
  { path: '/visits', label: 'Visits', capability: 'VISITS_READ' },
  { path: '/aircraft', label: 'Aircraft', capability: 'AIRCRAFT_READ' },
  { path: '/customers', label: 'Customers' },
  { path: '/parking', label: 'Parking', capability: 'PARKING_READ' },
  { path: '/services', label: 'Services', capability: 'SERVICES_READ' },
  { path: '/fleet', label: 'Fleet', capability: 'FLEET_READ' },
  { path: '/fuel', label: 'Fuel', capability: 'FUEL_READ' },
  { path: '/workforce', label: 'Workforce', capability: 'WORKFORCE_READ' },
  { path: '/tasks', label: 'Tasks', capability: 'TASKS_READ' },
  { path: '/administration', label: 'Administration', capability: 'ADMINISTRATION_READ' },
];

/** The sections the signed-in worker may open, in navigation order. */
export function useReadableSections() {
  const can = useCan();
  return navigation.filter(({ capability }) => !capability || can(capability));
}
