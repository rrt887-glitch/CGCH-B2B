import { describe, expect, it } from 'vitest';

import { formatRate } from '../rate-format';

describe('经营报表比率格式（无数据统一显示 —）', () => {
  it('有分母时显示百分比', () => {
    expect(formatRate(0.25, 100)).toBe('25.0%');
    expect(formatRate(0, 5)).toBe('0.0%');
  });

  it('没有数据（分母为 0）时显示 —，不再显示 0.0%', () => {
    expect(formatRate(0, 0)).toBe('—');
    expect(formatRate(0.1, 0)).toBe('—');
    expect(formatRate(undefined, undefined)).toBe('—');
  });
});
