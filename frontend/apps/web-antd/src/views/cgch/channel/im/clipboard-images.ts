/**
 * 从粘贴板事件里取出图片文件（截图粘贴用）。
 *
 * 浏览器对剪贴板图片的暴露方式不一致：Chrome/Edge 放在 items 里（kind=file），
 * 个别环境只在 files 中出现；这里两种都兼容，且只取 image/*，
 * 剪贴板里只有文字时返回空数组，调用方保持默认粘贴行为。
 */
interface ClipboardItemLike {
  type?: string;
  kind?: string;
  getAsFile?: () => File | null;
}

interface ClipboardDataLike {
  items?: ArrayLike<ClipboardItemLike> | null;
  files?: ArrayLike<File> | null;
}

export function clipboardImageFiles(data?: ClipboardDataLike | null): File[] {
  if (!data) return [];
  const out: File[] = [];
  const seen = new Set<string>();

  const push = (file: File | null | undefined) => {
    if (!file || !file.type.startsWith('image/')) return;
    const key = `${file.name}|${file.size}|${file.type}`;
    if (seen.has(key)) return;
    seen.add(key);
    out.push(file);
  };

  for (const item of Array.from(data.items ?? [])) {
    if (item.kind !== 'file' || !item.type?.startsWith('image/')) continue;
    push(item.getAsFile?.());
  }
  if (out.length === 0) {
    for (const file of Array.from(data.files ?? [])) {
      push(file);
    }
  }
  return out;
}
