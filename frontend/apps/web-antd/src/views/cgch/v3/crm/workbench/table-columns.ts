/**
 * 客户列表（表格视图）的列定义、个人列设置与点击判定。
 *
 * BIZ-37：窄屏时右侧「快捷操作」列固定（fixed: 'right'）会压住前面的勾选框，
 * 点勾选框反而打开客户详情。这里把两件事抽成纯函数便于单测：
 * 1. 窄屏不固定快捷操作列（跟随横向滚动），宽屏才固定；
 * 2. 表格滚动宽度按所有列宽之和计算，不能写死比实际窄，否则固定列的定位会算错。
 *
 * 2026-12 客户管理优化：
 * - 新增「备注」「跟进小记」两列；
 * - 支持列设置：字段顺序 / 显示隐藏 / 列宽，按登录用户保存到服务端（见 CustomerColumnPrefs）。
 */

export interface CustomerTableColumn {
  align?: 'right';
  fixed?: 'left' | 'right';
  key: string;
  title: string;
  width: number;
}

/** 列定义（含默认宽度、是否锁定：客户/公司与快捷操作固定且不可隐藏） */
export interface CustomerColumnDef {
  align?: 'right';
  fixed?: 'left' | 'right';
  key: string;
  locked?: boolean;
  title: string;
  width: number;
}

/** 列顺序 / 显隐 / 列宽的个人配置（与后端 crm_customer_list_pref.config 一致） */
export interface CustomerColumnPrefs {
  order: string[];
  hidden: string[];
  widths: Record<string, number>;
}

/** 勾选列宽度（antd rowSelection 自己渲染，不在 columns 里） */
export const SELECTION_COLUMN_WIDTH = 48;

/** 窄屏断点：低于它就不固定「快捷操作」列 */
export const COMPACT_BREAKPOINT = '(max-width: 1279px)';

/** 列宽可调范围 */
export const COLUMN_WIDTH_MIN = 70;
export const COLUMN_WIDTH_MAX = 600;

/** 全部列定义（默认顺序）：客户/公司固定在左，快捷操作固定在右 */
export const CUSTOMER_COLUMN_DEFS: CustomerColumnDef[] = [
  { title: '客户 / 公司', key: 'buyer', width: 235, locked: true, fixed: 'left' },
  { title: '客户标签', key: 'tags', width: 170 },
  { title: '客户性质', key: 'nature', width: 120 },
  { title: '国家与当地时间', key: 'country', width: 155 },
  { title: '当前阶段', key: 'stage', width: 125 },
  { title: '触达进度', key: 'outreach', width: 155 },
  { title: '需求产品 / 预估金额', key: 'board', width: 215 },
  { title: '最新信息', key: 'latestMsg', width: 210 },
  { title: '备注', key: 'remark', width: 180 },
  { title: '跟进小记', key: 'followup', width: 200 },
  { title: '来源 / 创建日期', key: 'origin', width: 155 },
  { title: 'AI 背调', key: 'research', width: 110 },
  { title: '下次跟进提醒', key: 'next', width: 160 },
  { title: '负责人', key: 'owner', width: 85 },
  { title: '快捷操作', key: 'quick', width: 210, align: 'right', locked: true, fixed: 'right' },
];

const DEF_BY_KEY = new Map(CUSTOMER_COLUMN_DEFS.map((d) => [d.key, d]));

/** 锁定列：始终显示且不能拖动/隐藏 */
export const LOCKED_COLUMN_KEYS = CUSTOMER_COLUMN_DEFS.filter((d) => d.locked).map(
  (d) => d.key,
);

export function isLockedColumn(key: string): boolean {
  return Boolean(DEF_BY_KEY.get(key)?.locked);
}

export function clampColumnWidth(width: number): number {
  if (!Number.isFinite(width)) return COLUMN_WIDTH_MIN;
  return Math.min(COLUMN_WIDTH_MAX, Math.max(COLUMN_WIDTH_MIN, Math.round(width)));
}

/** 系统默认列设置（恢复默认用） */
export function defaultCustomerColumnPrefs(): CustomerColumnPrefs {
  return {
    order: CUSTOMER_COLUMN_DEFS.map((d) => d.key),
    hidden: [],
    widths: Object.fromEntries(CUSTOMER_COLUMN_DEFS.map((d) => [d.key, d.width])),
  };
}

/**
 * 把服务端返回/本地缓存的任意结构整理成合法配置：
 * - 丢弃不存在的字段；补齐新增列（插在「快捷操作」之前，避免升级后新列消失）
 * - 「客户/公司」固定在第一位，「快捷操作」固定在最后一位
 * - 锁定列不可隐藏；未知隐藏字段丢弃；列宽夹在 [70, 600]
 */
