/**
 * 发起新对话的号码规范化（会话管理优化）。
 *
 * 规则：
 * - 用户粘贴了完整国际号码（以 + 或 00 开头）时，以用户输入的号码为准，不再重复拼接区号；
 * - 否则用「所选区号 + 输入号码」拼成国际号码；
 * - 统一成纯数字（国际码 + 本地号码），用于去重与后端存储。
 */
export const NEW_CHAT_PHONE_MIN = 8;
export const NEW_CHAT_PHONE_MAX = 15;

export function normalizeNewChatPhone(countryCode: string, phone: string): string {
  const raw = (phone || '').trim();
  if (!raw) return '';
  const digits = raw.replaceAll(/\D/g, '');
  if (raw.startsWith('+') || raw.startsWith('00')) {
    return digits.replace(/^00/, '');
  }
  return `${countryCode || ''}${raw}`.replaceAll(/\D/g, '');
}

export function isValidNewChatPhone(digits: string): boolean {
  return (
    digits.length >= NEW_CHAT_PHONE_MIN && digits.length <= NEW_CHAT_PHONE_MAX
  );
}

/**
 * ISO 3166-1 二字码 → 国际区号。
 * 仅用于客户资料快捷联系预填：客户号码未带 +/00 时，优先按客户国家推断区号，
 * 避免沿用上一次弹窗残留的 +86 把美国/英国等本地号误拼成中国号码。
 */
const ISO_DIAL_CODES: Record<string, string> = {
  US: '+1', CA: '+1', MX: '+52', BR: '+55', AR: '+54', CL: '+56', CO: '+57', PE: '+51',
  GB: '+44', DE: '+49', FR: '+33', IT: '+39', ES: '+34', PT: '+351', NL: '+31', BE: '+32',
  CH: '+41', AT: '+43', SE: '+46', NO: '+47', DK: '+45', FI: '+358', PL: '+48', CZ: '+420',
  GR: '+30', IE: '+353', RU: '+7', KZ: '+7', UA: '+380', TR: '+90',
  AE: '+971', SA: '+966', QA: '+974', KW: '+965', BH: '+973', OM: '+968', JO: '+962',
  LB: '+961', IL: '+972', IR: '+98', EG: '+20', NG: '+234', ZA: '+27', KE: '+254',
  MA: '+212', GH: '+233', DZ: '+213', TN: '+216', UG: '+256', TZ: '+255',
  IN: '+91', PK: '+92', BD: '+880', LK: '+94', JP: '+81', KR: '+82', HK: '+852',
  TW: '+886', CN: '+86', MO: '+853', SG: '+65', MY: '+60', TH: '+66', VN: '+84',
  ID: '+62', PH: '+63', MM: '+95', KH: '+855', AU: '+61', NZ: '+64',
};

/** 客户国家二字码 → 国际区号；未知/为空返回空串（调用方自行回退到当前所选区号） */
export function dialCodeForCountry(countryCode?: null | string): string {
  const key = String(countryCode || '').trim().toUpperCase();
  return key ? (ISO_DIAL_CODES[key] ?? '') : '';
}

/** 号码输入只允许数字、空格、+、-、()；出现字母等其它字符直接判为格式错误 */
const NEW_CHAT_PHONE_CHARS = /^[\d\s+()-]+$/;

/**
 * 常见国家/地区的本地号码位数（不含国家码，保守区间）。
 * 只用于拦截「区号 + 已含区号的完整号码」这类重复拼接等明显错误；
 * 未收录的国家/地区只校验含区号后的总长度 8~15 位，避免误杀正常号码。
 */
export const NEW_CHAT_LOCAL_LENGTH: Record<string, [number, number]> = {
  '+1': [10, 10],
  '+7': [10, 10],
  '+20': [8, 10],
  '+27': [9, 9],
  '+31': [9, 9],
  '+33': [9, 9],
  '+34': [9, 9],
  '+39': [9, 10],
  '+44': [9, 10],
  '+48': [9, 9],
  '+49': [8, 11],
  '+52': [10, 10],
  '+55': [10, 11],
  '+60': [8, 10],
  '+61': [9, 9],
  '+62': [8, 12],
  '+63': [8, 10],
  '+65': [8, 8],
  '+66': [8, 9],
  '+81': [9, 10],
  '+82': [9, 10],
  '+84': [9, 10],
  '+86': [10, 11],
  '+90': [10, 10],
  '+91': [10, 10],
  '+92': [9, 10],
  '+852': [8, 8],
  '+853': [8, 8],
  '+880': [8, 10],
  '+886': [8, 10],
  '+966': [9, 9],
  '+971': [8, 9],
  '+974': [8, 8],
};

