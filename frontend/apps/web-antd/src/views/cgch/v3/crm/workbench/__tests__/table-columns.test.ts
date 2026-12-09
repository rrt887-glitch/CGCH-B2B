import { describe, expect, it } from 'vitest';

import {
  COMPACT_BREAKPOINT,
  customerTableColumns,
  customerTableScrollWidth,
  shouldOpenCustomerOnRowClick,
} from '../table-columns';

describe('客户列表表格列（BIZ-37 窄屏勾选框被遮挡）', () => {
  it('宽屏固定快捷操作列，窄屏不固定（避免压住勾选框）', () => {
    const wide = customerTableColumns(false);
    const compact = customerTableColumns(true);
    expect(wide.at(-1)!.fixed).toBe('right');
    expect(compact.at(-1)!.fixed).toBeUndefined();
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

  it('列 key 不重复', () => {
    const keys = customerTableColumns(true).map((c) => c.key);
    expect(new Set(keys).size).toBe(keys.length);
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
