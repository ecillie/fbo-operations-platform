// Formatters for the quantity and identifier types in docs/api-contract.md. Both stay strings, since
// a JavaScript number would lose digits. A quantity outside the contract throws.

// A NUMERIC(14,3) value: at most 11 integer digits and exactly 3 fraction digits.
const QUANTITY = /^(-?)(\d{1,11})\.(\d{3})$/;

// A quantity with grouped digits and its unit, such as "12,500.000 gal".
export function formatQuantity(value: string, unit: string): string {
  const match = QUANTITY.exec(value);
  if (!match) {
    throw new RangeError(`Not a quantity: "${value}"`);
  }
  if (unit !== 'US_GALLON') {
    throw new RangeError(`Not a quantity unit: "${unit}"`);
  }
  const [, sign, integer, fraction] = match;
  return `${sign}${integer.replace(/\B(?=(\d{3})+$)/g, ',')}.${fraction} gal`;
}

// A generated ID or natural identifier, such as a tail number: shown exactly as received.
export function formatIdentifier(value: string): string {
  return value;
}
