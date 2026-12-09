/**
 * 成交订单台账的搜索框辅助逻辑（BIZ-39 / BIZ-40）。
 *
 * BIZ-39：搜索框原来只把关键字当「合同名称」传给后端，输入完整订单号查不到；
 *         现在后端支持 keyword（同时匹配编号或名称）。
 * BIZ-40：点 × 清空搜索框后不会重新查询，页面仍停在 0 笔；空态提示也没区分
 *         「搜索无结果」和「一单都没有」。
 */

/** 搜索无结果时，提示要带上关键词，而不是笼统说"暂无成交订单记录" */
export function ordersEmptyText(keyword: string): string {
  const q = keyword.trim();
  if (q) {
    return `没有找到与「${q}」匹配的订单（可换订单号、标题关键字，或清空搜索查看全部）`;
  }
  return '暂无成交订单记录，把客户推进到「5. 已成交」或点击右上角即可 10 秒登记';
}

/** 清空搜索框（从有内容变成空）时要自动重新查询，否则会一直显示上一次的 0 笔结果 */
export function shouldReloadAfterKeywordChange(prev: string, next: string): boolean {
  return prev.trim().length > 0 && next.trim().length === 0;
}
