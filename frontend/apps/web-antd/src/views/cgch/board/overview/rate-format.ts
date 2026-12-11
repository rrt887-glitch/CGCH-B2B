/**
 * 经营报表比率展示：分母为 0（没有对应数据）时统一显示「—」。
 *
 * 原来直接按 0 算，导致同一屏里有的指标显示 0.0%、有的显示「—」（TODAY 低优先级）。
 */
export function formatRate(
  value?: null | number,
  denominator?: null | number,
): string {
  if (denominator === null || denominator === undefined || denominator <= 0) {
    return '—';
  }
  return `${((value ?? 0) * 100).toFixed(1)}%`;
}
