import type { ReactNode } from 'react';

import { type Capability, useCan } from '../../shared';
import { ForbiddenPage } from '../boundaries/BoundaryPages';

/** Shows the forbidden screen, at the same address, to a worker without the capability. */
export function RequireCapability({
  capability,
  children,
}: {
  capability: Capability;
  children: ReactNode;
}) {
  const can = useCan();
  return can(capability) ? children : <ForbiddenPage />;
}
