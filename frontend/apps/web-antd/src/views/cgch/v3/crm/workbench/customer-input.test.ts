import { describe, expect, it } from 'vitest';

import {
  findDuplicateCustomers,
  isValidEmail,
  isValidPhone,
  normalizePhone,
} from './customer-input';

describe('customer input validation', () => {
  it('accepts common emails and rejects malformed ones', () => {
    expect(isValidEmail('buyer@company.com')).toBe(true);
    expect(isValidEmail('first.last+tag@sub.company.co.uk')).toBe(true);
    expect(isValidEmail('')).toBe(true);
    expect(isValidEmail(undefined)).toBe(true);
    expect(isValidEmail('not-an-email')).toBe(false);
    expect(isValidEmail('a@b')).toBe(false);
    expect(isValidEmail('a b@company.com')).toBe(false);
  });

  it('accepts international phone formats and rejects text', () => {
    expect(isValidPhone('+49 151 23456789')).toBe(true);
    expect(isValidPhone('+1 (415) 555-0199')).toBe(true);
    expect(isValidPhone('13800138000')).toBe(true);
    expect(isValidPhone('')).toBe(true);
    expect(isValidPhone('abc')).toBe(false);
    expect(isValidPhone('123')).toBe(false);
    expect(isValidPhone('+49 151 2345 6789 ext 12')).toBe(false);
  });

  it('normalizes phone digits for comparison', () => {
    expect(normalizePhone('+49 151-2345 6789')).toBe('4915123456789');
    expect(normalizePhone(undefined)).toBe('');
  });

  it('finds duplicates by email, phone, name and company', () => {
    const list = [
      {
        id: 1,
        name: 'Meta',
        companyName: 'Facebookmail',
        email: 'security@facebookmail.com',
        whatsapp: '+1 415 555 0199',
      },
      {
        id: 2,
        name: 'Anna',
        companyName: 'Nordic Home GmbH',
        email: 'anna@nordic.de',
        whatsapp: '+49 151 23456789',
      },
    ];
    expect(
      findDuplicateCustomers(list, { email: 'SECURITY@facebookmail.com' }),
    ).toHaveLength(1);
    expect(
      findDuplicateCustomers(list, {
        name: 'Different person',
        whatsapp: '+49 (151) 2345-6789',
      }),
    ).toHaveLength(1);
    expect(findDuplicateCustomers(list, { name: 'anna' })).toHaveLength(1);
    expect(
      findDuplicateCustomers(list, { companyName: 'nordic home gmbh' }),
    ).toHaveLength(1);
    expect(findDuplicateCustomers(list, { name: 'Nobody' })).toHaveLength(0);
    expect(findDuplicateCustomers(list, {})).toHaveLength(0);
  });

  it('caps duplicate hints at three and ignores short phone fragments', () => {
    const list = Array.from({ length: 5 }, (_, i) => ({
      id: i + 1,
      name: `Same ${i}`,
      companyName: 'Same Co',
    }));
    expect(findDuplicateCustomers(list, { companyName: 'Same Co' })).toHaveLength(
      3,
    );
    expect(
      findDuplicateCustomers(
        [{ id: 9, whatsapp: '123456' }],
        { whatsapp: '123' },
      ),
    ).toHaveLength(0);
  });
});
