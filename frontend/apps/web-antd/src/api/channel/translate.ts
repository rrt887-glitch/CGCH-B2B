import { requestClient } from '#/api/request';

/** 批量翻译：默认译成中文；传 sample 时译成与 sample 相同的语言（输入框双语模式） */
export const translateTexts = (texts: string[], opts: { sample?: string; target?: string } = {}) =>
  requestClient.post<string[]>('/channel/translate', { texts, ...opts });

/** 判断一段文字是否以中文为主（含少量英文型号/MOQ 等仍视为中文） */
export function looksChinese(text: string): boolean {
  const s = String(text || '');
  const cjk = (s.match(/[\u3400-\u4dbf\u4e00-\u9fff\uf900-\ufaff]/gu) || []).length;
  if (cjk === 0) {
    return false;
  }
  const latin = (s.match(/[A-Za-z]/g) || []).length;
  return latin === 0 || cjk * 2 >= latin;
}

/** 是否值得译成中文（纯数字/表情/标点或已经是中文时不翻译） */
export function needsChineseTranslation(text: string): boolean {
  const s = String(text || '').trim();
  return /\p{L}/u.test(s) && !looksChinese(s);
}

/** 翻译设置：个人偏好，保存在本机浏览器 */
export interface TranslatePrefs {
  chat: boolean;
  input: boolean;
}

const KEY = 'cgch-translate-prefs';

export function loadTranslatePrefs(): TranslatePrefs {
  try {
    const v = localStorage.getItem(KEY);
    if (v) return { chat: false, input: false, ...JSON.parse(v) };
  } catch {
    // 浏览器禁止存储时使用默认值
  }
  return { chat: false, input: false };
}

export function saveTranslatePrefs(p: TranslatePrefs) {
  try {
    localStorage.setItem(KEY, JSON.stringify(p));
  } catch {
    // 忽略
  }
}
