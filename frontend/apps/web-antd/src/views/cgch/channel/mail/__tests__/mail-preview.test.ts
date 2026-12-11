import { describe, expect, it } from 'vitest';

import { cleanMailPreview, mailListErrorText, stripHtmlTags } from '../mail-preview';

describe('邮件列表预览清洗（MAIL-04）', () => {
  it('去掉残留标签与 HTML 实体', () => {
    expect(cleanMailPreview('<div style="color:transparent">SHEIN 96</div>&nbsp;NDA')).toBe('SHEIN 96 NDA');
  });

  it('长内联样式标签也不留', () => {
    const raw = `<div style="${'x'.repeat(300)}">Hello</div>`;
    expect(cleanMailPreview(raw)).toBe('Hello');
  });

  it('空值安全', () => {
    expect(cleanMailPreview(undefined)).toBe('');
    expect(stripHtmlTags(null)).toBe('');
  });
});

describe('列表失败文案去重（MAIL-05）', () => {
  it('后端已带前缀时不重复拼接', () => {
    expect(mailListErrorText('邮件列表加载失败')).toBe('邮件列表加载失败');
    expect(mailListErrorText('邮件列表加载失败：timeout')).toBe('邮件列表加载失败：timeout');
  });

  it('其它错误加前缀，空值用兜底', () => {
    expect(mailListErrorText('timeout')).toBe('邮件列表加载失败：timeout');
    expect(mailListErrorText('')).toBe('邮件列表加载失败');
  });
});
