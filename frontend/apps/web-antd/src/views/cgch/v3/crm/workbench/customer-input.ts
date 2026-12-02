/**
 * 客户录入的轻量校验与重复判断。
 * 新建客户弹窗、客户资料页共用，避免「新建时有校验、编辑时没有」的不一致。
 */

export const EMAIL_RE = /^[^\s@]+@[^\s@]+\.[^\s@]{2,}$/;
/** 允许国际区号 +、空格、短横线、括号，至少 6 位数字 */
export const PHONE_RE = /^\+?[\d\s()-]{6,24}$/;

export interface CustomerContactLike {
  companyName?: null | string;
  email?: null | string;
  id?: number;
  mobile?: null | string;
  name?: null | string;
  telephone?: null | string;
  whatsapp?: null | string;
}

export interface CustomerContactInput {
  companyName?: string;
  email?: string;
  name?: string;
  whatsapp?: string;
}

/** 只保留数字，便于比较 +49 151 / 0049 151 / 0151 等写法 */
export function normalizePhone(value?: null | string) {
  return String(value || '').replace(/\D/g, '');
}

/** 空值视为「未填写」通过；填了就必须是合法邮箱 */
export function isValidEmail(value?: null | string) {
  const email = String(value || '').trim();
  return !email || EMAIL_RE.test(email);
}

/** 空值视为「未填写」通过；填了就必须是合法电话/WhatsApp */
export function isValidPhone(value?: null | string) {
  const phone = String(value || '').trim();
  return !phone || PHONE_RE.test(phone);
}

/**
 * 同邮箱 / 同号码 / 同名 / 同公司时返回可能重复的客户（最多 3 个）。
 * 只做提示，不阻断保存；调用方用确认框让用户决定。
 */
export function findDuplicateCustomers(
  list: CustomerContactLike[],
  input: CustomerContactInput,
) {
  const email = String(input.email || '').trim().toLowerCase();
  const phone = normalizePhone(input.whatsapp);
  const name = String(input.name || '').trim().toLowerCase();
  const company = String(input.companyName || '').trim().toLowerCase();
  if (!email && !phone && !name && !company) return [];

  return list
    .filter((c) => {
      if (email && String(c.email || '').trim().toLowerCase() === email) {
        return true;
      }
      if (
        phone.length >= 6 &&
        normalizePhone(c.whatsapp || c.mobile || c.telephone) === phone
      ) {
        return true;
      }
      if (name && String(c.name || '').trim().toLowerCase() === name) {
        return true;
      }
      if (
        company &&
        String(c.companyName || '').trim().toLowerCase() === company
      ) {
        return true;
      }
      return false;
    })
    .slice(0, 3);
}
