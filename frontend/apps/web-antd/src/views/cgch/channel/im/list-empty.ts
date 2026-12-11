/**
 * 会话列表空态文案（CONV-01）。
 *
 * 原来只看状态筛选：「进行中 + 收藏」时空态仍写「没有进行中的会话」，
 * 让人以为收件箱空了。这里优先按「最近点过的快捷筛选」给出对应文案。
 */
export type ListFilter =
  | 'all'
  | 'archived'
  | 'starred'
  | 'team'
  | 'unread'
  | 'unreplied';

export interface EmptyContext {
  searchedKeyword?: string;
  listFilter: ListFilter;
  statusFilter?: string;
  teamView: boolean;
}

const FILTER_TEXT: Record<string, string> = {
  archived: '没有归档的会话',
  starred: '没有收藏的会话',
  unread: '没有未读会话',
  unreplied: '没有等待回复的会话',
};

const STATUS_TEXT: Record<string, string> = {
  open: '没有进行中的会话',
  pending: '没有待处理的会话',
  resolved: '没有已解决的会话',
};

export function conversationEmptyDescription(ctx: EmptyContext): string {
  if (ctx.searchedKeyword) {
    return `没有找到与“${ctx.searchedKeyword}”匹配的会话`;
  }
  if (ctx.teamView) {
    return '没有同事负责的会话（需要部门数据权限才能看到下属的会话）';
  }
  if (ctx.listFilter !== 'all') {
    return FILTER_TEXT[ctx.listFilter] ?? '暂无会话';
  }
  if (ctx.statusFilter) {
    return STATUS_TEXT[ctx.statusFilter] ?? '暂无会话';
  }
  return '暂无会话';
}
