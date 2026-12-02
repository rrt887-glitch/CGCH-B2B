/**
 * 待甄别来信的展示逻辑：
 * - 自动建档的 remark 往往与来信原文重复，需要去重后再渲染
 * - 有新来信的旧线索要按最近活动时间排序
 */
import { parseDealBoard } from './deal-meta';

export interface ClueLike {
  contactLastContent?: null | string;
  contactLastTime?: null | number | string;
  createTime?: null | number | string;
  remark?: null | string;
}

/** 来信的活动时间：有新来信时取 contactLastTime，否则退回建档时间 */
export function clueActivityTime(item: ClueLike): number {
  return Math.max(
    Number(item.contactLastTime) || 0,
    Number(item.createTime) || 0,
  );
}

/**
 * 返回值得在卡片上单独展示的备注。
 * 自动建档的备注常是「[AI初筛:…] 由 WhatsApp 自动建档：<来信原文>」，
 * 和 contactLastContent 是同一段话；再渲染一遍会把卡片撑得很长。
 * 去掉标签/自动建档前缀后与原文比对，只重复就返回空。
 */
export function distinctClueNote(item: ClueLike): string {
  const note = (parseDealBoard(item.remark).note || '').trim();
  const msg = String(item.contactLastContent || '').trim();
  if (!note) return '';
  if (msg && note === msg) return '';

  const plain = note
    .replace(/^\[AI初筛:[^\]]*\]\s*/, '')
    .replace(/^\[同企防撞单\][^\n]*\n?/, '')
    .replace(/^由[^：:\n]{1,30}自动建档[：:]\s*/, '')
    .trim();
  if (!plain) return '';
  // 后端 remark 有 1000 字上限，长来信会被截成 “...”，去掉省略号后再按前缀比对
  const plainCore = plain.replace(/(?:\.{3}|…)$/, '').trim();
  if (
    msg &&
    (plain === msg ||
      msg.includes(plain) ||
      plain.includes(msg) ||
      (plainCore && msg.includes(plainCore)))
  ) {
    return '';
  }
  return note;
}
