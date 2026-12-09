import { describe, expect, it } from 'vitest';

import { ordersEmptyText, shouldReloadAfterKeywordChange } from '../orders-search';

describe('成交订单搜索（BIZ-39 / BIZ-40）', () => {
  it('有搜索词但没结果时，提示要带上关键词，不能笼统说暂无订单', () => {
    const text = ordersEmptyText('PI-2026-0007');
    expect(text).toContain('没有找到与「PI-2026-0007」匹配的订单');
    expect(text).not.toContain('暂无成交订单记录');
  });

  it('没有搜索词时才提示可以登记订单', () => {
    expect(ordersEmptyText('')).toContain('暂无成交订单记录');
    expect(ordersEmptyText('   ')).toContain('暂无成交订单记录');
  });

  it('清空搜索框（有内容 → 空）要自动重查，恢复正常列表', () => {
    expect(shouldReloadAfterKeywordChange('PI-2026-0007', '')).toBe(true);
    expect(shouldReloadAfterKeywordChange('PI-2026-0007', '   ')).toBe(true);
  });

  it('正常输入 / 本来就没内容时不要每敲一个字就重查', () => {
    expect(shouldReloadAfterKeywordChange('', 'PI')).toBe(false);
    expect(shouldReloadAfterKeywordChange('PI', 'PI-2')).toBe(false);
    expect(shouldReloadAfterKeywordChange('', '')).toBe(false);
  });
});
