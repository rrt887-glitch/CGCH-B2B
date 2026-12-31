/**
 * WhatsApp 发送错误的前端友好化映射。
 *
 * - 后端发送链路已统一脱敏映射（未注册 / 暂时无法验证 / 窗口关闭 / 其他发送失败）；
 * - 异步回执（applyStatus）写进数据库 errorMessage 的仍是 Meta 原始详情（CI 断言依赖，不能改存储），
 *   这里只在消息 Tooltip 展示时做一次前端映射，避免把原始 code / details 暴露给用户。
 */
export const WA_NOT_REGISTERED_MESSAGE =
  '该号码尚未注册WhatsApp，请检查号码或更换联系方式';
export const WA_VERIFY_UNAVAILABLE_MESSAGE = '暂时无法验证该号码，请稍后重试';
export const WA_SEND_FAILED_MESSAGE = '发送失败，请稍后重试';
/** 与后端 WA_WINDOW_CLOSED 文案保持一致 */
export const WA_WINDOW_CLOSED_MESSAGE =
  '客户超过 24 小时未回复，只能发送已审核的模板消息';
export const WA_RECEIPT_FAILED_MESSAGE = 'WhatsApp 发送失败，请稍后重试';

/**
 * 消息列表 Tooltip：把数据库里保留的原始发送回执错误脱敏成用户可读文案。
 * 高置信特征：not a WhatsApp user / not on whatsapp → 未注册；
 * 131026 是 Meta 的通用「消息无法投递」，原因不止未注册，后端已按通用发送失败处理，
 * 这里同样只映射为通用失败文案（不再误判为未注册）；
 * 131047 / 24 小时 / 窗口 → 窗口关闭提示（仅 WhatsApp）；其他渠道不要套用 WhatsApp 模板文案。
 * 其他一律通用失败文案。
 */
export function friendlySendError(raw?: null | string, platform?: string): string {
  const text = String(raw || '').trim();
  if (!text) return WA_RECEIPT_FAILED_MESSAGE;
  const lower = text.toLowerCase();
  // 只有 WhatsApp 才使用「未注册 / 24 小时窗口 / 模板」这套专属文案；Messenger / Instagram / 官网 IM 等一律通用失败
  const wa = !platform || platform === 'whatsapp';
  if (
    wa &&
    (lower.includes('not a whatsapp user') ||
      lower.includes('not on whatsapp'))
  ) {
    return WA_NOT_REGISTERED_MESSAGE;
  }
  if (
    wa &&
    (lower.includes('131047') ||
      text.includes('24 小时') ||
      text.includes('24小时') ||
      text.includes('窗口') ||
      lower.includes('window'))
  ) {
    return WA_WINDOW_CLOSED_MESSAGE;
  }
  return WA_RECEIPT_FAILED_MESSAGE;
}

/**
 * 从请求异常里提取后端返回的友好文案（中文业务提示）；取不到时返回兜底文案。
 * 用于页面自己 catch 且已关闭全局错误提示（showErrorMessage:false）的发送出口，保证只提示一次。
 */
export function apiErrorText(
  error: any,
  fallback: string = WA_SEND_FAILED_MESSAGE,
): string {
  const candidates = [
    error?.response?.data?.msg,
    error?.data?.msg,
    error?.msg,
    typeof error?.response?.data === 'string'
      ? error.response.data
      : undefined,
  ];
  for (const c of candidates) {
    if (typeof c !== 'string') continue;
    const text = c.trim();
    // 只展示中文业务文案（后端错误码文案均为中文）；英文底层报错、超长堆栈统一走兜底
    if (text && /[\u4e00-\u9fff]/.test(text) && text.length <= 160) {
      return text;
    }
  }
  return fallback;
}
