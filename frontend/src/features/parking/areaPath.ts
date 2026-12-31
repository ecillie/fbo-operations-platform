import type { Schemas } from '../../api';

/** The full path of an area, or its code when the tree does not hold it. */
export function areaPath(areas: Schemas['ParkingArea'][], code: string): string {
  const find = (level: Schemas['ParkingArea'][], above: string): string | undefined => {
    for (const area of level) {
      const path = above + area.name;
      const found = area.code === code ? path : find(area.children, `${path} / `);
      if (found) {
        return found;
      }
    }
    return undefined;
  };
  return find(areas, '') ?? code;
}
