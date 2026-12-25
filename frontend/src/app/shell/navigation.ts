export interface NavigationEntry {
  path: string;
  label: string;
}

export const navigation: readonly NavigationEntry[] = [
  { path: '/operations', label: 'Operations' },
  { path: '/aircraft', label: 'Aircraft' },
  { path: '/customers', label: 'Customers' },
  { path: '/parking', label: 'Parking' },
  { path: '/services', label: 'Services' },
  { path: '/fleet', label: 'Fleet' },
  { path: '/fuel', label: 'Fuel' },
  { path: '/workforce', label: 'Workforce' },
  { path: '/tasks', label: 'Tasks' },
  { path: '/administration', label: 'Administration' },
];
