// The rule of the API for a tail number, after trimming and in capitals.
const TAIL_NUMBER = /^[A-Z0-9][A-Z0-9-]{1,11}$/;

/** The tail number as the API takes it, and whether it is one. */
export function parseTailNumber(input: string) {
  const value = input.trim().toUpperCase();
  return { value, valid: TAIL_NUMBER.test(value) };
}
