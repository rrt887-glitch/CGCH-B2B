import { describe, expect, it } from 'vitest';

import {
  analyzeCustomerHealth,
  corporateDomain,
  countryFlag,
  countryFromPhoneDigits,
  detectSuggestedFollowUpDate,
  extractDealHintsFromTexts,
  extractStructuredLeadFromChat,
  formatDealMoney,
  getBuyerLocalClock,
  parseDealBoard,
  serializeDealBoard,
  sumAmountsToUsd,
  toUsdAmount,
} from './deal-meta';

describe('CRM foreign-trade deal-meta engine', () => {
  it('round-trips 4-grid DealBoard and collision hint inside remark', () => {
    const encoded = serializeDealBoard({
      currency: 'EUR',
      amount: 24500,
      productQty: '高速吹风机 · 2,000 pcs',
      quoteTerms: 'FOB Ningbo €12.25',
      sampleInfo: 'DHL 5829103812',
      archived: true,
      lostReason: '买家采购计划推迟',
      collisionHint: '域名 nordic.de 另有客户 Anna（王经理）',
      note: '偏好深空灰礼盒包装',
    });

    const parsed = parseDealBoard(encoded);
    expect(parsed.currency).toBe('EUR');
    expect(parsed.amount).toBe(24500);
    expect(parsed.productQty).toBe('高速吹风机 · 2,000 pcs');
    expect(parsed.quoteTerms).toBe('FOB Ningbo €12.25');
    expect(parsed.sampleInfo).toBe('DHL 5829103812');
    expect(parsed.archived).toBe(true);
    expect(parsed.lostReason).toBe('买家采购计划推迟');
    expect(parsed.collisionHint).toContain('nordic.de');
    expect(parsed.note).toBe('偏好深空灰礼盒包装');
  });

  it('formats foreign-trade currencies and converts to USD summary', () => {
    expect(formatDealMoney(18500, 'USD')).toBe('$18,500');
    expect(formatDealMoney(1200.5, 'EUR')).toBe('€1,200.5');
    expect(toUsdAmount(10000, 'EUR')).toBeGreaterThan(10000);
    // 后端 amountsByStage / amountsTotal 按币种分组，前端统一折算 USD 后汇总
    expect(sumAmountsToUsd({ USD: 100, CNY: 1000, EUR: 50 })).toBe(294);
    expect(sumAmountsToUsd({})).toBe(0);
    expect(sumAmountsToUsd(undefined)).toBe(0);
  });

  it('computes country flags, local clocks, and corporate domains', () => {
    expect(countryFlag('US')).toBe('🇺🇸');
    const clock = getBuyerLocalClock('DE', new Date('2026-06-15T12:00:00Z'));
    expect(clock?.period).toBe('day');
    expect(corporateDomain('buyer@gmail.com')).toBeUndefined();
    expect(corporateDomain('purchasing@nordic-tools.de')).toBe('nordic-tools.de');
  });

  it('extracts quote terms, MOQ quantities, and courier numbers from chat text', () => {
    const hints = extractDealHintsFromTexts([
      'Hi, our target order is 2,000 pcs with custom logo.',
      'We quoted FOB Shenzhen $18.50, total $37,000.',
      'Sample shipped via DHL 9988776655.',
    ]);
    expect(hints.productQty).toContain('2,000 pcs');
    expect(hints.quoteTerms).toContain('FOB');
    expect(hints.amount).toBe(37000);
    expect(hints.sampleInfo).toContain('DHL');
  });

  it('flags overdue reminders and respects clearedNextTime cleanly', () => {
    const overdue = analyzeCustomerHealth({
      stage: 2,
      contactNextTime: '2020-01-01T10:00:00Z',
    });
    expect(overdue.overdueDays).toBeGreaterThan(0);
    expect(overdue.nextTone).toBe('red');

    const clearedBoard = parseDealBoard(
      serializeDealBoard({
        currency: 'USD',
        productQty: '',
        quoteTerms: '',
        sampleInfo: '',
        note: '',
        clearedNextTime: '2020-01-01',
      }),
    );
    const afterClear = analyzeCustomerHealth(
      { stage: 2, contactNextTime: '2020-01-01T10:00:00Z' },
      clearedBoard,
    );
    expect(afterClear.overdueDays).toBe(0);
    expect(afterClear.nextLabel).toBe('');
  });

  it('parses structured buyer lead form and calling codes from chat messages', () => {
    expect(countryFromPhoneDigits('14692281278')).toBe('US');
    expect(countryFromPhoneDigits('+44 7900 000111')).toBe('GB');

    const lead = extractStructuredLeadFromChat(
      [
        'Full Name: Angela Pruitt',
        'Country: USA',
        'Email: angelapruitt@hotmail.com',
        'WhatsApp Number: +1 4692281278',
        'Product of Interest: Hair growth cap',
        'Purchase Quantity: 500 units',
        'Purchase Requirements: Custom logo; shipment required within two weeks',
      ].join('\n'),
    );
    expect(lead.name).toBe('Angela Pruitt');
    expect(lead.countryCode).toBe('US');
    expect(lead.email).toBe('angelapruitt@hotmail.com');
    expect(lead.phone).toBe('+14692281278');
    expect(lead.product).toBe('Hair growth cap');
    expect(lead.quantity).toBe('500 units');
    expect(lead.requirements).toContain('Custom logo');
  });

  it('detects buyer follow-up dates while ignoring order lead-time phrases', () => {
    const base = '2026-12-01T09:00:00+08:00'; // Tuesday
    const mon = detectSuggestedFollowUpDate(
      'I will check with my partner next Monday and confirm.',
      base,
    );
    expect(mon?.dateStr).toBe('2026-12-07');

    const rel = detectSuggestedFollowUpDate('Please ping me in 3 days', base);
    expect(rel?.dateStr).toBe('2026-12-04');

    const zh = detectSuggestedFollowUpDate('我明天跟合伙人确认后回复你', base);
    expect(zh?.dateStr).toBe('2026-12-02');

    // Shipping requirement "within two weeks" should NOT false-trigger a follow-up date
    expect(
      detectSuggestedFollowUpDate(
        'Purchase Requirements: Custom logo; shipment required within two weeks',
        base,
      ),
    ).toBeUndefined();
  });
});
