// Conversions between the value of a datetime-local input, read as airport time, and the UTC
// instants in docs/api-contract.md. Bad input throws RangeError, as in dateTime.ts.

const LOCAL = /^\d{4}-\d{2}-\d{2}T(?:[01]\d|2[0-3]):[0-5]\d$/;
const INSTANT = /^(\d{4}-\d{2}-\d{2}T(?:[01]\d|2[0-3]):[0-5]\d:[0-5]\d)(?:\.\d{1,6})?Z$/;
const OFFSET = /^GMT(?:([+-])(\d{2}):(\d{2})(?::(\d{2}))?)?$/;

const DAY_MS = 24 * 60 * 60 * 1000;

// The time is outside the years 1 to 9999, by itself or once the zone shifts it. Other bad input
// throws a plain RangeError, because another year does not help there.
export class AirportTimeError extends RangeError {}

// Writes the moment that `time` converts to. Near the ends of the calendar the zone can shift it
// into the year 0 or into a year of more than four digits, which no input or request accepts.
function toIso(ms: number, time: string): string {
  const iso = new Date(ms).toISOString();
  if (!/^\d{4}-/.test(iso) || iso.startsWith('0000')) {
    throw new AirportTimeError(`Shifted out of the years 1 to 9999: "${time}"`);
  }
  return iso;
}

// Reads a date and time as if it were UTC, in milliseconds since the epoch.
function parseAsUtc(dateTime: string): number {
  const ms = Date.parse(`${dateTime}Z`);
  // An impossible day rolls over.
  if (Number.isNaN(ms) || !new Date(ms).toISOString().startsWith(dateTime)) {
    throw new RangeError(`Not a calendar date and time: "${dateTime}"`);
  }
  if (dateTime.startsWith('0000')) {
    throw new AirportTimeError(`Not in the years 1 to 9999: "${dateTime}"`);
  }
  return ms;
}

// How far the zone's clocks are ahead of UTC at a given moment, in milliseconds.
function offsetReader(timeZone: string): (ms: number) => number {
  // Intl reads a missing zone as the machine's, and may accept a bare offset such as "+05:00".
  if (!timeZone || /^[+-]/.test(timeZone)) {
    throw new RangeError(`Not an IANA time zone: "${timeZone}"`);
  }
  const format = new Intl.DateTimeFormat('en-US', { timeZone, timeZoneName: 'longOffset' });
  return (ms) => {
    const name = format.formatToParts(ms).find((part) => part.type === 'timeZoneName')?.value;
    const [, sign, hours = 0, minutes = 0, seconds = 0] = OFFSET.exec(name ?? '') ?? [];
    const size = (Number(hours) * 3600 + Number(minutes) * 60 + Number(seconds)) * 1000;
    return sign === '-' ? -size : size;
  };
}

// The UTC instants at which the airport's clocks show a time such as "2026-07-01T12:30": one,
// none for a time that daylight saving skips, or two, earlier first, for a time it repeats.
export function airportLocalToUtc(local: string, timeZone: string): string[] {
  if (!LOCAL.test(local)) {
    throw new RangeError(`Not a local date and time: "${local}"`);
  }
  const wall = parseAsUtc(local);
  const offsetAt = offsetReader(timeZone);
  // No offset reaches 24 hours, so these two see both sides of a change near the time.
  const offsets = new Set([offsetAt(wall - DAY_MS), offsetAt(wall + DAY_MS)]);
  return [...offsets]
    .filter((offset) => offsetAt(wall - offset) === offset)
    .map((offset) => wall - offset)
    .sort((a, b) => a - b)
    .map((ms) => toIso(ms, local).replace('.000Z', 'Z'));
}

// The value a datetime-local input shows for a UTC instant, in airport time to the minute.
export function utcToAirportLocal(utc: string, timeZone: string): string {
  const match = INSTANT.exec(utc);
  if (!match) {
    throw new RangeError(`Not a UTC instant: "${utc}"`);
  }
  const ms = parseAsUtc(match[1]);
  const offsetAt = offsetReader(timeZone);
  return toIso(ms + offsetAt(ms), utc).slice(0, 16);
}
