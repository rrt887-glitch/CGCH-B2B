import { describe, expect, it } from 'vitest';

import { decodeHtmlEntities } from '../html-entities';

describe('HTML 实体解码（邮件摘要）', () => {
  it('常见命名实体', () => {
    expect(decodeHtmlEntities('A&nbsp;B&gt;C&lt;D&amp;E')).toBe('A B>C<D&E');
    expect(decodeHtmlEntities('&quot;hi&quot;')).toBe('"hi"');
  });

  it('数字与十六进制实体', () => {
    expect(decodeHtmlEntities('&#20320;&#22909;')).toBe('你好');
    expect(decodeHtmlEntities('&#x4F60;&#x597D;')).toBe('你好');
  });

  it('未知实体原样保留，无实体时原样返回', () => {
    expect(decodeHtmlEntities('&unknownentity;')).toBe('&unknownentity;');
    expect(decodeHtmlEntities('纯文本')).toBe('纯文本');
    expect(decodeHtmlEntities(undefined)).toBe('');
  });
});

describe('零宽字符实体（AUD-08）', () => {
  it('&zwj; / &zwnj; 解码为空/', () => {
    // 解码为真正的零宽字符；列表预览层（cleanMailPreview）会再把它去掉
    expect(decodeHtmlEntities('SHEIN&zwj;TikTok')).toBe('SHEIN\u200DTikTok');
    expect(decodeHtmlEntities('A&zwnj;B')).toBe('A\u200CB');
  });

  it('细空格实体解码为空格', () => {
    expect(decodeHtmlEntities('a&thinsp;b')).toBe('a b');
  });
});
