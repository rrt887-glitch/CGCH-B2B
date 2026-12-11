import { describe, expect, it } from 'vitest';

import { briefIsToday, briefPeriodLabel } from '../brief-period';

describe('AI 经营简报时间标注（TODAY-01）', () => {
  it('单日报告显示日报日期', () => {
    expect(briefPeriodLabel('2026-12-04', '2026-12-04')).toBe('12-04 日报');
  });

  it('跨天报告显示区间', () => {
    expect(briefPeriodLabel('2026-12-04', '2026-12-06')).toBe('12-04~12-06 简报');
  });

  it('无报告时不显示', () => {
    expect(briefPeriodLabel(undefined, undefined)).toBe('');
    expect(briefPeriodLabel(null, null)).toBe('');
  });

  it('7 天前的旧报告不能被当成今天的', () => {
    expect(briefIsToday('2026-12-04', '2026-12-11')).toBe(false);
    expect(briefIsToday('2026-12-11', '2026-12-11')).toBe(true);
    expect(briefIsToday(undefined, '2026-12-11')).toBe(false);
  });
});
