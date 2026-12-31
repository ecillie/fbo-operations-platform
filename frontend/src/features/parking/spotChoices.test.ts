import { describe, expect, it } from 'vitest';

import type { Schemas } from '../../api';
import { parkingSpot } from '../../shared/testing/parking';
import { spotChoices } from './spotChoices';

type ParkingSpot = Schemas['ParkingSpot'];

function spot(code: string, changes: Partial<ParkingSpot> = {}): ParkingSpot {
  return { ...parkingSpot(code), operationalStatus: 'AVAILABLE', ...changes };
}

/** The same spot as the list for the category answers it. */
function preferred(of: ParkingSpot, rank: number): ParkingSpot {
  return { ...of, preference: { rank, source: 'SPOT', sourceCode: of.code } };
}

const occupied = { occupied: true, available: false };
const closedArea = { available: false };
const outOfService = { operationalStatus: 'OUT_OF_SERVICE', available: false } as const;

function passesOver(
  spots: ParkingSpot[],
  ranked: ParkingSpot[],
  chosen: string,
  currentSpotCode: string | null = null,
) {
  const choices = spotChoices({ spots, ranked, currentSpotCode });
  return choices.find((choice) => choice.spot.code === chosen)?.passesOver;
}

describe('spotChoices order', () => {
  it('lists usable preferred spots by rank and code, then other usable, then blocked', () => {
    const spots = [
      spot('A1', occupied),
      spot('A2'),
      spot('A3'),
      spot('B2'),
      spot('B1'),
      spot('C1'),
    ];
    const ranked = [
      preferred(spots[0], 1),
      preferred(spots[3], 2),
      preferred(spots[4], 2),
      preferred(spots[5], 1),
    ];

    const choices = spotChoices({ spots, ranked, currentSpotCode: null });

    expect(choices.map(({ spot, rank, blocked }) => [spot.code, rank, blocked])).toEqual([
      ['C1', 1, null],
      ['B1', 2, null],
      ['B2', 2, null],
      ['A2', null, null],
      ['A3', null, null],
      ['A1', 1, 'occupied'],
    ]);
    expect(choices[0].spot).toBe(spots[5]);
  });

  it.each([
    ['out of service before area closed', { ...outOfService }, 'out-of-service'],
    ['out of service before occupied', { ...outOfService, occupied: true }, 'out-of-service'],
    ['a closed area', closedArea, 'area-closed'],
    ['another aircraft', occupied, 'occupied'],
  ])('gives one reason for a blocked spot: %s', (_, changes, reason) => {
    const choices = spotChoices({
      spots: [spot('A1', changes)],
      ranked: [],
      currentSpotCode: null,
    });

    expect(choices[0].blocked).toBe(reason);
  });

  it('does not block the spot the aircraft stands on by its own occupancy', () => {
    const spots = [spot('A1'), spot('A2', occupied)];

    const choices = spotChoices({
      spots,
      ranked: [preferred(spots[1], 1)],
      currentSpotCode: 'A2',
    });

    expect(choices.map(({ spot, blocked }) => [spot.code, blocked])).toEqual([
      ['A2', null],
      ['A1', null],
    ]);
  });
});

describe('spotChoices override rule', () => {
  it('passes over a usable preferred spot when the choice is not preferred', () => {
    const spots = [spot('P1'), spot('U1')];

    expect(passesOver(spots, [preferred(spots[0], 1)], 'U1')).toBe('P1');
  });

  it('names the first counting spot by rank and then code', () => {
    const spots = [spot('P1', occupied), spot('P2'), spot('P4'), spot('P3'), spot('U1')];
    const ranked = [
      preferred(spots[0], 1),
      preferred(spots[1], 3),
      preferred(spots[2], 2),
      preferred(spots[3], 2),
    ];

    expect(passesOver(spots, ranked, 'U1')).toBe('P3');
  });

  it('passes over nothing when every preferred spot is blocked', () => {
    const spots = [
      spot('P1', occupied),
      spot('P2', closedArea),
      spot('P3', outOfService),
      spot('U1'),
    ];
    const ranked = spots.slice(0, 3).map((of) => preferred(of, 1));

    expect(passesOver(spots, ranked, 'U1')).toBeNull();
  });

  it.each([
    ['in use by it', occupied],
    ['out of service', { ...outOfService, occupied: true }],
    ['in a closed area', closedArea],
  ])('passes over the preferred spot the aircraft stands on, %s', (_, changes) => {
    const spots = [spot('P1', changes), spot('U1')];

    expect(passesOver(spots, [preferred(spots[0], 1)], 'U1', 'P1')).toBe('P1');
  });

  it('passes over nothing for a lower-ranked choice while a stronger one is usable', () => {
    const spots = [spot('P1'), spot('P2')];
    const ranked = [preferred(spots[0], 1), preferred(spots[1], 2)];

    expect(passesOver(spots, ranked, 'P2')).toBeNull();
  });

  it.each([
    ['preferred', 1],
    ['not preferred', null],
  ])('passes over nothing by keeping the spot the aircraft stands on, %s', (_, rank) => {
    const spots = [spot('P1'), spot('S1', occupied)];
    const ranked = [preferred(spots[0], 1)];
    if (rank !== null) {
      ranked.push(preferred(spots[1], 2));
    }

    expect(passesOver(spots, ranked, 'S1', 'S1')).toBeNull();
  });

  it('passes over nothing when no spot is preferred', () => {
    const spots = [spot('U1'), spot('U2', occupied)];

    expect(passesOver(spots, [], 'U1', 'U2')).toBeNull();
  });
});
