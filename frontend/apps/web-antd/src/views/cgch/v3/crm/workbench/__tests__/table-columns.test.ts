import { describe, expect, it } from 'vitest';

import {
  COMPACT_BREAKPOINT,
  customerTableColumns,
  customerTableScrollWidth,
  defaultCustomerColumnPrefs,
  moveCustomerColumn,
  normalizeCustomerColumnPrefs,
  setCustomerColumnWidth,
  shiftCustomerColumn,
  shouldOpenCustomerOnRowClick,
  toggleCustomerColumnHidden,
} from '../table-columns';

describe('客户列表表格列（BIZ-37 窄屏勾选框被遮挡）', () => {
  it('宽屏固定快捷操作列，窄屏不固定（避免压住勾选框）', () => {
    const wide = customerTableColumns(false);
    const compact = customerTableColumns(true);
    expect(wide.at(-1)!.fixed).toBe('right');
    expect(compact.at(-1)!.fixed).toBeUndefined();
    expect(wide[0]!.fixed).toBe('left'); // 客户/公司固定在左
    expect(COMPACT_BREAKPOINT).toBe('(max-width: 1279px)');
  });

  it('横向滚动宽度等于所有列宽之和 + 勾选列，不能比实际列宽窄', () => {
    for (const compact of [false, true]) {
      const cols = customerTableColumns(compact);
      const sum = cols.reduce((n, c) => n + c.width, 0);
      expect(customerTableScrollWidth(cols)).toBe(sum + 48);
      expect(customerTableScrollWidth(cols)).toBeGreaterThanOrEqual(sum);
    }
  });

  it('列 key 不重复，包含新增的最新信息、备注与跟进小记', () => {
    const keys = customerTableColumns(true).map((c) => c.key);
    expect(new Set(keys).size).toBe(keys.length);
    expect(keys).toContain('tags');
    expect(keys).toContain('nature');
    expect(keys).toContain('latestMsg');
    expect(keys).toContain('remark');
    expect(keys).toContain('followup');
    // 触达进度紧跟在当前阶段之后；最新信息列紧跟在需求产品/预估金额之后，互不覆盖
    expect(keys.indexOf('outreach')).toBe(keys.indexOf('stage') + 1);
    expect(keys.indexOf('latestMsg')).toBe(keys.indexOf('board') + 1);
  });

  it('点勾选框 / 按钮时不要顺带打开客户详情', () => {
    const checkbox = document.createElement('span');
    checkbox.className = 'ant-checkbox-wrapper';
    expect(shouldOpenCustomerOnRowClick(checkbox)).toBe(false);

    const cell = document.createElement('td');
    cell.className = 'ant-table-selection-column';
    const inner = document.createElement('span');
    cell.appendChild(inner);
    expect(shouldOpenCustomerOnRowClick(inner)).toBe(false);

    const btn = document.createElement('button');
    expect(shouldOpenCustomerOnRowClick(btn)).toBe(false);

    const text = document.createElement('span');
    expect(shouldOpenCustomerOnRowClick(text)).toBe(true);
  });
});

describe('客户列表列设置（顺序 / 显隐 / 列宽）', () => {
  it('默认配置顺序符合需求：客户/公司最左、快捷操作最右', () => {
    const prefs = defaultCustomerColumnPrefs();
    expect(prefs.order[0]).toBe('buyer');
    expect(prefs.order.at(-1)).toBe('quick');
    expect(prefs.hidden).toEqual([]);
    expect(prefs.widths.buyer).toBe(235);
  });

  it('服务端旧配置缺新列时自动补齐；非法字段被丢弃；锁列位置固定', () => {
    const p = normalizeCustomerColumnPrefs({
      order: ['quick', 'remark', 'unknown', 'buyer', 'country'],
      hidden: ['remark', 'buyer', 'quick', 'ghost'],
      widths: { remark: 50, country: 9999, ghost: 100 },
    });
    expect(p.order[0]).toBe('buyer');
    expect(p.order.at(-1)).toBe('quick');
    expect(p.order).toContain('latestMsg');
    expect(p.order).toContain('followup');
    expect(p.order).not.toContain('unknown');
    // buyer / quick 锁定，不能被隐藏；ghost 丢弃
    expect(p.hidden).toEqual(['remark']);
    // 列宽夹紧到 [70, 600]
    expect(p.widths.remark).toBe(70);
    expect(p.widths.country).toBe(600);
    expect(p.widths.followup).toBe(200);
  });

  it('隐藏列不出现在最终列里，但配置仍保留它', () => {
    const prefs = toggleCustomerColumnHidden(defaultCustomerColumnPrefs(), 'research');
    const cols = customerTableColumns(false, prefs);
    expect(cols.map((c) => c.key)).not.toContain('research');
    expect(prefs.order).toContain('research');
  });

  it('锁定列不能被隐藏', () => {
    const base = defaultCustomerColumnPrefs();
    expect(toggleCustomerColumnHidden(base, 'buyer')).toBe(base);
    expect(toggleCustomerColumnHidden(base, 'quick')).toBe(base);
  });

  it('拖拽移动列：不能把锁定列拖走，也不能插到锁定列外侧', () => {
    const base = defaultCustomerColumnPrefs();
    expect(moveCustomerColumn(base, 'buyer', 'owner')).toBe(base);
    const moved = moveCustomerColumn(base, 'remark', 'country');
    expect(moved.order.indexOf('remark')).toBe(moved.order.indexOf('country') - 1);
    expect(moved.order[0]).toBe('buyer');
    expect(moved.order.at(-1)).toBe('quick');
  });

  it('弹窗上移/下移不会越过锁定列', () => {
    const base = defaultCustomerColumnPrefs();
    // 紧跟 buyer 的第一列上移无效（不能移到 buyer 前）
    const first = base.order[1]!;
    expect(shiftCustomerColumn(base, first, -1)).toBe(base);
    // 倒数第二列下移无效（不能移到 quick 后）
    const last = base.order[base.order.length - 2]!;
    expect(shiftCustomerColumn(base, last, 1)).toBe(base);
    const shifted = shiftCustomerColumn(base, 'remark', -1);
    expect(shifted.order.indexOf('remark')).toBe(base.order.indexOf('remark') - 1);
  });

  it('列宽可改且被夹紧', () => {
    const prefs = setCustomerColumnWidth(defaultCustomerColumnPrefs(), 'remark', 320);
    expect(prefs.widths.remark).toBe(320);
    expect(setCustomerColumnWidth(prefs, 'remark', 10).widths.remark).toBe(70);
    const cols = customerTableColumns(false, prefs);
    expect(cols.find((c) => c.key === 'remark')!.width).toBe(320);
  });
});
