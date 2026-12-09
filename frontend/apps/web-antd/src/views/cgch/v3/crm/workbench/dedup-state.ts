/**
 * 全库防撞单查重的展示状态（BIZ-38）。
 *
 * 问题：改关键词后旧的查重结果还留在页面上，空结果会显示「未发现撞单记录，可放心建档跟进」，
 * 让人误以为新关键词也查过了。这里把「结果是否属于当前关键词」的判断抽成纯函数。
 */

/** 关键词改过、但还没按新关键词查过（旧结果不能当真） */
export function isDedupResultStale(keyword: string, searchedFor: string): boolean {
  const q = keyword.trim();
  if (!searchedFor) return false;
  return q !== searchedFor;
}

/** 查重结果为空时该显示什么提示（必须说清楚是不是当前关键词的结果） */
export function dedupEmptyHint(keyword: string, searchedFor: string, searched: boolean): string {
  const q = keyword.trim();
  if (searched && q === searchedFor) {
    return `未发现「${searchedFor}」的撞单记录，可放心建档跟进`;
  }
  // 只有「上次查过」才谈得上关键词被修改
  if (searchedFor && q.length >= 2) {
    return '关键词已修改，点击「立即查重」查询是否已有同事在跟进';
  }
  if (q.length >= 2) {
    return '点击「立即查重」查询是否已有同事在跟进';
  }
  return '输入公司名称、企业邮箱域名或 WhatsApp 号码排查是否已有同事在跟进';
}
