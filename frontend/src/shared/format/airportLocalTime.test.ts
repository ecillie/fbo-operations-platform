import { afterEach, describe, expect, it, vi } from 'vitest';

import { airportLocalToUtc, utcToAirportLocal } from './airportLocalTime';

const NEW_YORK = 'America/New_York';
// Its clocks change by half an hour, from +10:30 to +11:00.
const LORD_HOWE = 'Australia/Lord_Howe';

afterEach(() => {
  vi.unstubAllEnvs();
});

describe('airportLocalToUtc', () => {
  it.each([
    ['2026-01-15T14:05', NEW_YORK, '2026-01-15T19:05:00Z'],
    ['2026-07-01T12:30', NEW_YORK, '2026-07-01T16:30:00Z'],
    ['2026-12-31T22:05', NEW_YORK, '2027-01-01T03:05:00Z'],
    ['2027-01-01T08:05', 'Asia/Tokyo', '2026-12-31T23:05:00Z'],
    ['2026-08-09T00:00', 'UTC', '2026-08-09T00:00:00Z'],
    ['2026-08-09T12:00', 'Asia/Kathmandu', '2026-08-09T06:15:00Z'],
  ])('reads %s as airport time in %s', (local, zone, utc) => {
    expect(airportLocalToUtc(local, zone)).toEqual([utc]);
  });

  it.each(['UTC', 'Asia/Tokyo', 'Pacific/Pago_Pago'])(
    'gives the same moment on a machine in %s',
    (machineZone) => {
      vi.stubEnv('TZ', machineZone);

      expect(airportLocalToUtc('2026-03-08T03:00', NEW_YORK)).toEqual(['2026-03-08T07:00:00Z']);
    },
  );

  it.each([
    ['2026-11-01T01:00', NEW_YORK, ['2026-11-01T05:00:00Z', '2026-11-01T06:00:00Z']],
    ['2026-11-01T01:59', NEW_YORK, ['2026-11-01T05:59:00Z', '2026-11-01T06:59:00Z']],
    ['2026-04-05T01:30', LORD_HOWE, ['2026-04-04T14:30:00Z', '2026-04-04T15:00:00Z']],
    ['2026-04-05T01:59', LORD_HOWE, ['2026-04-04T14:59:00Z', '2026-04-04T15:29:00Z']],
  ])('gives both instants of the repeated time %s in %s', (local, zone, utc) => {
    expect(airportLocalToUtc(local, zone)).toEqual(utc);
  });

  it.each([
    ['2026-03-08T02:00', NEW_YORK],
    ['2026-03-08T02:59', NEW_YORK],
    ['2026-10-04T02:00', LORD_HOWE],
    ['2026-10-04T02:29', LORD_HOWE],
  ])('gives no instant for the skipped time %s in %s', (local, zone) => {
    expect(airportLocalToUtc(local, zone)).toEqual([]);
  });

  it.each([
    ['2026-11-01T00:59', NEW_YORK, '2026-11-01T04:59:00Z'],
    ['2026-11-01T02:00', NEW_YORK, '2026-11-01T07:00:00Z'],
    ['2026-03-08T01:59', NEW_YORK, '2026-03-08T06:59:00Z'],
    ['2026-03-08T03:00', NEW_YORK, '2026-03-08T07:00:00Z'],
    ['2026-04-05T01:29', LORD_HOWE, '2026-04-04T14:29:00Z'],
    ['2026-04-05T02:00', LORD_HOWE, '2026-04-04T15:30:00Z'],
    ['2026-10-04T01:59', LORD_HOWE, '2026-10-03T15:29:00Z'],
    ['2026-10-04T02:30', LORD_HOWE, '2026-10-03T15:30:00Z'],
  ])('gives one instant beside a change, at %s in %s', (local, zone, utc) => {
    expect(airportLocalToUtc(local, zone)).toEqual([utc]);
  });

  it.each([
    '',
    '2026-08-09',
    '2026-08-09 14:03',
    '2026-08-09T14:03:00',
    '2026-08-09T14:03Z',
    '2026-02-29T14:03',
    '2026-13-01T14:03',
    '2026-08-09T24:00',
    '2026-08-09T14:60',
    '0000-01-01T00:00',
  ])('rejects the local time "%s"', (local) => {
    expect(() => airportLocalToUtc(local, NEW_YORK)).toThrow(RangeError);
  });

  it.each(['', 'Mars/Olympus_Mons', '+05:00', '-0500'])('rejects the time zone "%s"', (zone) => {
    expect(() => airportLocalToUtc('2026-08-09T14:03', zone)).toThrow(RangeError);
  });

  it.each([
    ['9999-12-31T19:00', NEW_YORK],
    ['0001-01-01T09:00', 'Asia/Tokyo'],
  ])('rejects %s in %s, whose instant is outside the years 1 to 9999', (local, zone) => {
    const convert = () => airportLocalToUtc(local, zone);

    expect(convert).toThrow(RangeError);
    expect(convert).toThrow(`Shifted out of the years 1 to 9999: "${local}"`);
  });

  // In the year 1 the zones have their local mean time, with seconds.
  it.each([
    ['9999-12-31T18:59', NEW_YORK, '9999-12-31T23:59:00Z'],
    ['9999-12-31T23:59', 'Asia/Tokyo', '9999-12-31T14:59:00Z'],
    ['0001-01-01T00:00', NEW_YORK, '0001-01-01T04:56:02Z'],
    ['0001-01-01T09:19', 'Asia/Tokyo', '0001-01-01T00:00:01Z'],
  ])('reads %s in %s, at an end of the years 1 to 9999', (local, zone, utc) => {
    expect(airportLocalToUtc(local, zone)).toEqual([utc]);
  });
});