export interface NewChatPhoneCheck {
  /** 是否通过格式校验 */
  ok: boolean;
  /** 规整后的纯数字国际号码（含国家码） */
  digits: string;
  /** E.164 展示格式：+8618675095407；没有可用号码时为空串 */
  e164: string;
  /** 校验不通过时的中文原因；通过时为空串 */
  error: string;
  /** 识别到的区号（如 +86）；未识别到时为空串 */
  country: string;
}

/** 区号统一成 + 开头并按长度倒序（用于最长前缀匹配，如 +852 先于 +86、+971 先于 +9） */
function normalizeCountryCodes(codes: readonly string[]): string[] {
  return [...new Set(codes.map((c) => (c.startsWith('+') ? c : `+${c}`)))].sort(
    (a, b) => b.length - a.length,
  );
}

function matchCountryCode(
  digits: string,
  codes: readonly string[],
): string | undefined {
  return codes.find((c) => digits.startsWith(c.slice(1)));
}

function isPlausibleLocal(country: string, local: string): boolean {
  const range = NEW_CHAT_LOCAL_LENGTH[country];
  if (range) return local.length >= range[0] && local.length <= range[1];
  return local.length >= 6 && local.length <= 14;
}

function finishNewChatPhoneCheck(
  digits: string,
  local: string,
  country: string,
): NewChatPhoneCheck {
  const e164 = digits ? `+${digits}` : '';
  if (
    digits.length < NEW_CHAT_PHONE_MIN ||
    digits.length > NEW_CHAT_PHONE_MAX
  ) {
    return {
      ok: false,
      digits,
      e164,
      error: `电话号码格式不正确（含国家/地区码后应为 ${NEW_CHAT_PHONE_MIN}~${NEW_CHAT_PHONE_MAX} 位数字）`,
      country,
    };
  }
  if (!local) {
    return {
      ok: false,
      digits,
      e164,
      error: '请填写完整的电话号码',
      country,
    };
  }
  const range = NEW_CHAT_LOCAL_LENGTH[country];
  if (range && (local.length < range[0] || local.length > range[1])) {
    return {
      ok: false,
      digits,
      e164,
      error: `${country} 的本地号码应为 ${range[0]}~${range[1]} 位，请检查区号和号码`,
      country,
    };
  }
  return { ok: true, digits, e164, error: '', country };
}

/**
 * 发起新对话的号码格式校验（不新增依赖）：
 * - 区号必须来自现有 COUNTRY_CODES 支持列表；
 * - 号码只允许数字/空格/+/-/()；
 * - 以 + 或 00 开头时按最长匹配识别区号（不受当前所选区号限制）；否则用所选区号拼接；
 * - 规整后含国家码总长 8~15 位；已收录国家再校验本地号码位数区间。
 */
export function validateNewChatPhone(
  countryCode: string,
  phone: string,
  supportedCodes: readonly string[],
): NewChatPhoneCheck {
  const raw = (phone || '').trim();
  if (!raw) {
    return {
      ok: false,
      digits: '',
      e164: '',
      error: '请先填写客户电话号码',
      country: '',
    };
  }
  if (!NEW_CHAT_PHONE_CHARS.test(raw)) {
    return {
      ok: false,
      digits: '',
      e164: '',
      error: '号码只能包含数字、空格、+、-、()',
      country: '',
    };
  }
  const codes = normalizeCountryCodes(supportedCodes);
  const digitsOnly = raw.replaceAll(/\D/g, '');
  if (raw.startsWith('+') || raw.startsWith('00')) {
    const digits = raw.startsWith('00') ? digitsOnly.replace(/^00/, '') : digitsOnly;
    const matched = matchCountryCode(digits, codes);
    if (!matched) {
      return {
        ok: false,
        digits,
        e164: '',
        error: '暂不支持该国家/地区区号，请重新选择区号',
        country: '',
      };
    }
    return finishNewChatPhoneCheck(
      digits,
      digits.slice(matched.length - 1),
      matched,
    );
  }
  const cc = `${countryCode || ''}`.trim();
  if (!codes.includes(cc)) {
    return {
      ok: false,
      digits: digitsOnly,
      e164: '',
      error: '请选择支持的国家/地区区号',
      country: '',
    };
  }
  return finishNewChatPhoneCheck(
    `${cc.slice(1)}${digitsOnly}`,
    digitsOnly,
    cc,
  );
}

/**
 * 模板直发等「只能填写完整国际号码」的输入框：未带 + / 00 时按完整国际号码（补 +）校验。
 */
export function validateInternationalNewChatPhone(
  phone: string,
  supportedCodes: readonly string[],
): NewChatPhoneCheck {
  const raw = (phone || '').trim();
  if (!raw) {
    return {
      ok: false,
      digits: '',
      e164: '',
      error: '请先填写客户号码',
      country: '',
    };
  }
  const input =
    raw.startsWith('+') || raw.startsWith('00') ? raw : `+${raw}`;
  return validateNewChatPhone('', input, supportedCodes);
}

