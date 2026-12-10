/**
 * 客户列表（表格视图）的列定义与点击判定。
 *
 * BIZ-37：窄屏时右侧「快捷操作」列固定（fixed: 'right'）会压住前面的勾选框，
 * 点勾选框反而打开客户详情。这里把两件事抽成纯函数便于单测：
 * 1. 窄屏不固定快捷操作列（跟随横向滚动），宽屏才固定；
 * 2. 表格滚动宽度按所有列宽之和计算，不能写死比实际窄，否则固定列的定位会算错。
 */

export interface CustomerTableColumn {
  align?: 'right';
  fixed?: 'right';
  key: string;
  title: string;
  width: number;
}

/** 勾选列宽度（antd rowSelection 自己渲染，不在 columns 里） */
export const SELECTION_COLUMN_WIDTH = 48;

/** 窄屏断点：低于它就不固定「快捷操作」列 */
export const COMPACT_BREAKPOINT = '(max-width: 1279px)';

export function customerTableColumns(compact: boolean): CustomerTableColumn[] {
  return [
    { title: '客户 / 公司', key: 'buyer', width: 235 },
    { title: '国家与当地时间', key: 'country', width: 155 },
    { title: '当前阶段', key: 'stage', width: 125 },
    { title: '需求产品 / 预估金额', key: 'board', width: 215 },
    { title: '来源 / 创建日期', key: 'origin', width: 155 },
    { title: 'AI 背调', key: 'research', width: 110 },
    { title: '下次跟进提醒', key: 'next', width: 160 },
    { title: '负责人', key: 'owner', width: 85 },
    compact
      ? { title: '快捷操作', key: 'quick', width: 210, align: 'right' }
      : { title: '快捷操作', key: 'quick', width: 210, align: 'right', fixed: 'right' },
  ];
}

/** 表格横向滚动宽度：所有列 + 勾选列，保证固定列定位准确 */
export function customerTableScrollWidth(columns: CustomerTableColumn[]): number {
  return columns.reduce((n, c) => n + (c.width || 0), SELECTION_COLUMN_WIDTH);
}

/** 行点击是否应该打开客户详情：勾选框、按钮、链接、输入框等交互控件上的点击不触发 */
export function shouldOpenCustomerOnRowClick(target: EventTarget | null): boolean {
  const el = target as HTMLElement | null;
  if (!el || typeof el.closest !== 'function') return true;
  return !el.closest(
    'button, a, input, label, .ant-checkbox-wrapper, .ant-table-selection-column, .ant-table-row-expand-icon',
  );
}
