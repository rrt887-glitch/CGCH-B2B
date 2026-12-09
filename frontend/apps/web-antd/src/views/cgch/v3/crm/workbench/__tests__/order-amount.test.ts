import { describe, expect, it } from 'vitest';

import { parseOrderAmount } from '../order-amount';

describe('成交订单金额校验（BIZ-41）', () => {
  it('正常金额通过', () => {
    expect(parseOrderAmount('5000')).toMatchObject({ ok: true, value: 5000 });
    expect(parseOrderAmount(' 18500.50 ')).toMatchObject({ ok: true, value: 18500.5 });
  });

  it('错误格式（200.00.00）必须报错，不能静默恢复成旧值', () => {
    const r = parseOrderAmount('200.00.00');
    expect(r.ok).toBe(false);
    expect(r.error).toContain('格式不正确');
  });

  it('负数必须报错，不能被夹成 0', () => {
    const r = parseOrderAmount('-100');
    expect(r.ok).toBe(false);
    expect(r.error).toContain('不能是负数');
  });

  it('0 金额报错（成交订单金额必须大于 0）', () => {
    const r = parseOrderAmount('0');
    expect(r.ok).toBe(false);
    expect(r.error).toContain('大于 0');
  });

  it('超过两位小数报错', () => {
    const r = parseOrderAmount('18500.555');
    expect(r.ok).toBe(false);
    expect(r.error).toContain('两位小数');
  });

  it('空值、逗号分隔、带空格都报错', () => {
    expect(parseOrderAmount('')).toMatchObject({ ok: false });
    expect(parseOrderAmount('1,000').ok).toBe(false);
    expect(parseOrderAmount('12 34').ok).toBe(false);
  });
});