export interface NewChatPhoneParts {
  /** 识别到的区号（如 +86）；未识别到时为空串 */
  country: string;
  /** 区号后的本地号码；未识别到区号时是整串原始输入 */
  phone: string;
}

/**
 * 把客户资料里的号码拆成「区号 + 本地号码」，用于新会话弹窗预填。
 * 解析不出（区号不在支持列表 / 位数明显不对）时返回整串原始输入，让用户在弹窗里确认和修改。
 * 未带 + / 00 的纯数字：两位及以上区号（86、44、971…）歧义小可直接拆；+1 / +7 这类一位区号
 * 容易与本地手机号混淆，若按当前所选区号也说得通就保留为本地号码，避免把本地号误当美国号。
 */
export function splitNewChatPhone(
  raw: string,
  supportedCodes: readonly string[],
  preferredCountry = '',
): NewChatPhoneParts {
  const text = (raw || '').trim();
  if (!text) return { country: '', phone: '' };
  const digitsOnly = text.replaceAll(/\D/g, '');
  if (!digitsOnly) return { country: '', phone: text };
  const codes = normalizeCountryCodes(supportedCodes);

  if (text.startsWith('+') || text.startsWith('00')) {
    const digits = text.startsWith('00') ? digitsOnly.replace(/^00/, '') : digitsOnly;
    const matched = matchCountryCode(digits, codes);
    return matched
      ? { country: matched, phone: digits.slice(matched.length - 1) }
      : { country: '', phone: text };
  }

  const preferred =
    preferredCountry && codes.includes(preferredCountry)
      ? preferredCountry
      : '';
  // 两位及以上区号（+86、+44、+971…）连写：歧义小，优先识别
  const longCode = codes.find((c) => {
    if (c.length <= 2 || !digitsOnly.startsWith(c.slice(1))) return false;
    const local = digitsOnly.slice(c.length - 1);
    return (
      digitsOnly.length >= NEW_CHAT_PHONE_MIN &&
      digitsOnly.length <= NEW_CHAT_PHONE_MAX &&
      isPlausibleLocal(c, local)
    );
  });
  if (longCode) {
    return {
      country: longCode,
      phone: digitsOnly.slice(longCode.length - 1),
    };
  }
  if (preferred) {
    // 按当前所选区号理解：整串数字就是本地号码
    if (isPlausibleLocal(preferred, digitsOnly)) {
      return { country: preferred, phone: digitsOnly };
    }
  }
  // 一位区号（+1 / +7）在本地号码也说得通时不拆；否则才按国际号码处理
  const shortCode = codes.find((c) => {
    if (!digitsOnly.startsWith(c.slice(1))) return false;
    const local = digitsOnly.slice(c.length - 1);
    return (
      digitsOnly.length >= NEW_CHAT_PHONE_MIN &&
      digitsOnly.length <= NEW_CHAT_PHONE_MAX &&
      isPlausibleLocal(c, local)
    );
  });
  if (shortCode) {
    return {
      country: shortCode,
      phone: digitsOnly.slice(shortCode.length - 1),
    };
  }
  return { country: preferred, phone: text };
}

/** 展示用完整国际号码：+8618675095407（未关联 CRM 客户时列表默认展示这个） */
export function fullInternationalPhone(waId?: null | string): string {
  const d = (waId || '').replaceAll(/\D/g, '');
  return d ? `+${d}` : '';
}

export interface ConversationTitleInput {
  customerName?: null | string;
  group?: boolean;
  platform?: null | string;
  profileName?: null | string;
  remarkName?: null | string;
  waId?: null | string;
}

/**
 * 会话展示名优先级（会话管理优化·展示规则）：
 * 备注名（业务员手动设置）> 群名称 > 已关联 CRM 客户名称 > 未关联客户展示完整国际电话号码（+86…）> 兜底。
 */
export function pickConversationTitle(
  input: ConversationTitleInput,
  fallback: string,
): string {
  const remark = (input.remarkName || '').trim();
  if (remark) return remark;
  if (input.group) return (input.profileName || '').trim() || 'WhatsApp 群聊';
  const customer = (input.customerName || '').trim();
  if (customer) return customer;
  // 只有 WhatsApp 的 waId 才是国际电话号码；Instagram/Messenger/官网等是平台内部编号
  const isWhatsApp = !input.platform || input.platform === 'whatsapp';
  const waId = (input.waId || '').trim();
  if (
    isWhatsApp &&
    waId &&
    !waId.endsWith('@g.us') &&
    !waId.endsWith('@lid')
  ) {
    const phone = fullInternationalPhone(waId);
    if (phone) return phone;
  }
  return fallback;
}
