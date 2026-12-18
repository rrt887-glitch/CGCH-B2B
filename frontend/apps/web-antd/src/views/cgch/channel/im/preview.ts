/**
 * 会话列表的最近消息摘要（AUD-04）。
 *
 * 历史数据 / 后端旧逻辑会把媒体类型直接写成 [sticker]、[image]，
 * 展示时统一换成中文占位，避免用户看到 [sticker] 这种原始类型名。
 */
const TYPE_LABELS: Record<string, string> = {
  audio: '[语音]',
  contacts: '[名片]',
  document: '[文件]',
  image: '[图片]',
  location: '[位置]',
  sticker: '[表情]',
  video: '[视频]',
};

export function friendlyMessagePreview(
  text?: null | string,
  emptyText = '暂无消息内容',
): string {
  const s = (text ?? '').trim();
  if (!s) return emptyText;
  return s.replace(/\[(audio|contacts|document|image|location|sticker|video)\]/gi, (whole, key: string) => {
    return TYPE_LABELS[key.toLowerCase()] ?? whole;
  });
}
