import { describe, expect, it } from 'vitest';

import { friendlyMessagePreview } from '../preview';

describe('会话列表摘要占位（AUD-04）', () => {
  it('把 [sticker] 等原始类型名换中文', () => {
    expect(friendlyMessagePreview('[sticker]')).toBe('[表情]');
    expect(friendlyMessagePreview('[image] 看看这个')).toBe('[图片] 看看这个');
  });

  it('普通文字原样返回，空值给默认文案', () => {
    expect(friendlyMessagePreview('在吗？')).toBe('在吗？');
    expect(friendlyMessagePreview('')).toBe('暂无消息内容');
    expect(friendlyMessagePreview(undefined)).toBe('暂无消息内容');
  });

  it('新建但未发消息的会话：摘要显示「暂未发送消息」', () => {
    expect(friendlyMessagePreview(undefined, '暂未发送消息')).toBe(
      '暂未发送消息',
    );
    expect(friendlyMessagePreview('  ', '暂未发送消息')).toBe('暂未发送消息');
    expect(friendlyMessagePreview('[sticker]', '暂未发送消息')).toBe('[表情]');
  });
});
