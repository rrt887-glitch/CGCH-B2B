import { describe, expect, it } from 'vitest';

import {
  hasTagSeparator,
  splitTagInput,
  TAG_INPUT_MAX_COUNT,
  TAG_NAME_MAX_LENGTH,
} from '../tag-input';

describe('splitTagInput', () => {
  it('英文逗号拆分', () => {
    expect(splitTagInput('高意向,VIP')).toEqual(['高意向', 'VIP']);
  });

  it('中文逗号拆分', () => {
    expect(splitTagInput('高意向，VIP')).toEqual(['高意向', 'VIP']);
  });

  it('顿号拆分（导入「高意向、VIP」不再生成组合标签）', () => {
    expect(splitTagInput('高意向、VIP')).toEqual(['高意向', 'VIP']);
  });

  it('中英文分号拆分', () => {
    expect(splitTagInput('高意向;VIP；重点客户')).toEqual([
      '高意向',
      'VIP',
      '重点客户',
    ]);
  });

  it('换行符拆分（Excel 单元格内 Alt+Enter 多行）', () => {
    expect(splitTagInput('高意向\nVIP')).toEqual(['高意向', 'VIP']);
    expect(splitTagInput('高意向\r\nVIP\r\n重点客户')).toEqual([
      '高意向',
      'VIP',
      '重点客户',
    ]);
    expect(splitTagInput('高意向\rVIP')).toEqual(['高意向', 'VIP']);
  });

  it('混合分隔符（可连续）拆分', () => {
    expect(splitTagInput('高意向, VIP，重点；复购、老客;新客')).toEqual([
      '高意向',
      'VIP',
      '重点',
      '复购',
      '老客',
      '新客',
    ]);
    expect(splitTagInput('A,,，B、、C;;；D')).toEqual(['A', 'B', 'C', 'D']);
  });

  it('空串 / 纯分隔符 / 纯空白返回空数组', () => {
    for (const raw of ['', '   ', ',,,', '，、；;', ' , ，、 ; ', '\r\n', '\t\n']) {
      expect(splitTagInput(raw)).toEqual([]);
    }
  });

  it('按小写去重并保留首次出现的顺序与写法', () => {
    expect(splitTagInput('VIP,高意向,vip,重点,Vip,高意向')).toEqual([
      'VIP',
      '高意向',
      '重点',
    ]);
  });

  it('去掉每个名称首尾空白（含制表符）', () => {
    expect(splitTagInput('  高意向 ,\tVIP、 批发商  ,  品牌商  ')).toEqual([
      '高意向',
      'VIP',
      '批发商',
      '品牌商',
    ]);
  });

  it('单个名称超过 100 字符时截断到 100 字符', () => {
    const long = '标'.repeat(140);
    const result = splitTagInput(`${long},VIP`);
    expect(result[0]).toHaveLength(TAG_NAME_MAX_LENGTH);
    expect(result[0]).toBe('标'.repeat(100));
    expect(result[1]).toBe('VIP');
  });

  it('恰好 100 字符的名称不被截断', () => {
    const exact = 'A'.repeat(TAG_NAME_MAX_LENGTH);
    expect(splitTagInput(exact)).toEqual([exact]);
  });

  it('截断后相同的名称按去重只保留一次', () => {
    const result = splitTagInput(`${'A'.repeat(100)}x,${'A'.repeat(100)}y`);
    expect(result).toEqual(['A'.repeat(100)]);
  });

  it('最多返回 50 个（去重后计数，后续名称被丢弃）', () => {
    const raw = Array.from({ length: 60 }, (_, i) => `标签${i + 1}`).join('、');
    const result = splitTagInput(raw);
    expect(result).toHaveLength(TAG_INPUT_MAX_COUNT);
    expect(result[0]).toBe('标签1');
    expect(result[49]).toBe('标签50');
  });

  it('重复名称不占用 50 个名额', () => {
    const raw = [
      ...Array.from({ length: 50 }, (_, i) => `T${i + 1}`),
      'T1',
      't2',
      'EXTRA',
    ].join(',');
    const result = splitTagInput(raw);
    expect(result).toHaveLength(TAG_INPUT_MAX_COUNT);
    expect(result).not.toContain('EXTRA');
  });
});

describe('hasTagSeparator', () => {
  it('单个名称不含分隔符', () => {
    expect(hasTagSeparator('VIP')).toBe(false);
    expect(hasTagSeparator('高意向')).toBe(false);
    expect(hasTagSeparator('')).toBe(false);
  });

  it('包含任一分隔符即视为多个名称', () => {
    for (const raw of ['A,B', 'A，B', 'A、B', 'A;B', 'A；B', 'A\nB', 'A\r\nB']) {
      expect(hasTagSeparator(raw)).toBe(true);
    }
  });
});
