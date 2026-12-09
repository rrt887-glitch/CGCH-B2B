import { describe, expect, it } from 'vitest';

import { dedupEmptyHint, isDedupResultStale } from '../dedup-state';

describe('全库防撞单查重状态（BIZ-38 改关键词后仍显示上次结果）', () => {
  it('关键词改过且和上次查的不同 → 旧结果算失效', () => {
    expect(isDedupResultStale('acme', 'acme')).toBe(false);
    expect(isDedupResultStale('  acme  ', 'acme')).toBe(false);
    expect(isDedupResultStale('acme2', 'acme')).toBe(true);
    expect(isDedupResultStale('', 'acme')).toBe(true);
    expect(isDedupResultStale('acme', '')).toBe(false);
  });

  it('只有当前关键词查过且为空，才可以说「未发现撞单记录，可放心建档」', () => {
    expect(dedupEmptyHint('acme', 'acme', true)).toContain('未发现「acme」的撞单记录');
    expect(dedupEmptyHint('acme', 'acme', true)).toContain('可放心建档');
  });

  it('改了关键词还没重查时，提示要变成「点击立即查重」，不能再说可放心建档', () => {
    const hint = dedupEmptyHint('acme2', 'acme', true);
    expect(hint).not.toContain('可放心建档');
    expect(hint).toContain('关键词已修改');
  });

  it('还没查过时：输入足够长提示点击查重，太短时给输入引导', () => {
    expect(dedupEmptyHint('acme', '', false)).toContain('点击「立即查重」');
    expect(dedupEmptyHint('a', '', false)).toContain('输入公司名称');
  });
});
