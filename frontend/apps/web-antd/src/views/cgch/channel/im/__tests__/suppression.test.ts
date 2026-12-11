import { describe, expect, it } from 'vitest';

import { aiToggleBlockedMessage } from '../suppression';

describe('拉黑客户的 AI 开关提示（CONV-02）', () => {
  it('拉黑客户开启 AI 时给出拦截说明', () => {
    expect(aiToggleBlockedMessage(true)).toContain('发送黑名单');
  });

  it('未拉黑不提示', () => {
    expect(aiToggleBlockedMessage(false)).toBeUndefined();
  });
});
