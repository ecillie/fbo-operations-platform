import { afterEach, describe, expect, it, vi } from 'vitest';

import { formatCalendarDate, formatDatedInstant, formatInstant, isCalendarDate } from '../index';

const NEW_YORK = 'America/New_York';

afterEach(() => {
  vi.unstubAllEnvs();
});

describe('isCalendarDate', () => {
  it.each(['2026-08-09', '2028-02-29', '0001-01-01'])('accepts "%s"', (value) => {
    expect(isCalendarDate(value)).toBe(true);
  });

  it.each([
    '2026-02-30',
    '2026-02-29',
    '2026-13-01',
    '2026-01-00',
    '0000-01-01',
    '2026-08-09T00:00:00Z',
    'yesterday',
    '',
  ])('refuses "%s"', (value) => {
    expect(isCalendarDate(value)).toBe(false);
  });
});

describe('formatInstant', () => {
  it('shows airport time with its zone abbreviation and Zulu', () => {
    expect(formatInstant('2026-01-15T19:05:00Z', NEW_YORK)).toBe('14:05 EST / 19:05Z');
  });

  it.each([
    ['2026-03-08T06:59:59.999999Z', '01:59 EST / 06:59Z'],
    ['2026-03-08T07:00:00Z', '03:00 EDT / 07:00Z'],
    ['2026-11-01T05:30:00.1Z', '01:30 EDT / 05:30Z'],
    ['2026-11-01T06:30:00.125Z', '01:30 EST / 06:30Z'],
  ])('follows the daylight-saving change at %s', (utc, shown) => {
    expect(formatInstant(utc, NEW_YORK)).toBe(shown);
  });

  it.each([
    ['2027-01-01T03:05:00Z', NEW_YORK, '22:05 EST / 03:05Z (+1 day)'],
    ['2026-12-31T23:05:00Z', 'Asia/Tokyo', '08:05 GMT+9 / 23:05Z (-1 day)'],
  ])('marks a Zulu date that differs from the airport date: %s in %s', (utc, zone, shown) => {
    expect(formatInstant(utc, zone)).toBe(shown);
  });

  it.each([
    ['2026-08-09T05:00:00Z', NEW_YORK, '01:00 EDT / 05:00Z'],
    ['2026-08-09T00:00:00Z', 'UTC', '00:00 UTC / 00:00Z'],
  ])('shows no Zulu date marker when the dates match: %s in %s', (utc, zone, shown) => {
    expect(formatInstant(utc, zone)).toBe(shown);
  });

  it.each([
    '',
    '2026-08-09',
    '2026-08-09T14:03:27',
    '2026-08-09T14:03:27+00:00',
    '2026-08-09T14:03Z',
    '2026-08-09 14:03:27Z',
    '2026-08-09T14:03:27.1234567Z',
    '2026-02-29T14:03:27Z',
    '2026-13-01T14:03:27Z',
    '2026-08-09T24:00:00Z',
    '2026-08-09T14:60:00Z',
    '2026-08-09T14:03:60Z',
  ])('rejects the instant "%s"', (utc) => {
    expect(() => formatInstant(utc, NEW_YORK)).toThrow(RangeError);
  });

  it.each(['', 'Mars/Olympus_Mons', '+05:00', '-0500'])('rejects the time zone "%s"', (zone) => {
    expect(() => formatInstant('2026-08-09T14:03:27Z', zone)).toThrow(RangeError);
  });
});

describe('formatDatedInstant', () => {
  it('puts the airport date before the time', () => {
    expect(formatDatedInstant('2026-08-10T02:03:27.123456Z', NEW_YORK)).toBe(
      'Aug 9, 2026, 22:03 EDT / 02:03Z (+1 day)',
    );
  });

  it.each([
    ['2026-02-29T14:03:27Z', NEW_YORK],
    ['2026-08-09T14:03:27Z', 'Mars/Olympus_Mons'],
    ['2026-08-09T14:03:27Z', '+05:00'],
  ])('rejects "%s" in "%s"', (utc, zone) => {
    expect(() => formatDatedInstant(utc, zone)).toThrow(RangeError);
  });
});

describe('formatCalendarDate', () => {
  it.each(['Pacific/Kiritimati', 'Pacific/Pago_Pago'])(
    'shows the same day on a machine in %s',
    (zone) => {
      vi.stubEnv('TZ', zone);
      // Proves the machine zone moved, so the assertion below is not vacuous.
      expect(new Date(0).getTimezoneOffset()).not.toBe(0);

      expect(formatCalendarDate('2026-08-09')).toBe('Aug 9, 2026');
    },
  );

  it('accepts a leap day', () => {
    expect(formatCalendarDate('2028-02-29')).toBe('Feb 29, 2028');
  });

  it.each([
    '',
    '2026-8-9',
    '08/09/2026',
    '2026-08-09T00:00:00Z',
    '2026-02-29',
    '2026-04-31',
    '2026-00-10',
    '2026-01-00',
    '0000-01-01',
  ])('rejects the date "%s"', (date) => {
    expect(() => formatCalendarDate(date)).toThrow(RangeError);
  });
});
