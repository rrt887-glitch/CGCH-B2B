/**
 * 拉黑客户对 AI 自动回复的影响（CONV-02）。
 */
export function aiToggleBlockedMessage(suppressed: boolean): string | undefined {
  if (!suppressed) return undefined;
  return '该客户已在发送黑名单（拉黑）：AI 不会自动回复、外发消息会被拦截；如需恢复，请到「AI 助手 → 设底线并上岗 → 黑名单」移出';
}