export function normalizeCustomerColumnPrefs(raw: unknown): CustomerColumnPrefs {
  const defaults = defaultCustomerColumnPrefs();
  const src = (raw && typeof raw === 'object' ? raw : {}) as Partial<CustomerColumnPrefs>;
  const orderIn = Array.isArray(src.order) ? src.order : [];
  const order: string[] = [];
  for (const k of orderIn) {
    if (typeof k === 'string' && DEF_BY_KEY.has(k) && !order.includes(k)) order.push(k);
  }
  // 补齐缺失列（保持默认相对顺序，插在 quick 之前）
  const missing = defaults.order.filter((k) => !order.includes(k));
  const quickAt = order.indexOf('quick');
  const insertAt = quickAt >= 0 ? quickAt : order.length;
  order.splice(insertAt, 0, ...missing.filter((k) => k !== 'quick'));
  if (!order.includes('quick')) order.push('quick');
  // 锁定列位置：buyer 最前、quick 最后
  const withoutLocked = order.filter((k) => k !== 'buyer' && k !== 'quick');
  const normalizedOrder = ['buyer', ...withoutLocked, 'quick'];

  const hiddenIn = Array.isArray(src.hidden) ? src.hidden : [];
  const hidden = hiddenIn.filter(
    (k): k is string => typeof k === 'string' && DEF_BY_KEY.has(k) && !isLockedColumn(k),
  );

  const widthsIn: Record<string, unknown> =
    src.widths && typeof src.widths === 'object' ? (src.widths as Record<string, unknown>) : {};
  const widths: Record<string, number> = {};
  for (const d of CUSTOMER_COLUMN_DEFS) {
    const w = Number(widthsIn[d.key]);
    widths[d.key] = Number.isFinite(w) ? clampColumnWidth(w) : d.width;
  }
  return { order: normalizedOrder, hidden: [...new Set(hidden)], widths };
}

/** 生成 antd Table 的列：按个人配置顺序、隐藏列、列宽；固定列按规范处理 */
export function customerTableColumns(
  compact: boolean,
  prefs?: CustomerColumnPrefs,
): CustomerTableColumn[] {
  const p = prefs ? normalizeCustomerColumnPrefs(prefs) : defaultCustomerColumnPrefs();
  const hidden = new Set(p.hidden);
  const cols: CustomerTableColumn[] = [];
  for (const key of p.order) {
    if (hidden.has(key)) continue;
    const def = DEF_BY_KEY.get(key);
    if (!def) continue;
    const col: CustomerTableColumn = {
      key: def.key,
      title: def.title,
      width: p.widths[key] ?? def.width,
    };
    if (def.align) col.align = def.align;
    if (def.fixed === 'left') col.fixed = 'left';
    // BIZ-37：窄屏不固定快捷操作列，避免压住勾选框
    if (def.fixed === 'right' && !compact) col.fixed = 'right';
    cols.push(col);
  }
  return cols;
}

/** 表格横向滚动宽度：所有列 + 勾选列，保证固定列定位准确 */
export function customerTableScrollWidth(columns: CustomerTableColumn[]): number {
  return columns.reduce((n, c) => n + (c.width || 0), SELECTION_COLUMN_WIDTH);
}

/** 把 fromKey 列移动到 toKey 列的位置（拖拽表头 / 弹窗排序共用） */
export function moveCustomerColumn(
  prefs: CustomerColumnPrefs,
  fromKey: string,
  toKey: string,
): CustomerColumnPrefs {
  if (fromKey === toKey || isLockedColumn(fromKey)) return prefs;
  if (!DEF_BY_KEY.has(fromKey) || !DEF_BY_KEY.has(toKey)) return prefs;
  const order = prefs.order.filter((k) => k !== fromKey);
  const at = order.indexOf(toKey);
  if (at < 0) return prefs;
  order.splice(at, 0, fromKey);
  // 锁定列位置不能被挤掉
  const withoutLocked = order.filter((k) => k !== 'buyer' && k !== 'quick');
  return { ...prefs, order: ['buyer', ...withoutLocked, 'quick'] };
}

/** 弹窗里的上移/下移（locked 列不参与移动） */
export function shiftCustomerColumn(
  prefs: CustomerColumnPrefs,
  key: string,
  delta: -1 | 1,
): CustomerColumnPrefs {
  if (isLockedColumn(key)) return prefs;
  const index = prefs.order.indexOf(key);
  const target = index + delta;
  if (index <= 0 || target <= 0 || target >= prefs.order.length - 1) return prefs;
  if (isLockedColumn(prefs.order[target]!)) return prefs;
  return moveCustomerColumn(prefs, key, prefs.order[target]!);
}

export function setCustomerColumnWidth(
  prefs: CustomerColumnPrefs,
  key: string,
  width: number,
): CustomerColumnPrefs {
  if (!DEF_BY_KEY.has(key)) return prefs;
  return { ...prefs, widths: { ...prefs.widths, [key]: clampColumnWidth(width) } };
}

/** 切换列显隐；返回 { prefs, changed }，锁定列不可隐藏 */
export function toggleCustomerColumnHidden(
  prefs: CustomerColumnPrefs,
  key: string,
  hidden?: boolean,
): CustomerColumnPrefs {
  if (!DEF_BY_KEY.has(key) || isLockedColumn(key)) return prefs;
  const nextHidden = new Set(prefs.hidden);
  const shouldHide = hidden === undefined ? !nextHidden.has(key) : hidden;
  if (shouldHide) nextHidden.add(key);
  else nextHidden.delete(key);
  return { ...prefs, hidden: [...nextHidden] };
}

/** 行点击是否应该打开客户详情：勾选框、按钮、链接、输入框等交互控件上的点击不触发 */
export function shouldOpenCustomerOnRowClick(target: EventTarget | null): boolean {
  const el = target as HTMLElement | null;
  if (!el || typeof el.closest !== 'function') return true;
  return !el.closest(
    'button, a, input, label, .ant-checkbox-wrapper, .ant-table-selection-column, .ant-table-row-expand-icon',
  );
}
