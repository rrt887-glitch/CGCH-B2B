import { describe, expect, it } from 'vitest';

import { formatDelta } from '../delta';

/**
 * 线上：新询盘 1 → 191 显示「环比 +19000%」，被当成 bug（REPORT-01）。
 * 这里锁住"小基数用绝对值、正常基数用百分比"的规则。
 */
describe('formatDelta', () => {
  it('小基数改用绝对变化，不显示离谱百分比', () => {
    expect(formatDelta(191, 1)).toEqual({
      text: '+190（上期 1）',
      up: true,
      flat: false,
    });
    // 上期基数大时仍按百分比（191 → 1 跌了 99%）
    expect(formatDelta(1, 191).text).toBe('-99%');
  });

  it('基数足够时仍显示百分比', () => {
    expect(formatDelta(150, 100).text).toBe('+50%');
    expect(formatDelta(50, 100).text).toBe('-50%');
    expect(formatDelta(100, 100)).toEqual({
      text: '+0%',
      up: true,
      flat: true,
    });
  });

  it('上期为 0', () => {
    expect(formatDelta(0, 0).text).toBe('持平');
    expect(formatDelta(5, 0).text).toBe('上期无数据');
  });

  it('比率类指标显示百分点', () => {
    expect(formatDelta(0.55, 0.5, true).text).toBe('+5.0pt');
    expect(formatDelta(0.5, 0.55, true).text).toBe('-5.0pt');
  });

  it('异常输入按 0 处理', () => {
    expect(formatDelta(Number.NaN, Number.NaN).text).toBe('持平');
  });
});
