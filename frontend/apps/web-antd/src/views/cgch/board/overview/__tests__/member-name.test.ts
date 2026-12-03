import { describe, expect, it } from 'vitest';

import { memberName, missingMemberIds, UNKNOWN_MEMBER } from '../member-name';

const users = [
  { id: 1, nickname: '慧怡' },
  { id: 2, nickname: '陈慧享' },
];

describe('memberName', () => {
  it('能查到的成员显示昵称', () => {
    expect(memberName(users, 1)).toBe('慧怡');
  });

  it('已删除 / 停用成员不再显示 #id，而是「未知成员」', () => {
    expect(memberName(users, 99)).toBe(UNKNOWN_MEMBER);
  });

  it('成员列表还没加载完时显示「成员 #id」，不误报已删除', () => {
    expect(memberName([], 7, false)).toBe('成员 #7');
    expect(memberName([], 7, true)).toBe(UNKNOWN_MEMBER);
  });

  it('缺失 userId 也算未知成员', () => {
    expect(memberName(users, null)).toBe(UNKNOWN_MEMBER);
  });
});

describe('missingMemberIds', () => {
  it('挑出报表里查不到昵称的成员 id（去重）', () => {
    expect(
      missingMemberIds([{ userId: 1 }, { userId: 99 }, { userId: 99 }, {}], users),
    ).toEqual([99]);
  });
});
