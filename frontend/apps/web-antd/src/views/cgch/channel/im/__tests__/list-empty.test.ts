import { describe, expect, it } from 'vitest';

import { conversationEmptyDescription } from '../list-empty';

describe('会话列表空态文案（CONV-01）', () => {
  it('收藏筛选下即使状态是进行中，也要说没有收藏的会话', () => {
    expect(
      conversationEmptyDescription({ listFilter: 'starred', statusFilter: 'open', teamView: false }),
    ).toBe('没有收藏的会话');
  });

  it('归档/未读/未回复各有对应文案', () => {
    expect(conversationEmptyDescription({ listFilter: 'archived', teamView: false })).toBe('没有归档的会话');
    expect(conversationEmptyDescription({ listFilter: 'unread', teamView: false })).toBe('没有未读会话');
    expect(conversationEmptyDescription({ listFilter: 'unreplied', teamView: false })).toBe('没有等待回复的会话');
  });

  it('没有快捷筛选时才按会话状态文案', () => {
    expect(conversationEmptyDescription({ listFilter: 'all', statusFilter: 'open', teamView: false })).toBe('没有进行中的会话');
    expect(conversationEmptyDescription({ listFilter: 'all', statusFilter: 'pending', teamView: false })).toBe('没有待处理的会话');
    expect(conversationEmptyDescription({ listFilter: 'all', statusFilter: 'resolved', teamView: false })).toBe('没有已解决的会话');
  });

  it('搜索词优先；团队视图有专门文案', () => {
    expect(
      conversationEmptyDescription({ searchedKeyword: 'Hedy', listFilter: 'starred', teamView: true }),
    ).toBe('没有找到与“Hedy”匹配的会话');
    expect(conversationEmptyDescription({ listFilter: 'team', teamView: true })).toContain('没有同事负责的会话');
  });
});
