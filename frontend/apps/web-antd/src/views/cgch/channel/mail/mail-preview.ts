import { decodeHtmlEntities } from '#/utils/html-entities';

/**
 * 邮件列表预览清洗（MAIL-04）与列表错误文案（MAIL-05）。
 *
 * 历史数据里可能有超长内联标签（如 <div style="...">）和 HTML 实体残留，
 * 展示前统一去标签 + 解码；错误文案避免出现「邮件列表加载失败：邮件列表加载失败」。
 */
export function stripHtmlTags(input?: null | string): string {
  return (input || '').replace(/<[^>]*>/g, ' ').replace(/\s+/g, ' ').trim();
}

export function cleanMailPreview(input?: null | string): string {
  // 先解码实体再剥标签：&lt;div&gt; 这类转义标签也能被清掉，且空白只在最后压缩一次；
  // 最后去掉零宽字符（AUD-08：SHEIN/TikTok 邮件里的 &zwj; 会显示成一串看不见的乱码）
  return stripHtmlTags(decodeHtmlEntities(input)).replace(/[\u200B-\u200D\uFEFF]/g, '');
}

export function mailListErrorText(raw: string | undefined, fallback = '邮件列表加载失败'): string {
  const msg = (raw || '').trim();
  if (!msg) return fallback;
  return msg.startsWith('邮件列表加载失败') ? msg : `邮件列表加载失败：${msg}`;
}
