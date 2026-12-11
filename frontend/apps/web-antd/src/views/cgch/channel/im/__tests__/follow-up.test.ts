import { describe, expect, it } from 'vitest';

import { followUpSummaryText } from '../follow-up';

describe('最近跟进卡片文案（CONV-03）', () => {
  it('有内容时显示内容', () => {
    expect(followUpSummaryText('客户要求下周寄样', '2026-12-07T10:48:00')).toBe('客户要求下周寄样');
  });

  it('有时间但没内容时，不能再说「暂无跟进记录」', () => {
    const text = followUpSummaryText('', '2026-12-07T10:48:00');
    expect(text).toContain('最近有一次跟进');
    expect(text).not.toContain('暂无跟进记录');
  });

  it('时间戳是数字时也能识别为「有一次跟进」', () => {
    expect(followUpSummaryText('', 1765075680000)).toContain('最近有一次跟进');
  });

  it('既没有时间也没有内容时，给写跟进引导', () => {
    expect(followUpSummaryText(undefined, undefined)).toContain('暂无跟进记录');
  });
});
