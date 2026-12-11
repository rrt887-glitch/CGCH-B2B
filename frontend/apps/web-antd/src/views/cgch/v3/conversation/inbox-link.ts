/**
 * 从看板/通知跳转到会话页时解析 ?channel=&ref=（TODAY-02）。
 *
 * 会话页是 KeepAlive 的，再次带参数进来不会重跑 onMounted，
 * 所以必须把「channel/ref → 选哪个板块 + 打开哪个会话」抽成纯函数，由 watcher 反复调用。
 */
export interface InboxLink {
  kind: 'im' | 'mail';
  openId?: number;
}

function first(v?: string | string[]) {
  return Array.isArray(v) ? v[0] : v;
}

export function resolveInboxLink(
  channel?: null | string | string[],
  ref?: null | string | string[],
): InboxLink {
  const ch = first(channel ?? undefined);
  const raw = first(ref ?? undefined);
  const id = Number(raw);
  return {
    kind: ch === 'mail' ? 'mail' : 'im',
    openId: Number.isFinite(id) && id > 0 ? id : undefined,
  };
}
