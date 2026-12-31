import type { Schemas } from '../../api';

type ParkingSpot = Schemas['ParkingSpot'];

export type SpotBlock = 'out-of-service' | 'area-closed' | 'occupied';

export type SpotChoice = {
  spot: ParkingSpot;
  /** The spot's preference rank for the category, the lower the stronger; null when not preferred. */
  rank: number | null;
  blocked: SpotBlock | null;
  /** The preferred spot this choice passes over, so choosing it needs an override reason. */
  passesOver: string | null;
};

/** Why the spot cannot be chosen. The aircraft's own occupancy does not block the spot it stands on. */
function blockOf(spot: ParkingSpot, currentSpotCode: string | null): SpotBlock | null {
  if (spot.operationalStatus === 'OUT_OF_SERVICE') {
    return 'out-of-service';
  }
  // The list has no area field: a free spot in service is unavailable only in a closed area.
  if (!spot.available && !spot.occupied) {
    return 'area-closed';
  }
  return spot.occupied && spot.code !== currentSpotCode ? 'occupied' : null;
}

/** Usable preferred spots, then the other usable spots, then the blocked ones. */
function groupOf({ rank, blocked }: SpotChoice) {
  if (blocked) {
    return 2;
  }
  return rank === null ? 1 : 0;
}

function byRankThenCode(first: SpotChoice, second: SpotChoice) {
  return (first.rank ?? 0) - (second.rank ?? 0) || first.spot.code.localeCompare(second.spot.code);
}

/**
 * The spots in the order to offer them. `ranked` is the list for the aircraft's category and
 * `currentSpotCode` the spot it stands on. `passesOver` follows the server's override rule,
 * `DefaultParkingService.passesOverPreferredSpot`; the server still decides.
 */
export function spotChoices({
  spots,
  ranked,
  currentSpotCode,
}: {
  spots: ParkingSpot[];
  ranked: ParkingSpot[];
  currentSpotCode: string | null;
}): SpotChoice[] {
  const ranks = new Map(ranked.map((spot) => [spot.code, spot.preference?.rank ?? null]));
  const choices: SpotChoice[] = spots.map((spot) => ({
    spot,
    rank: ranks.get(spot.code) ?? null,
    blocked: blockOf(spot, currentSpotCode),
    passesOver: null,
  }));
  // The spot the aircraft stands on counts even when it is out of service or its area is closed.
  const [strongest] = choices
    .filter(
      ({ spot, rank, blocked }) => rank !== null && (!blocked || spot.code === currentSpotCode),
    )
    .sort(byRankThenCode);
  const passedOver = strongest?.spot.code ?? null;

  return choices
    .map((choice) => ({
      ...choice,
      passesOver: choice.rank === null && choice.spot.code !== currentSpotCode ? passedOver : null,
    }))
    .sort(
      (first, second) =>
        groupOf(first) - groupOf(second) ||
        // Only usable preferred spots are ordered by rank.
        (groupOf(first) === 0
          ? byRankThenCode(first, second)
          : first.spot.code.localeCompare(second.spot.code)),
    );
}