describe('utcToAirportLocal', () => {
  it.each([
    ['2026-07-01T16:30:00Z', NEW_YORK, '2026-07-01T12:30'],
    ['2027-01-01T03:05:00Z', NEW_YORK, '2026-12-31T22:05'],
    ['2026-12-31T23:05:00Z', 'Asia/Tokyo', '2027-01-01T08:05'],
    ['2026-03-08T06:59:59.999999Z', NEW_YORK, '2026-03-08T01:59'],
    ['2026-03-08T07:00:00Z', NEW_YORK, '2026-03-08T03:00'],
    ['2026-11-01T05:30:00Z', NEW_YORK, '2026-11-01T01:30'],
    ['2026-11-01T06:30:00Z', NEW_YORK, '2026-11-01T01:30'],
    ['2026-10-03T15:30:00Z', LORD_HOWE, '2026-10-04T02:30'],
  ])('shows %s in %s as %s', (utc, zone, local) => {
    expect(utcToAirportLocal(utc, zone)).toBe(local);
  });

  it.each(['UTC', 'Asia/Tokyo', 'Pacific/Pago_Pago'])(
    'shows the same time on a machine in %s',
    (machineZone) => {
      vi.stubEnv('TZ', machineZone);

      expect(utcToAirportLocal('2026-03-08T07:00:00Z', NEW_YORK)).toBe('2026-03-08T03:00');
    },
  );

  it.each([
    '',
    '2026-08-09T14:03',
    '2026-08-09T14:03:27',
    '2026-08-09T14:03:27+00:00',
    '2026-02-29T14:03:27Z',
    '2026-08-09T24:00:00Z',
  ])('rejects the instant "%s"', (utc) => {
    expect(() => utcToAirportLocal(utc, NEW_YORK)).toThrow(RangeError);
  });

  it.each(['', 'Mars/Olympus_Mons', '+05:00'])('rejects the time zone "%s"', (zone) => {
    expect(() => utcToAirportLocal('2026-08-09T14:03:27Z', zone)).toThrow(RangeError);
  });

  it.each([
    ['0001-01-01T04:56:01Z', NEW_YORK],
    ['9999-12-31T15:00:00Z', 'Asia/Tokyo'],
  ])('rejects %s in %s, whose local time is outside the years 1 to 9999', (utc, zone) => {
    const convert = () => utcToAirportLocal(utc, zone);

    expect(convert).toThrow(RangeError);
    expect(convert).toThrow(`Shifted out of the years 1 to 9999: "${utc}"`);
  });

  it.each([
    ['0001-01-01T04:56:02Z', NEW_YORK, '0001-01-01T00:00'],
    ['0001-01-01T00:00:00Z', 'Asia/Tokyo', '0001-01-01T09:18'],
    ['9999-12-31T23:59:59Z', NEW_YORK, '9999-12-31T18:59'],
    ['9999-12-31T14:59:59Z', 'Asia/Tokyo', '9999-12-31T23:59'],
  ])('shows %s in %s as %s, at an end of the years 1 to 9999', (utc, zone, local) => {
    expect(utcToAirportLocal(utc, zone)).toBe(local);
  });
});
