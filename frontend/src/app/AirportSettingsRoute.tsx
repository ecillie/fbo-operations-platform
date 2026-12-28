import { AirportSettingsPage } from '../features/airport-settings';
import { useSession } from './session/session';

export function AirportSettingsRoute() {
  return <AirportSettingsPage client={useSession().api} />;
}
