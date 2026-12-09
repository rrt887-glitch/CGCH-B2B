import { describe, expect, it } from 'vitest';

import { searchCommands } from '../command-items';

/** 按页面实际名称搜索，必须能命中且跳到正确的页签（BIZ-34 / BIZ-35 / BIZ-36） */
function firstMatch(q: string) {
  return searchCommands(q).find((c) => c.path === '/v3/crm');
}

describe('快捷跳转：客户 CRM 页面名称与页签', () => {
  it.each([
    ['客户跟进', ['pipeline']],
    ['客户公海', ['pool']],
    ['成交订单', ['order']],
  ])('搜索「%s」能命中工作台页面，且 tab 是工作台支持的 key', (q, expectedTabs) => {
    const hit = firstMatch(q);
    expect(hit, `搜索「${q}」应命中 /v3/crm 的条目`).toBeTruthy();
    expect(expectedTabs).toContain(String(hit!.query?.tab));
  });

  it('搜索「客户查重」跳到公海并直接打开查重子视图', () => {
    const hit = firstMatch('客户查重');
    expect(hit).toBeTruthy();
    expect(hit!.query).toMatchObject({ tab: 'pool', view: 'dedup' });
  });

  it('公海客户不能再用旧的 customer-pool key（工作台不识别，会停在客户跟进）', () => {
    const hit = searchCommands('公海客户').find((c) => c.path === '/v3/crm');
    expect(hit!.query?.tab).toBe('pool');
  });

  it('页面实际名称都写进了关键词，能搜到（BIZ-36）', () => {
    for (const q of ['客户跟进', '客户公海', '成交订单', '客户查重']) {
      expect(searchCommands(q).length, `搜索「${q}」不应为空`).toBeGreaterThan(0);
    }
  });
});
