/**
 * 经营报表的「环比」文案。
 *
 * 线上问题：新询盘 上期 1 → 本期 191，页面显示「环比 +19000%」——算得对，
 * 但基数太小，百分比没有意义，用户当成 bug（REPORT-01）。
 *
 * 规则：
 * - 上期 0：本期也为 0 显示「持平」，否则「上期无数据」
 * - 上期基数 < 10：改显示绝对变化「+190（上期 1）」，不显示百分比
 * - 其余：正常百分比
 * - 比率类指标（如转化率）始终显示百分点（pt）
 */
export interface DeltaResult {
  text: string;
  up: boolean;
  flat: boolean;
}

/** 基数小于该值时百分比失真，改用绝对变化 */
export const SMALL_BASE = 10;

export function formatDelta(
  current: number,
  previous: number,
  rate = false,
): DeltaResult {
  const a = Number.isFinite(current) ? current : 0;
  const b = Number.isFinite(previous) ? previous : 0;

  if (rate) {
    const d = (a - b) * 100;
    return {
      text: `${d >= 0 ? '+' : ''}${d.toFixed(1)}pt`,
      up: d >= 0,
      flat: Math.abs(d) < 0.05,
    };
  }

  if (a === 0 && b === 0) return { text: '持平', up: true, flat: true };
  if (b === 0) return { text: '上期无数据', up: true, flat: true };

  const diff = a - b;
  if (b < SMALL_BASE) {
    const sign = diff > 0 ? '+' : '';
    return {
      text: `${sign}${Math.round(diff)}（上期 ${Math.round(b)}）`,
      up: diff >= 0,
      flat: diff === 0,
    };
  }

  const pct = (diff / b) * 100;
  return {
    text: `${pct >= 0 ? '+' : ''}${pct.toFixed(0)}%`,
    up: pct >= 0,
    flat: Math.abs(pct) < 0.5,
  };
}
