import { describe, expect, it } from 'vitest';

import { digitsOf, isOwnNumber } from '../triage-own-number';

const own = new Set(['8613266280149']);
const ownLast10 = new Set(['13266280149']);

describe('isOwnNumber', () => {
  it('带国家码完全一致', () => {
    expect(isOwnNumber(['+8613266280149'], own)).toBe(true);
  });

  it('只有后 10 位一致也算本公司号码', () => {
    expect(isOwnNumber(['13266280149'], own)).toBe(true);
    expect(isOwnNumber(['+86 132-6628-0149'], ownLast10)).toBe(true);
  });

  it('买家号码不匹配', () => {
    expect(isOwnNumber(['+14155550123', 'buyer@example.com'], own)).toBe(
      false,
    );
  });

  it('本公司号码集合为空时一律不匹配（避免误过滤）', () => {
    expect(isOwnNumber(['+8613266280149'], new Set())).toBe(false);
  });

  it('号码过短不参与匹配', () => {
    expect(isOwnNumber(['12345'], own)).toBe(false);
  });
});

describe('digitsOf', () => {
  it('去掉 +、空格、横线', () => {
    expect(digitsOf('+86 132-6628-0149')).toBe('8613266280149');
    expect(digitsOf(null)).toBe('');
  });
});
