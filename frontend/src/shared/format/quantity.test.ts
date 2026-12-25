import { describe, expect, it } from 'vitest';

import { formatIdentifier, formatQuantity } from '../index';

describe('formatQuantity', () => {
  it.each([
    ['12500.000', '12,500.000 gal'],
    ['-12500.125', '-12,500.125 gal'],
    ['0.000', '0.000 gal'],
    ['-0.125', '-0.125 gal'],
    ['999.999', '999.999 gal'],
    ['1000.000', '1,000.000 gal'],
    ['99999999999.999', '99,999,999,999.999 gal'],
    ['-99999999999.999', '-99,999,999,999.999 gal'],
  ])('shows "%s" US gallons as "%s"', (value, shown) => {
    expect(formatQuantity(value, 'US_GALLON')).toBe(shown);
  });

  it.each([
    '',
    '12500',
    '12500.00',
    '12500.0000',
    '.500',
    '12,500.000',
    '1.25e3',
    '1.000e3',
    '+1.000',
    '--1.000',
    ' 1.000',
    '1.000\n',
    'NaN',
    '100000000000.000',
  ])('rejects the quantity "%s"', (value) => {
    expect(() => formatQuantity(value, 'US_GALLON')).toThrow(RangeError);
  });

  it.each(['', 'us_gallon', 'LITER'])('rejects the unit "%s"', (unit) => {
    expect(() => formatQuantity('1.000', unit)).toThrow(RangeError);
  });
});

describe('formatIdentifier', () => {
  it.each(['9007199254740993', 'N123AB', 'TRUCK_1', '007'])(
    'shows "%s" exactly as received',
    (value) => {
      expect(formatIdentifier(value)).toBe(value);
    },
  );
});
