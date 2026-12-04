/**
 * 判断待甄别线索里的号码是不是「本公司已接入的 WhatsApp 账号」。
 *
 * 线上问题（LEAD-01）：同事之间互发 WhatsApp 消息，入口一样进来信事件，
 * 结果被当成买家来信进了「待甄别」，卡片上还有一键「立项进新询盘」，
 * 一点就污染 CRM。后端已拦截新的内部对话，这里兜底过滤历史遗留数据。
 */
export function digitsOf(v?: null | string): string {
  return String(v ?? '').replace(/\D/g, '');
}

/**
 * @param values 线索上的号码（whatsapp / mobile / telephone）
 * @param own    本公司号码（纯数字集合，已包含国家码）
 */
export function isOwnNumber(
  values: Array<null | string | undefined>,
  own: Set<string>,
): boolean {
  if (own.size === 0) return false;
  const ownList = [...own];
  for (const v of values) {
    const d = digitsOf(v);
    if (d.length < 8) continue;
    for (const o of ownList) {
      if (o === d) return true;
      // 有的存了国家码、有的没存：两边后 10 位相同也视为同一个号码
      if (d.length >= 10 && o.length >= 10 && d.slice(-10) === o.slice(-10)) {
        return true;
      }
    }
  }
  return false;
}
