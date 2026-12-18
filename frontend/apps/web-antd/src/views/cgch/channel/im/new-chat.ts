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
