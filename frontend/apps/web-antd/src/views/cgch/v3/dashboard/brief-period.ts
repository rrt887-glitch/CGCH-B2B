/**
 * 首页「AI 经营简报」的时间标注（TODAY-01）。
 *
 * 首页取的是最近一次报告，不一定是今天生成的：必须标出报告所属日期，
 * 否则���"今天"的卡片数据同屏矛盾（例：简报写"本期新询盘 8 条"，今天卡片显示 10）。
 */

function toDay(v?: null | string) {
  return (v || '').slice(0, 10);
}

/** 简报周期文案：单日 →「12-11 日报」，跨天 →「12-04~12-06 简报」 */
export function briefPeriodLabel(periodStart?: null | string, periodEnd?: null | string): string {
  const s = toDay(periodStart);
  if (!s) return '';
  const e = toDay(periodEnd) || s;
  if (s === e) return `${s.slice(5)} 日报`;
  return `${s.slice(5)}~${e.slice(5)} 简报`;
}

/** 简报是否属于今天（today 传 YYYY-MM-DD） */
export function briefIsToday(periodStart: null | string | undefined, today: string): boolean {
  const s = toDay(periodStart);
  return !!s && s === toDay(today);
}
