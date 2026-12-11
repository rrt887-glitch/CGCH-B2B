/**
 * 渠道账号健康度汇总（FIX-03）。
 *
 * 「用户主动暂停」(enabled=false) 不是故障：不能算进「收信失败 / 需处理」，
 * 否则首页会把用户自己关掉的账号报成红色告警。
 */
export interface AccountLike {
  enabled?: boolean;
  /** 邮件：最近一次同步错误 */
  lastSyncError?: null | string;
  /** WhatsApp：连接状态 */
  connState?: null | string;
}

export interface HealthSummary {
  /** 真正出问题的账号数（已暂停的不算） */
  errors: number;
  /** 用户主动暂停的账号数 */
  paused: number;
  total: number;
}

function summarize(list: AccountLike[] | undefined, isError: (a: AccountLike) => boolean): HealthSummary {
  const arr = list ?? [];
  let errors = 0;
  let paused = 0;
  for (const a of arr) {
    if (a.enabled === false) {
      paused++;
      continue;
    }
    if (isError(a)) errors++;
  }
  return { errors, paused, total: arr.length };
}

export function summarizeMailAccounts(list?: AccountLike[]): HealthSummary {
  return summarize(list, (a) => Boolean(a.lastSyncError));
}

export function summarizeWaAccounts(list?: AccountLike[]): HealthSummary {
  return summarize(list, (a) => a.connState === 'close');
}
