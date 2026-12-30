// Formatters for the time types in docs/api-contract.md. Bad input throws: Date would otherwise
// roll an impossible day over, or read a zoneless time in the machine's own zone.

const INSTANT = /^(\d{4}-\d{2}-\d{2})T([01]\d|2[0-3]):([0-5]\d):[0-5]\d(?:\.\d{1,6})?Z$/;
const CALENDAR_DATE = /^\d{4}-\d{2}-\d{2}$/;

const midnightUtc = (date: string) => new Date(`${date}T00:00:00Z`);

// Whether a text is a real day written as YYYY-MM-DD. Never throws.
export function isCalendarDate(value: string): boolean {
  // Intl would show the year 0 as the year 1.
  if (!CALENDAR_DATE.test(value) || value.startsWith('0000')) {
    return false;
  }
  const midnight = midnightUtc(value);
  // An impossible day such as February 30 is an invalid Date or rolls over to another day.
  return !Number.isNaN(midnight.getTime()) && midnight.toISOString().startsWith(value);
}

// Midnight UTC of a YYYY-MM-DD date.
function parseDate(date: string): Date {
  if (!isCalendarDate(date)) {
    throw new RangeError(`Not a calendar date: "${date}"`);
  }
  return midnightUtc(date);
}

// A UTC instant as airport time with Zulu beside it, such as "14:05 EST / 19:05Z".
export function formatInstant(utc: string, timeZone: string): string {
  const match = INSTANT.exec(utc);
  if (!match) {
    throw new RangeError(`Not a UTC instant: "${utc}"`);
  }
  const [, date, hour, minute] = match;
  const instant = parseDate(date);
  instant.setUTCHours(Number(hour), Number(minute));
  // Intl reads a missing zone as the machine's, and may accept a bare offset such as "+05:00".
  if (!timeZone || /^[+-]/.test(timeZone)) {
    throw new RangeError(`Not an IANA time zone: "${timeZone}"`);
  }
  const parts = new Intl.DateTimeFormat('en-US', {
    timeZone,
    hourCycle: 'h23',
    day: 'numeric',
    hour: '2-digit',
    minute: '2-digit',
    timeZoneName: 'short',
  }).formatToParts(instant);
  const part = (type: Intl.DateTimeFormatPartTypes) =>
    parts.find((candidate) => candidate.type === type)?.value ?? '';

  const local = `${part('hour')}:${part('minute')}`;
  const zulu = `${hour}:${minute}`;
  let dayShift = '';
  if (Number(part('day')) !== instant.getUTCDate()) {
    // No offset reaches 24 hours, so across two dates the earlier clock time is the later day.
    dayShift = zulu < local ? ' (+1 day)' : ' (-1 day)';
  }
  return `${local} ${part('timeZoneName')} / ${zulu}Z${dayShift}`;
}

// formatInstant with its airport date, for a time that may be days old, such as
// "Aug 9, 2026, 22:03 EDT / 02:03Z (+1 day)".
export function formatDatedInstant(utc: string, timeZone: string): string {
  // First, because it rejects input that Date and Intl would accept.
  const time = formatInstant(utc, timeZone);
  const date = new Intl.DateTimeFormat('en-US', { timeZone, dateStyle: 'medium' }).format(
    new Date(utc),
  );
  return `${date}, ${time}`;
}

// A calendar date as that same day, such as "Aug 9, 2026", whatever zone the machine is in.
export function formatCalendarDate(date: string): string {
  return new Intl.DateTimeFormat('en-US', { timeZone: 'UTC', dateStyle: 'medium' }).format(
    parseDate(date),
  );
}
