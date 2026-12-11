/**
 * 会话右侧「最近跟进」卡片文案（CONV-03）。
 *
 * 原来有跟进时间、却没有跟进内容时显示「暂无跟进记录」，和上面的日期自相矛盾。
 */
export function followUpSummaryText(
  content?: null | string,
  time?: null | number | string,
): string {
  const c = (content || '').trim();
  if (c) return c;
  if (time !== null && time !== undefined && time !== '') {
    return '最近有一次跟进（见上方时间），但未填写沟通内容，可在 CRM 客户档案补充要点。';
  }
  return '暂无跟进记录，可点击下方「写跟进」补充沟通要点。';
}
