import { describe, expect, it } from 'vitest';

import { resolveInboxLink } from '../inbox-link';

describe('看板/通知跳会话页的参数解析（TODAY-02）', () => {
  it('IM 通知带会话编号 → 打开 IM 并指定会话', () => {
    expect(resolveInboxLink('whatsapp', '1234')).toEqual({ kind: 'im', openId: 1234 });
  });

  it('邮件通知 → 切到邮件板块并指定邮件', () => {
    expect(resolveInboxLink('mail', '88')).toEqual({ kind: 'mail', openId: 88 });
  });

  it('只带 channel 没有 ref → 只切板块', () => {
    expect(resolveInboxLink('mail', undefined)).toEqual({ kind: 'mail', openId: undefined });
    expect(resolveInboxLink(undefined, undefined)).toEqual({ kind: 'im', openId: undefined });
  });

  it('非法 ref 不当作会话编号', () => {
    expect(resolveInboxLink('whatsapp', 'abc').openId).toBeUndefined();
    expect(resolveInboxLink('whatsapp', '0').openId).toBeUndefined();
  });
});
