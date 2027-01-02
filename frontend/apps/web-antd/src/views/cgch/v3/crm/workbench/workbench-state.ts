/**
 * CRM 工作台交互状态纯函数（筛选互斥 / 看板重试 / 旧结果判定 / 查重提示文案）。
 *
 * 背景：
 * - 快捷筛选（星标重点、到期需跟进）只统计未暂缓客户，后端 followDue 也强制 archived=false；
 *   已暂缓视图与快捷筛选必须互斥，否则徽标是未暂缓数量、列表却是另一批（甚至恒为空）。
 * - 看板「加载更多」失败后重试必须继续追加，而不是回到第 1 页覆盖已加载卡片。
 * - 列表 / 统计加载失败会保留旧数据：条件已变化时，必须能判断页面上的结果是否属于当前筛选。
 * - 查重命中无查看权限的客户时后端只回传脱敏信息，前端不能拼接真实姓名。
 */
import type {
  CrmCustomerDuplicateCheckReqVO,
  CrmCustomerDuplicateHit,
} from '#/api/crm/customer';

export type ActiveStage = 'archived' | null | number;
export type QuickChip = 'all' | 'due' | 'starred';

export interface StageChipState {
  activeStage: ActiveStage;
  quickChip: QuickChip;
}

/** 进入 / 离开「已暂缓」：进入时快捷筛选一律回到「全部」，快捷筛选始终作用于未暂缓列表 */
export function toggleArchivedStage(state: StageChipState): StageChipState {
  if (state.activeStage === 'archived') {
    return { activeStage: null, quickChip: 'all' };
  }
  return { activeStage: 'archived', quickChip: 'all' };
}

/**
 * 切换快捷筛选：当前在已暂缓视图时先回到未暂缓列表（activeStage=null），再应用该快捷筛选；
 * 否则按常规点击开 / 关。
 */
export function toggleQuickChip(
  state: StageChipState,
  chip: Exclude<QuickChip, 'all'>,
): StageChipState {
  if (state.activeStage === 'archived') {
    return { activeStage: null, quickChip: chip };
  }
  return {
    activeStage: state.activeStage,
    quickChip: state.quickChip === chip ? 'all' : chip,
  };
}

/**
 * agenda 路由（?tab=agenda）进入「到期需跟进」：必须离开已暂缓。
 * 否则 archived=true 与 followDue=true 同时下发，后端强制 archived=false，列表恒为空。
 */
export function agendaChipState(): StageChipState {
  return { activeStage: null, quickChip: 'due' };
}

export interface KanbanRetryState {
  /** 上次失败的是否是追加请求；null 表示未知（兼容旧状态，按已加载情况推断） */
  failedAppend: boolean | null;
  loadedRows: number;
  pageNo: number;
}

/**
 * 看板列失败重试策略：
 * - 追加失败：继续 append=true（从 col.pageNo + 1 重取失败的那一页）；
 * - 首屏 / 刷新失败：append=false（从第 1 页重新加载）。
 */
export function resolveKanbanRetryAppend(state: KanbanRetryState): boolean {
  if (state.failedAppend !== null) return state.failedAppend;
  return state.loadedRows > 0 && state.pageNo > 0;
}

/** 把查询对象序列化成稳定 key（忽略 undefined 字段，键排序），用于判断结果是否属于当前筛选 */
export function stableQueryKey(query: Record<string, unknown>): string {
  const normalize = (value: unknown): unknown => {
    if (Array.isArray(value)) return value.map((item) => normalize(item));
    if (value && typeof value === 'object') {
      const record = value as Record<string, unknown>;
      const sorted: Record<string, unknown> = {};
      for (const key of Object.keys(record).toSorted()) {
        if (record[key] !== undefined) sorted[key] = normalize(record[key]);
      }
      return sorted;
    }
    return value;
  };
  return JSON.stringify(normalize(query));
}

/** 当前结果是否已不属于上一次成功加载的筛选（必须有成功记录，且 key 不一致才算过期） */
export function isFilterStale(
  lastSuccessKey: null | string,
  currentKey: string,
): boolean {
  return lastSuccessKey !== null && lastSuccessKey !== currentKey;
}

/**
 * 查重命中提示：任一命中为脱敏（当前账号无查看权限）时，使用不含姓名的通用文案；
 * 全部可见时保留列出姓名文案，但不再把「公司名」写成单独触发重复的条件。
 * 返回 null 表示没有命中；兼容旧后端返回的对象没有 masked 字段。
 */
export function buildDuplicateNotice(
  hits: ReadonlyArray<CrmCustomerDuplicateHit | null | undefined>,
): null | string {
  const list = hits.filter((hit): hit is CrmCustomerDuplicateHit =>
    Boolean(hit),
  );
  if (list.length === 0) return null;
  if (list.some((hit) => Boolean(hit.masked))) {
    return '客户列表里已存在重复客户（含其他同事负责的客户），请勿重复建档';
  }
  const names = list
    .map((hit) => `「${hit.name || hit.companyName || `#${hit.id ?? '?'}`}」`)
    .join('、');
  return `客户列表里已有${names}，与本次填写的姓名、邮箱或号码重复，请勿重复建档`;
}

/**
 * 新建客户查重请求：与保存时的姓名口径保持一致。
 * 只填公司名时，保存会把公司名同时作为客户名称（name），因此查重也必须用公司名作为 name，
 * 否则「只填公司名」会预检通过、保存时却被后端按名称判重拦住。
 */
export function buildCreateDuplicateQuery(input: {
  companyName?: string;
  email?: string;
  name?: string;
  whatsapp?: string;
}): CrmCustomerDuplicateCheckReqVO {
  const name = String(input.name ?? '').trim();
  const companyName = String(input.companyName ?? '').trim();
  return {
    name: name || companyName || undefined,
    companyName: companyName || undefined,
    email: String(input.email ?? '').trim() || undefined,
    whatsapp: String(input.whatsapp ?? '').trim() || undefined,
  };
}

export type WorkbenchScope = 'all' | 'mine' | 'sub';

/**
 * 负责人筛选值在某个数据范围内是否可达：
 * - 全公司：任意成员；
 * - 我的客户（sceneType=1）：仅自己；
 * - 下属团队（sceneType=3）：仅下属（后端按 owner_user_id IN 下属列表过滤，不含自己）。
 * 不可达的负责人筛选叠加在范围条件上会让列表恒为空，前端选项与选择都应据此收敛。
 */
export function isOwnerAllowedInScope(
  scope: WorkbenchScope,
  ownerId: number | undefined,
  myUserId: number | undefined,
  subordinateUserIds: ReadonlyArray<number>,
): boolean {
  if (ownerId === undefined) return true;
  if (scope === 'all') return true;
  if (scope === 'mine') return ownerId === myUserId;
  return subordinateUserIds.includes(ownerId);
}
