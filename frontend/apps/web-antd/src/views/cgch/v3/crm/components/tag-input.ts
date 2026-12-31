/**
 * 客户标签输入解析（设置页快速添加、客户资料/新建客户内联创建共用）。
 *
 * 客户标签是多选，但每个标签本身必须是「单个名称」：
 * 一次输入多个标签时，用英文/中文逗号、顿号、中英文分号或换行符分隔。
 * 这里统一拆成单个名称列表：去首尾空白、丢弃空段、按小写去重（保序），
 * 单个名称最多 100 字符、一次最多 50 个，与后端客户导入的约束保持一致。
 */

/** 标签分隔符：英文逗号、中文逗号、顿号、英文分号、中文分号、换行符（Excel 单元格内 Alt+Enter 多行） */
export const TAG_SEPARATOR_RE = /[,，、;；\r\n]+/;
/** 单个标签名称最大长度（与客户导入一致） */
export const TAG_NAME_MAX_LENGTH = 100;
/** 一次最多创建的标签数量（与客户导入一致） */
export const TAG_INPUT_MAX_COUNT = 50;
/** 多标签输入框的 maxlength：足够容纳 50 个 100 字标签及分隔符，避免输入框提前截断 */
export const TAG_INPUT_MAX_LENGTH = 5100;

/** 输入中是否包含标签分隔符（用于「标签名不能是多个」「客户性质单选」的校验） */
export function hasTagSeparator(raw: string): boolean {
  return TAG_SEPARATOR_RE.test(String(raw ?? ''));
}

/**
 * 把一次输入的标签文本拆成合法的单个标签名称列表。
 * - 支持英文逗号、中文逗号、顿号、中英文分号、换行符（可混用、可连续）
 * - 去掉每个名称首尾空白，丢弃空段
 * - 按小写去重，保留首次出现的写法与顺序
 * - 单个名称截断到 100 字符，最多返回 50 个
 */
export function splitTagInput(raw: string): string[] {
  if (typeof raw !== 'string' || !raw) return [];
  const seen = new Set<string>();
  const names: string[] = [];
  for (const part of raw.split(TAG_SEPARATOR_RE)) {
    const name = part.trim().slice(0, TAG_NAME_MAX_LENGTH);
    if (!name) continue;
    const key = name.toLowerCase();
    if (seen.has(key)) continue;
    seen.add(key);
    names.push(name);
    if (names.length >= TAG_INPUT_MAX_COUNT) break;
  }
  return names;
}
