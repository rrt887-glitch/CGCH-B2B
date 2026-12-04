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
 * 清理历史来信摘要中残留的 HTML 数字实体（如 &#x5C0A; / &#000000026469;）与内联 CSS 规则块。
 */
export function cleanTriagePreview(raw?: null | string): string {
  if (!raw) return '';
  let s = String(raw);
  // 移除内联 CSS 样式块（如 sup, sub{font-size:100% !important;} table, td{border-collapse:collapse;}）
  if (s.includes('{') && s.includes('}')) {
    s = s.replaceAll(
      /(?:@media[^{]*\{(?:[^{}]*|\{[^{}]*\})*\})|(?:[a-z0-9_.*#,:\s>+~[\]"'=-]{1,120}\{[^}]{0,600}(?:font-size|border-collapse|mso-|line-height|margin|padding|display|color|width|text-decoration|background|vertical-align)[^}]{0,600}\})/gi,
      ' ',
    );
  }
  // 解码十六进制与十进制数字 HTML 实体
  s = s.replaceAll(/&#(?:x([0-9a-f]{1,8})|0*(\d{1,8}));/gi, (m, hex, dec) => {
    const cp = hex ? Number.parseInt(hex, 16) : Number.parseInt(dec, 10);
    if (!Number.isFinite(cp) || cp < 32 || cp > 0x10_FF_FF) {
      return cp === 9 || cp === 10 || cp === 13 ? ' ' : m;
    }
    try {
      return String.fromCodePoint(cp);
    } catch {
      return m;
    }
  });
  s = s
    .replaceAll('&nbsp;', ' ')
    .replaceAll('&lt;', '<')
    .replaceAll('&gt;', '>')
    .replaceAll('&quot;', '"')
    .replaceAll('&#39;', "'")
    .replaceAll('&apos;', "'")
    .replaceAll('&amp;', '&')
    .replaceAll(/<[^>]{1,160}>/g, ' ')
    .replaceAll(/[ \t\f\r]+/g, ' ')
    .replaceAll(/\n\s*\n+/g, '\n')
    .trim();
  return s;
}

/**
 * 返回值得在卡片上单独展示的备注。
 * 自动建档的备注常是「[AI初筛:…] 由 WhatsApp 自动建档：<来信原文>」，
 * 和 contactLastContent 是同一段话；再渲染一遍会把卡片撑得很长。
 * 去掉标签/自动建档前缀后与原文比对，只重复就返回空。
 */
export function distinctClueNote(item: ClueLike): string {
  const note = (parseDealBoard(item.remark).note || '').trim();
  const msg = cleanTriagePreview(item.contactLastContent).trim();
  if (!note) return '';
  if (msg && note === msg) return '';

  const plain = note
    .replace(/^\[AI初筛报告\][^\n]*\n?/, '')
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
