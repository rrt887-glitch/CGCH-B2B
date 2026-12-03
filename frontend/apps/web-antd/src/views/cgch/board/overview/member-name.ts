/**
 * 经营报表里的「业务员」名称解析。
 *
 * 线上问题（REPORT-02）：团队业绩表和导出 CSV 里出现 `#1` 这种占位名，
 * 而「按负责人」筛选里只有慧怡/陈慧享两个人，用户对不上号。
 *
 * 原因：报表按 userId 聚合，名称来自成员列表；已删除 / 停用的成员查不到昵称，
 * 旧实现直接回退成 `#<id>`，看起来像 bug。
 */
export interface SimpleUser {
  id: number;
  nickname: string;
}

export const UNKNOWN_MEMBER = '未知成员';

/** 未加载完成员列表时先显示占位，避免把"还没查到"误标成"已删除" */
export function memberName(
  users: SimpleUser[],
  id: number | null | undefined,
  loaded = true,
): string {
  if (id == null) return UNKNOWN_MEMBER;
  const hit = users.find((u) => u.id === id);
  if (hit?.nickname) return hit.nickname;
  return loaded ? UNKNOWN_MEMBER : `成员 #${id}`;
}

/** 报表里查不到昵称的成员 id（已删除 / 停用 / 无权限），用于脚注说明 */
export function missingMemberIds(
  rows: Array<{ userId?: number | null }>,
  users: SimpleUser[],
): number[] {
  const ids = new Set<number>();
  for (const r of rows) {
    const id = r.userId;
    if (id == null) continue;
    if (!users.some((u) => u.id === id)) ids.add(id);
  }
  return [...ids];
}
