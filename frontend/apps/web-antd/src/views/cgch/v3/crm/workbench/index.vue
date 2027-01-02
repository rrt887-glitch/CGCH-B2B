<script lang="ts" setup>
/**
 * 外贸 B2B 客户管理主工作台（极简直觉版）：
 * - 去黑话、零隐藏规则：只保留「⭐ 星标重点」（点星星标记）与「📅 到期需跟进」（在卡片/抽屉直接点『设跟进提醒』设定日期）
 * - 看板卡片极度清爽：去掉无字谜语小图标与千篇一律的阶段口号，底部直接提供直观的「📅 设跟进提醒」与「转交」
 * - 3 大纯业务板块（客户管道 · 公海淘金 · 成交订单）+ 右上角「分流与规则」抽屉
 */
import type { LatestResearch } from '#/api/channel/research';
import type { CgchCrmApi } from '#/api/crm/cgch';

import {
  computed,
  defineAsyncComponent,
  h,
  nextTick,
  onActivated,
  onBeforeUnmount,
  onDeactivated,
  onMounted,
  reactive,
  ref,
  watch,
} from 'vue';
import { useRoute, useRouter } from 'vue-router';

import { useMediaQuery } from '@vueuse/core';

import { useAccess } from '@vben/access';
import { DICT_TYPE } from '@vben/constants';
import { getDictOptions } from '@vben/hooks';
import { IconifyIcon } from '@vben/icons';
import { downloadFileFromBlobPart } from '@vben/utils';
import { useUserStore } from '@vben/stores';

import { generateCase } from '#/api/channel/cases';

import {
  AutoComplete,
  Checkbox,
  DatePicker,
  Drawer,
  Empty,
  Input,
  InputNumber,
  message,
  Modal,
  Popover,
  RangePicker,
  Select,
  Spin,
  Table,
  Tooltip,
  Upload,
} from 'ant-design-vue';
import dayjs from 'dayjs';

import { createResearch, getLatestResearch } from '#/api/channel/research';
import AiHealthBanner, {
  useTenantAiStatus,
} from '#/components/apple/AiHealthBanner.vue';
import {
  getOutreachByCustomers,
  type OutreachCustomerProgress,
} from '#/api/channel/outreach';
import OutreachProgressBar from '#/components/cgch/OutreachProgressBar.vue';
import { fmtDateTime } from '#/utils/datetime';
import { getCustomerNatureList, getTagList } from '#/api/crm/cgch';
import { getCluePage } from '#/api/crm/clue';
import {
  checkCustomerDuplicate,
  createCustomer,
  exportCustomer,
  exportImportFailureExcel,
  getCustomerListPref,
  getCustomerPage,
  getCustomerPipelineStats,
  importCustomer,
  importCustomerTemplate,
  putCustomerPool,
  saveCustomerListPref,
  transferCustomer,
  updateCustomer,
  updateCustomerStage,
} from '#/api/crm/customer';
import { getSimpleUserList } from '#/api/system/user';
import { COUNTRY_OPTIONS } from '#/views/cgch/crm/shared/countries';
import {
  countryName,
  crmAvatarBg,
  crmInitial,
  levelLabel,
  sourceLabel,
} from '#/views/cgch/v3/crm/components/shared';
import DemandProductSelect, {
  refreshDemandProducts,
  resolveDemandProductNames,
  sharedDemandProducts,
} from '#/views/cgch/v3/crm/components/DemandProductSelect.vue';
import TagOrNatureSelect from '#/views/cgch/v3/crm/components/TagOrNatureSelect.vue';

import SettingsView from '../settings.vue';
import {
  buildSafeCustomerPayload,
  quickCreateFollowUp,
  saveCustomerDealBoard,
  toggleCustomerStarred,
} from './crm-actions';
// 抽屉默认不渲染：按需加载，CRM 首屏少下载两个抽屉的体积
const CustomerDrawer = defineAsyncComponent({
  loader: () => import('./customer-drawer.vue'),
  delay: 120,
});
import type { CustomerColumnPrefs } from './table-columns';
import type {
  CrmCustomerDuplicateHit,
  CrmCustomerImportFailure,
  CrmCustomerPageReqVO,
  CrmCustomerPipelineStats,
  CrmCustomerScopeOptions,
  CrmCustomerStatsBlock,
} from '#/api/crm/customer';
import type { ActiveStage, QuickChip } from './workbench-state';
import {
  COMPACT_BREAKPOINT,
  CUSTOMER_COLUMN_DEFS,
  customerTableColumns,
  customerTableScrollWidth,
  defaultCustomerColumnPrefs,
  isLockedColumn,
  moveCustomerColumn,
  normalizeCustomerColumnPrefs,
  setCustomerColumnWidth,
  shiftCustomerColumn,
  shouldOpenCustomerOnRowClick,
  toggleCustomerColumnHidden,
} from './table-columns';
import {
  agendaChipState,
  buildCreateDuplicateQuery,
  buildDuplicateNotice,
  isFilterStale,
  isOwnerAllowedInScope,
  resolveKanbanRetryAppend,
  stableQueryKey,
  toggleArchivedStage as toggleArchivedStageState,
  toggleQuickChip as toggleQuickChipState,
} from './workbench-state';
import { isValidEmail, isValidPhone } from './customer-input';
import {
  analyzeCustomerHealth,
  corporateDomain,
  countryFlag,
  countryFromEmailTld,
  countryFromPhoneDigits,
  formatDealMoney,
  getBuyerLocalClock,
  getNextStageMeta,
  getStageMeta,
  parseDealBoard,
  PIPELINE_STAGES,
  serializeDealBoard,
  sumAmountsToUsd,
  toUsdAmount,
} from './deal-meta';
import OrdersPanel from './orders-panel.vue';
import PoolPanel from './pool-panel.vue';
import QuickOrderModal from './quick-order-modal.vue';
const DedupCleanupModal = defineAsyncComponent(
  () => import('./dedup-cleanup-modal.vue'),
);
const TriageDrawer = defineAsyncComponent({
  loader: () => import('./triage-drawer.vue'),
  delay: 120,
});
import { cleanTriagePreview } from './triage-note';

defineOptions({ name: 'CgchCrmWorkbench' });

const ClawView = defineAsyncComponent(() => import('../claw.vue'));

type MainTab = 'order' | 'pipeline' | 'pool';
type ViewMode = 'kanban' | 'table';

const route = useRoute();
const router = useRouter();
const userStore = useUserStore();
const { hasAccessByCodes } = useAccess();
const myUserId = computed(() => userStore.userInfo?.id);
const isAdminRole = computed(() =>
  (userStore.userRoles || []).some((r) =>
    ['crm_admin', 'super_admin', 'tenant_admin'].includes(r),
  ),
);
const canCreateCustomer = computed(
  () => isAdminRole.value || hasAccessByCodes(['crm:customer:create']),
);
const canImportCustomer = computed(
  () => isAdminRole.value || hasAccessByCodes(['crm:customer:import']),
);
const canExportCustomer = computed(
  () => isAdminRole.value || hasAccessByCodes(['crm:customer:export']),
);
const canDedupCustomer = computed(
  () => isAdminRole.value || hasAccessByCodes(['crm:customer:dedup']),
);

/** 兼容左侧主导航「CRM 智枢」（/v3/crm?tab=salesmind） */
const isSalesmind = computed(() => route.query.tab === 'salesmind');

const mainTab = ref<MainTab>('pipeline');
/** 公海面板的子视图：pool（公海客户）/ dedup（全库查重）；由 ?view=dedup 深链进入 */
const poolView = ref<'dedup' | 'pool'>('pool');
const savedViewPref = localStorage.getItem('cgch_crm_pipeline_view_v2');
const viewMode = ref<ViewMode>(
  savedViewPref === 'table' || savedViewPref === 'kanban'
    ? (savedViewPref as ViewMode)
    : typeof window !== 'undefined' && window.innerWidth < 1360
      ? 'table'
      : 'kanban',
);
const guideCollapsed = ref(
  localStorage.getItem('cgch_crm_guide_collapsed_v2') !== '0',
);
function toggleGuideCollapsed(next?: boolean) {
  guideCollapsed.value = next ?? !guideCollapsed.value;
  localStorage.setItem(
    'cgch_crm_guide_collapsed_v2',
    guideCollapsed.value ? '1' : '0',
  );
}
const { aiHealth } = useTenantAiStatus();
const searchInputRef = ref<any>(null);
const moreFilterOpen = ref(false);
const extraFilterCount = computed(
  () =>
    Number(filterCountries.value.length > 0) +
    Number(Boolean(filterProduct.value.trim())) +
    Number(Boolean(filterDateRange.value?.[0] && filterDateRange.value?.[1])) +
    Number(Boolean(filterOwnerId.value)) +
    Number(Boolean(filterSource.value)) +
    Number(Boolean(filterFormSource.value.trim())) +
    Number(Boolean(filterLevel.value)) +
    Number(Boolean(filterTagId.value)) +
    Number(Boolean(filterNatureId.value)),
);
/**
 * 切换主视图时同步地址栏（?tab=order / pool），刷新、收藏、发给同事才能回到同一页签。
 * 注意左侧主导航「CRM 智枢」用的是 ?tab=salesmind，那种场景不覆盖。
 */
function setMainTab(next: MainTab) {
  mainTab.value = next;
  if (next === 'pool') poolView.value = 'pool';
  const query: Record<string, any> = { ...route.query };
  if (query.tab === 'salesmind') return;
  delete query.view;
  if (next === 'pipeline') delete query.tab;
  else query.tab = next;
  if (JSON.stringify(query) === JSON.stringify(route.query)) return;
  void router.replace({ query });
}

function setViewMode(m: ViewMode) {
  viewMode.value = m;
  tablePage.value = 1;
  selectedIds.value = [];
  localStorage.setItem('cgch_crm_pipeline_view_v2', m);
  // 切换视图后立即为「新视图」取当前筛选下的数据（列表当前页 / 看板各阶段列）
  if (!isSalesmind.value) void loadPipeline();
}

// 客户数据、成员列表与标签
const researchMap = ref<Record<number, LatestResearch>>({});
const tags = ref<CgchCrmApi.TreeNode[]>([]);
const natures = ref<CgchCrmApi.CustomerNature[]>([]);
const simpleUsers = ref<{ id: number; nickname: string }[]>([]);

// ===== 服务端分页 / 统计 / 看板列状态 =====
/** 表格每页条数可选项（后端 pageSize ≤ 200） */
const TABLE_PAGE_SIZES = [20, 50, 100, 200];
const TABLE_PAGE_SIZE_OPTIONS = TABLE_PAGE_SIZES.map(String);
/** 看板每列每页条数（列内「加载更多」按独立页码向后端翻页） */
const KANBAN_COLUMN_PAGE_SIZE = 20;

const tablePage = ref(1);
const tablePageSize = ref(20);
const tableTotal = ref(0);
/** 列表当前页原始客户（只存当前页），展示用派生见 enrichedTableRows */
const tableRows = ref<any[]>([]);
const tableLoading = ref(false);
/** 列表加载失败（保留旧数据；当前条件与旧数据是否一致见 tableStale） */
const tableError = ref(false);
/** 最近一次成功加载列表的筛选 + 分页 key：用于识别「页面上的旧结果不属于当前筛选」 */
const lastTableSuccessKey = ref<null | string>(null);
/** 上一次成功加载的分页状态：翻页失败时回退，保证分页器与已展示数据一致 */
const tableLoadedPage = ref(1);
const tableLoadedSize = ref(20);
let tableSeq = 0;

interface KanbanColumnState {
  error: boolean;
  /** 上次失败的是否为「加载更多」：重试时据此决定 append，避免把已加载卡片重置到第 1 页 */
  failedAppend: boolean | null;
  loading: boolean;
  pageNo: number;
  rows: any[];
  total: number;
}
const kanbanState = reactive<Record<number, KanbanColumnState>>({});
for (const st of PIPELINE_STAGES) {
  kanbanState[st.value] = {
    rows: [],
    total: 0,
    pageNo: 0,
    loading: false,
    error: false,
    failedAppend: null,
  };
}
const kanbanSeqs: Record<number, number> = {};

/** 工作台统计：scope 只随数据权限 / 范围变化；filtered 跟随搜索与筛选（忽略当前选中阶段） */
const stats = ref<CrmCustomerPipelineStats | null>(null);
/** 首次渲染即视为统计加载中：避免 onMounted 请求发出前闪出「还没有客户」新手引导 */
const statsLoading = ref(true);
const statsError = ref(false);
/** 最近一次成功加载统计的筛选 key：用于提示阶段计数 / 金额是否仍属于上次筛选 */
const lastStatsSuccessKey = ref<null | string>(null);
let statsSeq = 0;

const isKanbanActive = computed(
  () => viewMode.value === 'kanban' && activeStage.value !== 'archived',
);
const kanbanLoading = computed(() =>
  PIPELINE_STAGES.some((st) => Boolean(kanbanState[st.value]?.loading)),
);
/** 列表 / 看板 / 统计任一在加载都转 Spin，避免首屏统计未回时闪出空态或 0 计数 */
const loading = computed(
  () =>
    statsLoading.value ||
    (isKanbanActive.value ? kanbanLoading.value : tableLoading.value),
);

// 每分钟刷新买家当地日夜时钟
const clockTick = ref(Date.now());
let clockTimer: null | ReturnType<typeof setInterval> = null;

// 管道筛选状态（管理员默认看「全公司客户」，普通业务员默认看「我的客户」）
const sceneScope = ref<'all' | 'mine' | 'sub'>(
  isAdminRole.value ? 'all' : 'mine',
);
const activeStage = ref<'archived' | null | number>(null);
const quickChip = ref<QuickChip>('all');
const keyword = ref('');
/** 已生效的关键词：输入后 300ms 防抖再下推后端；回车立即生效 */
const keywordApplied = ref('');
let keywordTimer: ReturnType<typeof setTimeout> | undefined;
function applyKeywordNow() {
  if (keywordTimer) {
    clearTimeout(keywordTimer);
    keywordTimer = undefined;
  }
  if (keywordApplied.value !== keyword.value) {
    keywordApplied.value = keyword.value;
  }
}
watch(keyword, (v) => {
  if (keywordTimer) clearTimeout(keywordTimer);
  if (!v) {
    keywordTimer = undefined;
    keywordApplied.value = '';
    return;
  }
  keywordTimer = setTimeout(() => {
    keywordTimer = undefined;
    keywordApplied.value = v;
  }, 300);
});
onBeforeUnmount(() => {
  if (keywordTimer) clearTimeout(keywordTimer);
});
const filterCountries = ref<string[]>([]);
const filterProduct = ref('');
const filterDateRange = ref<[string, string] | undefined>();
const filterSource = ref<number | undefined>();
const filterFormSource = ref('');
const filterLevel = ref<number | undefined>();
const filterTagId = ref<number | undefined>();
const filterNatureId = ref<number | undefined>();
const filterOwnerId = ref<number | undefined>();
const LEVEL_FILTER_OPTIONS = [
  { label: 'A类客户', value: 1 },
  { label: 'B类客户', value: 2 },
  { label: 'C类客户', value: 3 },
  { label: 'D类客户', value: 4 },
];
const sourceOptions = computed(() =>
  getDictOptions(DICT_TYPE.CRM_CUSTOMER_SOURCE, 'number'),
);
const demandProductOptions = computed(() => {
  const set = new Set<string>();
  for (const item of sharedDemandProducts.value) {
    if (item.status === 0 && item.name?.trim()) set.add(item.name.trim());
  }
  // 当前页 / 当前已加载卡片上出现过的需求产品补充为候选（不再依赖全量客户）
  for (const c of loadedEnrichedRows.value) {
    const raw = String(c.demandProduct || c._board?.productQty || '').trim();
    if (!raw) continue;
    for (const part of raw.split(/[,，、;；]+/)) {
      const p = part.trim();
      if (p) set.add(p);
    }
  }
  return [...set].slice(0, 60).map((value) => ({ value }));
});
const formSourceOptions = computed(() => {
  // 表单来源候选由后端 stats.facets.formSources 提供（scope 范围内已有来源）
  const list = stats.value?.facets?.formSources ?? [];
  return [...new Set(list.map((v) => String(v || '').trim()).filter(Boolean))]
    .slice(0, 40)
    .map((value) => ({ value }));
});
function applyQuickDateRange(kind: 'month' | 'today' | 'week' | '30d') {
  const now = dayjs();
  if (kind === 'today') {
    const d = now.format('YYYY-MM-DD');
    filterDateRange.value = [d, d];
  } else if (kind === 'week') {
    filterDateRange.value = [now.subtract(6, 'day').format('YYYY-MM-DD'), now.format('YYYY-MM-DD')];
  } else if (kind === '30d') {
    filterDateRange.value = [now.subtract(29, 'day').format('YYYY-MM-DD'), now.format('YYYY-MM-DD')];
  } else {
    filterDateRange.value = [now.startOf('month').format('YYYY-MM-DD'), now.format('YYYY-MM-DD')];
  }
}

// 看板拖拽状态 & 卡片快捷浮窗
const draggingId = ref<null | number>(null);
const dragOverStage = ref<null | number>(null);
const justMovedId = ref<null | number>(null);
let justMovedTimer: null | ReturnType<typeof setTimeout> = null;
const cardAssignPopId = ref<null | number>(null);

// 直观的「📅 设跟进提醒」浮窗（选日期即可生效，备注选填！）
const remindPopRowId = ref<null | number>(null);
const remindCustomDate = ref('');
const remindNote = ref('');
const remindSaving = ref(false);

// 抽屉状态：待甄别来信 / 分流与规则设置 / 360° 客户全景
const triageOpen = ref(false);
const triageCount = ref(0);
const settingsOpen = ref(false);

const drawerOpen = ref(false);
const activeCustomerId = ref<null | number>(null);
const drawerRef = ref<InstanceType<typeof CustomerDrawer> | null>(null);
const ordersPanelRef = ref<InstanceType<typeof OrdersPanel> | null>(null);
const poolPanelRef = ref<InstanceType<typeof PoolPanel> | null>(null);

// 极简登记/修改订单弹窗
const orderModalOpen = ref(false);
const orderModalCustomer = ref<null | Record<string, any>>(null);
const orderModalRecord = ref<null | Record<string, any>>(null);

// 表格多选与批量操作
const selectedIds = ref<number[]>([]);
const transferOpen = ref(false);
const transferTo = ref<number | undefined>();
const transferring = ref(false);

// 导入客户弹窗
const importOpen = ref(false);
const dedupCleanupOpen = ref(false);
const importFile = ref<File>();
const importFileList = ref<any[]>([]);
const importing = ref(false);

// 导入结果弹窗（成功 / 重复 / 格式错误 + 失败明细下载）
const importResultOpen = ref(false);
const importResult = ref<{
  duplicate: number;
  failures: CrmCustomerImportFailure[];
  formatError: number;
  success: number;
  total: number;
}>({ duplicate: 0, failures: [], formatError: 0, success: 0, total: 0 });
const failureDownloading = ref(false);

// 新建外贸客户弹窗（与标准 20 列字段对齐）
const createOpen = ref(false);
const creating = ref(false);
const newCustForm = reactive({
  name: '',
  companyName: '',
  countryCode: undefined as string | undefined,
  whatsapp: '',
  email: '',
  ownerUserId: undefined as number | undefined,
  amount: undefined as number | undefined,
  demandProductIds: [] as number[],
  source: undefined as number | undefined,
  formSource: '',
  level: undefined as number | undefined,
  tagIds: [] as number[],
  natureId: undefined as number | undefined,
  createDate: dayjs().format('YYYY-MM-DD'),
  remark: '',
});

/** 用户手动选过国家后，不再用电话/邮箱自动覆盖 */
const countryTouched = ref(false);

/** 电话区号（+49 / +86…）或邮箱后缀（.de / .co.uk）能识别国家时自动补全 */
watch(
  () => [newCustForm.whatsapp, newCustForm.email],
  () => {
    if (countryTouched.value) return;
    const inferred =
      countryFromPhoneDigits(newCustForm.whatsapp) ||
      countryFromEmailTld(newCustForm.email);
    if (inferred) newCustForm.countryCode = inferred;
  },
);

/** 派生每条客户的交易备忘、跟进日期状态与当地时钟（只处理传入的已加载行） */
function enrichCustomerRows(rows: any[], peerMap: Map<string, any[]>) {
  const nowDate = new Date(clockTick.value);
  return rows.map((raw) => {
    const board = parseDealBoard(raw.remark);
    const stageMeta = getStageMeta(raw.stage, raw.dealStatus);
    const health = analyzeCustomerHealth(raw, board);
    const clock = getBuyerLocalClock(raw.countryCode, nowDate);
    const domain = corporateDomain(raw.email, raw.website);
    const peers = domain
      ? (peerMap.get(domain) ?? []).filter((p) => p.id !== raw.id)
      : [];
    const peerHint =
      board.collisionHint ||
      (peers.length > 0
        ? `同企业域名 ${domain} 另有 ${peers[0].name}${peers[0].ownerUserName ? `（${peers[0].ownerUserName}）` : ''}`
        : '');
    const usdValue = toUsdAmount(board.amount, board.currency);
    return {
      ...raw,
      _board: board,
      _stage: stageMeta.value,
      _stageMeta: stageMeta,
      _health: health,
      _clock: clock,
      _peerHint: peerHint,
      _usd: usdValue,
    };
  });
}

/**
 * 看板当前展示 / 加载的阶段列：选中具体阶段时只展示该阶段列（等价于阶段筛选），
 * 否则 7 个阶段列各自向后端取数。
 */
const kanbanVisibleStages = computed<number[]>(() =>
  typeof activeStage.value === 'number'
    ? [activeStage.value]
    : PIPELINE_STAGES.map((st) => st.value),
);
/** 当前看板可见列是否有加载失败（列内保留旧卡片并展示重试；空态判断用） */
const kanbanAnyError = computed(() =>
  kanbanVisibleStages.value.some((stage) =>
    Boolean(kanbanState[stage]?.error),
  ),
);

/** 当前已加载的原始行：列表视图取当前页；看板取当前展示列已加载的卡片 */
const loadedRawRows = computed<any[]>(() => {
  if (isKanbanActive.value) {
    return kanbanVisibleStages.value.flatMap(
      (stage) => kanbanState[stage]?.rows ?? [],
    );
  }
  return tableRows.value;
});

/**
 * 同企业域名映射：只基于当前页 / 已加载卡片做提示（不再是全库扫描）。
 * 同页发现同域名时提示「同企业域名…」，不宣称全库。
 */
const peerDomainMap = computed(() => {
  const map = new Map<string, any[]>();
  for (const c of loadedRawRows.value) {
    const d = corporateDomain(c.email, c.website);
    if (!d) continue;
    const arr = map.get(d) ?? [];
    arr.push(c);
    map.set(d, arr);
  }
  return map;
});

/** 列表视图当前页（已派生展示字段），Table 的数据源 */
const tableCustomers = computed(() =>
  enrichCustomerRows(tableRows.value, peerDomainMap.value),
);

/** 看板各阶段列已加载卡片（已派生展示字段） */
const kanbanEnrichedByStage = computed<Record<number, any[]>>(() => {
  const map: Record<number, any[]> = {};
  if (!isKanbanActive.value) return map;
  for (const st of PIPELINE_STAGES) {
    map[st.value] = enrichCustomerRows(
      kanbanState[st.value]?.rows ?? [],
      peerDomainMap.value,
    );
  }
  return map;
});

/** 当前视图已加载的派生行（产品下拉补充 / 已加载详情查找用） */
const loadedEnrichedRows = computed<any[]>(() => {
  if (!isKanbanActive.value) return tableCustomers.value;
  return kanbanVisibleStages.value.flatMap(
    (stage) => kanbanEnrichedByStage.value[stage] ?? [],
  );
});

// ===== 顶部统计：全部由 /crm/customer/pipeline-stats 的 filtered 驱动 =====
const EMPTY_STATS_BLOCK: CrmCustomerStatsBlock = {
  total: 0,
  activeTotal: 0,
  archivedTotal: 0,
  stages: {},
  chips: { starred: 0, due: 0 },
  amountsByStage: {},
  amountsTotal: {},
};
const filteredStats = computed<CrmCustomerStatsBlock>(
  () => stats.value?.filtered ?? EMPTY_STATS_BLOCK,
);
const scopeStats = computed<CrmCustomerStatsBlock>(
  () => stats.value?.scope ?? EMPTY_STATS_BLOCK,
);
/** 某阶段未暂缓客户数（跟随搜索 / 筛选，不随当前选中阶段变化） */
function stageCountOf(stage: number) {
  return Number(filteredStats.value.stages?.[String(stage)] ?? 0) || 0;
}
const activePoolCount = computed(
  () => Number(filteredStats.value.activeTotal) || 0,
);
const archivedPoolCount = computed(
  () => Number(filteredStats.value.archivedTotal) || 0,
);
const stageFunnelStats = computed(() =>
  PIPELINE_STAGES.map((st) => ({
    ...st,
    count: stageCountOf(st.value),
    usdSum: sumAmountsToUsd(
      filteredStats.value.amountsByStage?.[String(st.value)],
    ),
  })),
);
const totalActiveUsd = computed(() =>
  sumAmountsToUsd(filteredStats.value.amountsTotal),
);
/** 仅保留 2 个零理解门槛的计数：星标重点 & 到期需跟进，外加新询盘待推进计数 */
const chipCounts = computed(() => ({
  starred: Number(filteredStats.value.chips?.starred) || 0,
  due: Number(filteredStats.value.chips?.due) || 0,
  stage1: stageCountOf(1),
}));

/**
 * 数据范围按钮权限：以后端 stats.scopeOptions 为准（all = 全公司、sub = 下属团队）。
 * 统计未返回前：管理员保留「全公司」（其默认范围），普通成员只显示「我的客户」，避免闪出无权限按钮。
 */
const scopeOptions = computed<CrmCustomerScopeOptions>(() => {
  const raw = stats.value?.scopeOptions;
  if (raw && typeof raw.all === 'boolean') {
    return {
      all: raw.all,
      sub: raw.sub === true,
      subordinateUserIds: Array.isArray(raw.subordinateUserIds)
        ? raw.subordinateUserIds.map(Number).filter(Number.isFinite)
        : [],
    };
  }
  return { all: isAdminRole.value, sub: false, subordinateUserIds: [] };
});
/**
 * 负责人筛选可选人随数据范围收敛：全公司=全部成员、我的客户=仅自己、下属团队=仅下属。
 * 否则在「我的客户」或「下属团队」下选了范围外的人，后端会叠加范围与负责人条件导致列表恒为空。
 */
const ownerFilterOptions = computed(() => {
  const all = simpleUsers.value.map((u) => ({ label: u.nickname, value: u.id }));
  if (sceneScope.value === 'all') return all;
  if (sceneScope.value === 'mine') {
    return all.filter((o) => o.value === myUserId.value);
  }
  const allowed = new Set(scopeOptions.value.subordinateUserIds ?? []);
  return all.filter((o) => allowed.has(o.value));
});
const scopeButtons = computed<Array<{ k: 'all' | 'mine' | 'sub'; l: string }>>(
  () => {
    const opts = scopeOptions.value;
    const list: Array<{ k: 'all' | 'mine' | 'sub'; l: string }> = [
      { k: 'mine', l: '我的客户' },
    ];
    if (opts.sub) list.push({ k: 'sub', l: '下属团队' });
    if (opts.all) list.push({ k: 'all', l: '全公司客户' });
    return list;
  },
);
/** 当前范围因权限不可用时回退到「我的客户」 */
function syncScopeByPermission() {
  const opts = scopeOptions.value;
  if (sceneScope.value === 'all' && !opts.all) sceneScope.value = 'mine';
  else if (sceneScope.value === 'sub' && !opts.sub) sceneScope.value = 'mine';
}

/** 范围（忽略搜索 / 筛选）内是否有任何客户：空态 / 新手引导用 stats.scope.total 判断 */
const hasAnyCustomer = computed(() => {
  if (stats.value) return Number(scopeStats.value.total) > 0;
  return (
    tableTotal.value > 0 ||
    PIPELINE_STAGES.some(
      (stage) => (kanbanState[stage.value]?.rows.length ?? 0) > 0,
    )
  );
});

/**
 * 看板列：每列独立向后端分页；列头数字用 stats.filtered.stages（跟随搜索 / 筛选，
 * 不随当前选中阶段变化）；金额用 stats.filtered.amountsByStage 折算 USD。
 */
const kanbanColumns = computed(() => {
  return kanbanVisibleStages.value.map((stageValue) => {
    const st =
      PIPELINE_STAGES.find((s) => s.value === stageValue) ?? PIPELINE_STAGES[0]!;
    const state = kanbanState[stageValue];
    const cards = kanbanEnrichedByStage.value[stageValue] ?? [];
    const loaded = state?.rows.length ?? 0;
    const total = stats.value
      ? stageCountOf(stageValue)
      : Number(state?.total ?? loaded);
    return {
      ...st,
      cards,
      error: Boolean(state?.error),
      hasMore: loaded < Number(state?.total ?? loaded),
      loaded,
      loading: Boolean(state?.loading),
      total,
      usd: stats.value
        ? sumAmountsToUsd(
            filteredStats.value.amountsByStage?.[String(stageValue)],
          )
        : cards.reduce((sum, card) => sum + card._usd, 0),
    };
  });
});

/** 看板可见列总卡片数：空态判断用统计口径，统计未回时退回各列分页 total */
const kanbanTotalCards = computed(() => {
  // 统计失败时旧统计可能属于上一次筛选：改以当前各列实际加载的卡片为准，
  // 避免旧统计的 0 把新筛选已经加载出来的列整个藏掉
  if (statsError.value) {
    return kanbanVisibleStages.value.reduce(
      (sum, stage) => sum + (kanbanState[stage]?.rows.length ?? 0),
      0,
    );
  }
  if (stats.value) {
    if (typeof activeStage.value === 'number') {
      return stageCountOf(activeStage.value);
    }
    return Number(filteredStats.value.activeTotal) || 0;
  }
  return kanbanVisibleStages.value.reduce(
    (sum, stage) => sum + Number(kanbanState[stage]?.total ?? 0),
    0,
  );
});

/** 抽屉上一条 / 下一条只在当前已加载范围内跳转：列表取当前页，看板取当前展示列已加载卡片 */
const drawerCustomers = computed<any[]>(() => {
  if (isKanbanActive.value) {
    return kanbanVisibleStages.value.flatMap(
      (stage) => kanbanEnrichedByStage.value[stage] ?? [],
    );
  }
  return tableCustomers.value;
});
const activeIndexInList = computed(() =>
  drawerCustomers.value.findIndex((c) => c.id === activeCustomerId.value),
);

/** 从列表/卡片一键联系客户：有 WhatsApp 跳会话，有邮箱跳写邮件，否则打开资料抽屉 */
function quickContactCustomer(row: any) {
  if (row.whatsapp || row.mobile) {
    void router.push({
      path: '/v3/conversation',
      query: { customerId: String(row.id) },
    });
    return;
  }
  if (row.email) {
    void router.push({
      path: '/v3/conversation',
      query: {
        channel: 'mail',
        composeTo: row.email,
        customerId: String(row.id),
      },
    });
    return;
  }
  inspectCustomer(row.id);
  message.info('该客户暂未填写 WhatsApp 或邮箱，请先在右侧资料中补充');
}

/** 一键打开客户详情并直接唤起 AI 阶段追单话术 */
function quickOpenAiPitch(row: any) {
  inspectCustomer(row.id);
  setTimeout(() => {
    drawerRef.value?.openAiPitchSoon?.();
  }, 120);
}

/** 获取客户下一阶段元数据（已是复购维护则返回 null） */
function nextStageMetaOf(row: any) {
  return getNextStageMeta(row.stage, row.dealStatus);
}

/** 一键推进客户到下一阶段 */
async function quickAdvanceStage(row: any) {
  const next = nextStageMetaOf(row);
  if (!next) return;
  await applyStageChange(row, next.value, true);
}

/** 应用「已暂缓 / 快捷筛选」的下一状态（状态转换纯函数见 workbench-state.ts） */
function applyStageChipState(next: {
  activeStage: ActiveStage;
  quickChip: QuickChip;
}) {
  activeStage.value = next.activeStage;
  quickChip.value = next.quickChip;
}

/** 导览条快捷跳转：② 催到期（必须离开已暂缓，否则 followDue 与 archived 互斥导致列表恒空） */
function focusDueCustomers() {
  applyStageChipState(agendaChipState());
  if (chipCounts.value.due === 0) {
    message.info('太棒了，当前没有到期或逾期未跟进的客户');
  }
}

/** 导览条快捷跳转：③ 推成交（优先聚焦新询盘，否则展示全部跟进中） */
function focusAdvanceCustomers() {
  quickChip.value = 'all';
  activeStage.value = chipCounts.value.stage1 > 0 ? 1 : null;
}

const hasActiveFilter = computed(
  () =>
    activeStage.value !== null ||
    quickChip.value !== 'all' ||
    extraFilterCount.value > 0 ||
    Boolean(keywordApplied.value.trim()),
);

const activeFilterChips = computed(() => {
  const chips: Array<{ clear: () => void; key: string; label: string }> = [];
  if (filterCountries.value.length > 0) {
    const names = filterCountries.value
      .slice(0, 2)
      .map((cc) => countryName(cc) || cc)
      .join('、');
    chips.push({
      key: 'countries',
      label: `国家/地区：${names}${filterCountries.value.length > 2 ? ` +${filterCountries.value.length - 2}` : ''}`,
      clear: () => {
        filterCountries.value = [];
      },
    });
  }
  if (filterProduct.value.trim()) {
    chips.push({
      key: 'product',
      label: `需求产品：${filterProduct.value.trim()}`,
      clear: () => {
        filterProduct.value = '';
      },
    });
  }
  if (filterDateRange.value?.[0] && filterDateRange.value?.[1]) {
    chips.push({
      key: 'date',
      label: `创建日期：${filterDateRange.value[0]} ~ ${filterDateRange.value[1]}`,
      clear: () => {
        filterDateRange.value = undefined;
      },
    });
  }
  if (filterOwnerId.value) {
    const u = simpleUsers.value.find((x) => x.id === filterOwnerId.value);
    chips.push({
      key: 'owner',
      label: `跟进负责人：${u?.nickname || `#${filterOwnerId.value}`}`,
      clear: () => {
        filterOwnerId.value = undefined;
      },
    });
  }
  if (filterSource.value) {
    chips.push({
      key: 'source',
      label: `线索来源：${sourceLabel(filterSource.value)}`,
      clear: () => {
        filterSource.value = undefined;
      },
    });
  }
  if (filterFormSource.value.trim()) {
    chips.push({
      key: 'formSource',
      label: `表单来源：${filterFormSource.value.trim()}`,
      clear: () => {
        filterFormSource.value = '';
      },
    });
  }
  if (filterLevel.value) {
    chips.push({
      key: 'level',
      label: `客户分类：${levelLabel(filterLevel.value)}`,
      clear: () => {
        filterLevel.value = undefined;
      },
    });
  }
  if (filterTagId.value) {
    chips.push({
      key: 'tag',
      label: `客户标签：${tagNameById(filterTagId.value) || `#${filterTagId.value}`}`,
      clear: () => {
        filterTagId.value = undefined;
      },
    });
  }
  if (filterNatureId.value) {
    chips.push({
      key: 'nature',
      label: `客户性质：${natureNameById(filterNatureId.value) || `#${filterNatureId.value}`}`,
      clear: () => {
        filterNatureId.value = undefined;
      },
    });
  }
  return chips;
});

/** 看板空态文案：搜索没匹配 / 星标与到期提醒说明 / 筛选没结果，说清楚是哪一种 */
const kanbanEmptyText = computed(() => {
  // 有列加载失败时不能谎称「没有客户」：先提示加载失败并提供重试
  if (kanbanAnyError.value) return '客户数据加载失败，请点击重试';
  const q = keyword.value.trim();
  if (q) return `没有找到与“${q}”匹配的客户`;
  if (quickChip.value === 'starred') {
    return '暂无星标重点客户 · 点击任意客户上的 ☆ 即可标记重点';
  }
  if (quickChip.value === 'due') {
    return '当前没有到期需跟进的客户 · 在客户上点「设跟进提醒」，到期会自动汇总到这里';
  }
  if (hasActiveFilter.value) return '没有符合当前筛选条件的客户';
  return '还没有客户';
});

function resetFilters() {
  activeStage.value = null;
  quickChip.value = 'all';
  filterCountries.value = [];
  filterProduct.value = '';
  filterDateRange.value = undefined;
  filterSource.value = undefined;
  filterFormSource.value = '';
  filterLevel.value = undefined;
  filterTagId.value = undefined;
  filterNatureId.value = undefined;
  filterOwnerId.value = undefined;
  keyword.value = '';
  // 清空搜索词立即生效，不等防抖
  applyKeywordNow();
}

/**
 * 切换「已暂缓」视图：快捷筛选（星标重点 / 到期需跟进）只统计未暂缓客户，
 * 进入已暂缓时一律把 quickChip 置回「全部」，避免 archived=true&starred=true / followDue=true 的组合。
 */
function toggleArchivedStage() {
  applyStageChipState(
    toggleArchivedStageState({
      activeStage: activeStage.value,
      quickChip: quickChip.value,
    }),
  );
}

/** 快捷筛选「星标重点」：已暂缓视图下先回到未暂缓列表再应用（快捷筛选始终作用于未暂缓列表） */
function toggleStarChip() {
  applyStageChipState(
    toggleQuickChipState(
      { activeStage: activeStage.value, quickChip: quickChip.value },
      'starred',
    ),
  );
}

/** 快捷筛选「到期需跟进」：已暂缓视图下先回到未暂缓列表再应用（后端 followDue 强制 archived=false） */
function toggleDueChip() {
  applyStageChipState(
    toggleQuickChipState(
      { activeStage: activeStage.value, quickChip: quickChip.value },
      'due',
    ),
  );
}

function clearExtraFilters() {
  filterCountries.value = [];
  filterProduct.value = '';
  filterDateRange.value = undefined;
  filterSource.value = undefined;
  filterFormSource.value = '';
  filterLevel.value = undefined;
  filterTagId.value = undefined;
  filterNatureId.value = undefined;
  filterOwnerId.value = undefined;
}

function onSelectOwnerFilter(uid?: number) {
  if (!uid) {
    filterOwnerId.value = undefined;
    return;
  }
  const subordinateIds = scopeOptions.value.subordinateUserIds ?? [];
  if (
    isOwnerAllowedInScope(
      sceneScope.value,
      uid,
      myUserId.value,
      subordinateIds,
    )
  ) {
    filterOwnerId.value = uid;
    return;
  }
  // 当前范围不可达：优先切到能覆盖该负责人的范围，避免「选了人却空列表」
  if (uid === myUserId.value) {
    sceneScope.value = 'mine';
    filterOwnerId.value = uid;
    return;
  }
  if (subordinateIds.includes(uid)) {
    sceneScope.value = 'sub';
    filterOwnerId.value = uid;
    return;
  }
  if (scopeOptions.value.all) {
    sceneScope.value = 'all';
    filterOwnerId.value = uid;
    return;
  }
  message.warning('当前账号只能查看自己或下属负责的客户');
  filterOwnerId.value = undefined;
}

function inspectCustomer(id: number) {
  activeCustomerId.value = id;
  drawerOpen.value = true;
}

function stepDrawer(delta: -1 | 1) {
  const nextIdx = activeIndexInList.value + delta;
  const target = drawerCustomers.value[nextIdx];
  if (target?.id) {
    activeCustomerId.value = target.id;
  }
}

// ===== 服务端筛选参数（列表 / 看板列 / 统计 / 导出共用同一口径） =====
type CustomerFilterQuery = Omit<
  CrmCustomerPageReqVO,
  'archived' | 'pageNo' | 'pageSize' | 'stage'
>;

function sceneTypeParam(): number | undefined {
  return sceneScope.value === 'mine'
    ? 1
    : sceneScope.value === 'sub'
      ? 3
      : undefined;
}

function createTimeParam(): [string, string] | undefined {
  const range = filterDateRange.value;
  if (!range?.[0] || !range?.[1]) return undefined;
  return [`${range[0]} 00:00:00`, `${range[1]} 23:59:59`];
}

/**
 * 服务端筛选参数（列表 / 看板列 / 统计 / 导出共用）：
 * - 关键词只用已防抖生效的 keywordApplied（未生效的输入不参与请求 / 导出）
 * - stage / archived 由列表 / 看板 / 导出按视图补充，统计接口不带
 * - sort=priority 保持原「逾期 / 今日到期 / 星标优先」排序，再由更新时间兜底
 */
function buildFilterQuery(): CustomerFilterQuery {
  return {
    sceneType: sceneTypeParam(),
    keyword: keywordApplied.value.trim() || undefined,
    starred: quickChip.value === 'starred' ? true : undefined,
    followDue: quickChip.value === 'due' ? true : undefined,
    ownerUserId: filterOwnerId.value || undefined,
    countryCodes:
      filterCountries.value.length > 0 ? [...filterCountries.value] : undefined,
    demandProduct: filterProduct.value.trim() || undefined,
    source: filterSource.value,
    formSource: filterFormSource.value.trim() || undefined,
    level: filterLevel.value,
    tagId: filterTagId.value,
    natureId: filterNatureId.value,
    createTime: createTimeParam(),
    sort: 'priority',
  };
}

function buildPageQuery(params: {
  archived: boolean;
  pageNo: number;
  pageSize: number;
  stage?: number;
}): CrmCustomerPageReqVO {
  return {
    ...buildFilterQuery(),
    archived: params.archived,
    stage: params.stage,
    pageNo: params.pageNo,
    pageSize: params.pageSize,
  };
}

/** 统计接口入参：scope + 当前搜索 / 筛选（不含 stage / archived / 分页） */
function buildStatsQuery(): CustomerFilterQuery {
  return buildFilterQuery();
}

/** 导出参数：当前已生效的筛选 + keywordApplied；普通视图 archived=false、已暂缓视图 archived=true */
function buildExportQuery(): CrmCustomerPageReqVO {
  return {
    ...buildFilterQuery(),
    archived: activeStage.value === 'archived',
    stage: typeof activeStage.value === 'number' ? activeStage.value : undefined,
  };
}

/** 当前列表查询（筛选 + 已暂缓 / 阶段 + 分页）的稳定 key */
function currentTableQueryKey(): string {
  return stableQueryKey(
    buildPageQuery({
      archived: activeStage.value === 'archived',
      stage: typeof activeStage.value === 'number' ? activeStage.value : undefined,
      pageNo: tablePage.value,
      pageSize: tablePageSize.value,
    }),
  );
}

/** 当前统计查询（仅筛选，不含阶段 / 已暂缓 / 分页）的稳定 key */
function currentStatsQueryKey(): string {
  return stableQueryKey(buildStatsQuery());
}

/** 列表加载失败且当前条件与上次成功加载不同：页面上的旧结果不属于当前筛选 */
const tableStale = computed(
  () =>
    tableError.value &&
    isFilterStale(lastTableSuccessKey.value, currentTableQueryKey()),
);

/** 统计加载失败且当前筛选与上次成功加载不同：阶段计数 / 金额仍是上次筛选的 */
const statsStale = computed(
  () =>
    statsError.value &&
    isFilterStale(lastStatsSuccessKey.value, currentStatsQueryKey()),
);

/** 列表页内错误提示：筛选变化失败时说明旧数据；首屏失败时给出重试入口 */
const tableErrorHint = computed(() => {
  if (!tableError.value) return '';
  if (tableStale.value) return '筛选已变化但加载失败，当前显示上次结果。';
  if (lastTableSuccessKey.value === null) return '客户列表加载失败，请稍后重试。';
  return '';
});

/** 统计错误横幅文案：区分「旧统计」与「完全没有统计」 */
const statsErrorHint = computed(() => {
  if (!statsError.value) return '';
  if (statsStale.value) {
    return '客户统计加载失败，阶段计数与金额仍是上次筛选的结果，可能不准确。';
  }
  if (stats.value) return '客户统计加载失败，阶段计数与金额可能不是最新。';
  return '客户统计加载失败，阶段计数与金额暂不可用。';
});

/** 列表空态文案：加载失败时不能宣称「没有符合条件的客户」 */
const tableEmptyText = computed(() => {
  if (tableError.value) return '客户列表加载失败，请点击重试';
  if (quickChip.value === 'due') {
    return '当前没有到期需跟进的客户（点击任意客户行的「设跟进提醒」即可预约提醒日期）';
  }
  if (quickChip.value === 'starred') {
    return '当前没有星标客户（点击客户名称旁的 ☆ 星星即可添加重点关注）';
  }
  return '没有符合当前筛选条件的客户';
});

// ===== 背调 / 触达进度：只对当前页 / 已加载卡片请求，按 200 一批，结果合并 =====
const outreachMap = ref<Record<number, OutreachCustomerProgress>>({});

function prefetchRowMeta(ids: Array<number | undefined>) {
  const unique = [
    ...new Set(ids.filter((id): id is number => Number(id) > 0)),
  ];
  for (let i = 0; i < unique.length; i += 200) {
    const batch = unique.slice(i, i + 200);
    void fillResearchMap(batch);
    void fillOutreachMap(batch);
  }
}

async function fillOutreachMap(ids: number[]) {
  if (!ids.length) return;
  try {
    const res = await getOutreachByCustomers(ids);
    // 合并而非覆盖：列表页 / 看板多列并发请求互不冲刷
    const next: Record<number, OutreachCustomerProgress> = {
      ...outreachMap.value,
    };
    for (const [k, v] of Object.entries(res || {})) {
      next[Number(k)] = v;
    }
    outreachMap.value = next;
  } catch {
    // 静默降级：触达接口异常不影响客户主列表
  }
}

async function fillResearchMap(ids: number[]) {
  if (!ids.length) return;
  try {
    const rList = await getLatestResearch(ids);
    // 合并而非覆盖：列表页 / 看板多列并发请求互不冲刷
    const map: Record<number, LatestResearch> = { ...researchMap.value };
    for (const r of rList || []) {
      if (r?.customerId) map[r.customerId] = r;
    }
    researchMap.value = map;
  } catch {
    // 背调列是增强信息，失败不影响客户列表
  }
}

// ===== 服务端分页：列表当前页 =====
async function loadTablePage() {
  if (isSalesmind.value) return;
  const seq = ++tableSeq;
  const requestedPage = tablePage.value;
  const requestedSize = tablePageSize.value;
  const query = buildPageQuery({
    archived: activeStage.value === 'archived',
    stage: typeof activeStage.value === 'number' ? activeStage.value : undefined,
    pageNo: requestedPage,
    pageSize: requestedSize,
  });
  const queryKey = stableQueryKey(query);
  tableLoading.value = true;
  tableError.value = false;
  try {
    const res: any = await getCustomerPage(query);
    if (seq !== tableSeq) return;
    const list: any[] = Array.isArray(res?.list) ? res.list : [];
    const total = Number(res?.total ?? list.length) || 0;
    // 数据被删空 / 筛选后无结果：页码直接归 1，避免分页器内部夹紧后与本地页码不一致
    if (list.length === 0 && total === 0) {
      tableRows.value = [];
      tableTotal.value = 0;
      tableLoadedPage.value = 1;
      tableLoadedSize.value = requestedSize;
      tablePage.value = 1;
      tablePageSize.value = requestedSize;
      selectedIds.value = [];
      // 空结果同样是一次成功加载：记录条件，后续失败时才能判断旧结果是否过期
      lastTableSuccessKey.value = queryKey;
      return;
    }
    // 删除 / 阶段推进 / 批量放公海后最后一页可能被清空：自动回退到最后一个有数据的页码
    if (list.length === 0 && total > 0 && requestedPage > 1) {
      const lastPage = Math.max(1, Math.ceil(total / requestedSize));
      if (lastPage < requestedPage) {
        tablePage.value = lastPage;
        tableTotal.value = total;
        await loadTablePage();
        return;
      }
    }
    tableRows.value = list;
    tableTotal.value = total;
    tableLoadedPage.value = requestedPage;
    tableLoadedSize.value = requestedSize;
    tablePage.value = requestedPage;
    tablePageSize.value = requestedSize;
    lastTableSuccessKey.value = queryKey;
    // reload 后丢掉不在当前页的勾选：批量操作只作用于当前页看得见的客户
    const validIds = new Set(list.map((c: any) => c.id));
    selectedIds.value = selectedIds.value.filter((id) => validIds.has(id));
    // 背调 / 触达进度不阻塞首屏：当前页加载完再异步补齐（每 200 一批）
    prefetchRowMeta(list.map((c: any) => c.id));
  } catch {
    if (seq !== tableSeq) return;
    tableError.value = true;
    // 翻页失败：保留上一页数据并回退分页器，避免停在未加载成功的页码
    tablePage.value = tableLoadedPage.value;
    tablePageSize.value = tableLoadedSize.value;
    message.error('客户列表加载失败，已保留上次加载的数据，请稍后重试');
  } finally {
    if (seq === tableSeq) tableLoading.value = false;
  }
}

// ===== 服务端分页：看板各阶段列（每列独立页码 / 加载更多） =====
async function loadKanbanColumn(
  stage: number,
  options: { append?: boolean; skipMeta?: boolean } = {},
) {
  const col = kanbanState[stage];
  if (!col) return;
  const seq = (kanbanSeqs[stage] = (kanbanSeqs[stage] ?? 0) + 1);
  const pageNo = options.append ? col.pageNo + 1 : 1;
  col.loading = true;
  col.error = false;
  try {
    const res: any = await getCustomerPage(
      buildPageQuery({
        archived: false,
        stage,
        pageNo,
        pageSize: KANBAN_COLUMN_PAGE_SIZE,
      }),
    );
    if (kanbanSeqs[stage] !== seq) return;
    const list: any[] = Array.isArray(res?.list) ? res.list : [];
    const total = Number(res?.total ?? list.length) || 0;
    if (options.append) {
      // 追加时按 id 去重，避免期间有客户移入 / 移出造成重复卡片
      const seen = new Set(col.rows.map((c: any) => c.id));
      col.rows = [...col.rows, ...list.filter((c: any) => !seen.has(c.id))];
    } else {
      col.rows = list;
    }
    col.total = total;
    col.pageNo = pageNo;
    col.failedAppend = null;
    if (options.skipMeta !== true) prefetchRowMeta(list.map((c: any) => c.id));
  } catch {
    if (kanbanSeqs[stage] !== seq) return;
    // 失败保留已加载卡片与当前页码；加载更多失败后再次点击仍从同一页重试
    col.error = true;
    // 记录失败的是「加载更多」还是首屏 / 刷新：重试时据此决定继续追加还是从第 1 页重取
    col.failedAppend = options.append === true;
    message.error(`「${getStageMeta(stage).label}」列加载失败，请稍后重试`);
  } finally {
    if (kanbanSeqs[stage] === seq) col.loading = false;
  }
}

async function loadKanbanColumns() {
  if (isSalesmind.value) return;
  await Promise.all(
    kanbanVisibleStages.value.map((stage) =>
      loadKanbanColumn(stage, { skipMeta: true }),
    ),
  );
  const ids = kanbanVisibleStages.value.flatMap((stage) =>
    (kanbanState[stage]?.rows ?? []).map((c: any) => c.id),
  );
  prefetchRowMeta(ids);
}

function loadMoreKanban(stage: number) {
  void loadKanbanColumn(stage, { append: true });
}

/**
 * 看板列失败重试：追加失败继续 append=true（重取 col.pageNo + 1），
 * 首屏 / 刷新失败才 append=false（从第 1 页重取）。
 * loadKanbanColumn 失败时不会改 col.pageNo / col.rows，重试成功后才会更新。
 */
function retryKanbanColumn(stage: number) {
  const col = kanbanState[stage];
  if (!col) return;
  const append = resolveKanbanRetryAppend({
    failedAppend: col.failedAppend,
    loadedRows: col.rows.length,
    pageNo: col.pageNo,
  });
  void loadKanbanColumn(stage, { append });
}

// ===== 顶部统计：/crm/customer/pipeline-stats =====
async function loadStats() {
  if (isSalesmind.value) return;
  const seq = ++statsSeq;
  const query = buildStatsQuery();
  const queryKey = stableQueryKey(query);
  statsLoading.value = true;
  statsError.value = false;
  try {
    const res = await getCustomerPipelineStats(query);
    if (seq !== statsSeq) return;
    stats.value = res ?? null;
    lastStatsSuccessKey.value = queryKey;
    // 范围权限回退：当前范围不再可用时回到「我的客户」
    syncScopeByPermission();
  } catch {
    if (seq !== statsSeq) return;
    statsError.value = true;
    message.error('客户统计加载失败，阶段计数与金额可能不准确，请稍后重试');
  } finally {
    if (seq === statsSeq) statsLoading.value = false;
  }
}

// ===== 统一刷新入口：统计 + 当前视图（列表当前页 / 看板可见列）并发 =====
async function loadPipeline() {
  if (isSalesmind.value) return;
  lastPipelineRefreshAt = Date.now();
  // 统计与列表并发、各自 catch：任一失败不会让另一项空白且都有错误提示
  await Promise.allSettled([
    loadStats(),
    isKanbanActive.value ? loadKanbanColumns() : loadTablePage(),
  ]);
}

/**
 * 页内「重试」：若仍在展示上一次筛选的旧结果，先把页码回到第 1 页再重取，
 * 否则新筛选的请求会落到上一次成功加载的旧页码上。
 */
function retryCurrentFilter() {
  if (tableStale.value && tablePage.value !== 1) tablePage.value = 1;
  void loadPipeline();
}

/**
 * 阶段变更后刷新：stats + 源 / 目标阶段列（看板）或当前页（列表）。
 * 看板只刷新当前可见列，避免重置用户已加载的其他列。
 */
async function refreshAfterStageChange(
  fromStage?: number,
  toStage?: number,
) {
  const tasks: Promise<unknown>[] = [loadStats()];
  if (isKanbanActive.value) {
    const visible = new Set(kanbanVisibleStages.value);
    const stages = new Set<number>();
    for (const stage of [fromStage, toStage]) {
      if (typeof stage === 'number' && visible.has(stage)) stages.add(stage);
    }
    if (
      typeof activeStage.value === 'number' &&
      visible.has(activeStage.value)
    ) {
      stages.add(activeStage.value);
    }
    for (const stage of stages) tasks.push(loadKanbanColumn(stage));
  } else {
    tasks.push(loadTablePage());
  }
  await Promise.allSettled(tasks);
}

/** 在当前已加载行中查找客户：列表 = 当前页；看板 = 当前展示列已加载卡片（不再全量扫描） */
function findLoadedRawRow(id: number) {
  if (isKanbanActive.value) {
    for (const stage of kanbanVisibleStages.value) {
      const hit = kanbanState[stage]?.rows.find((c: any) => c.id === id);
      if (hit) return hit;
    }
    return undefined;
  }
  return tableRows.value.find((c: any) => c.id === id);
}

/** 局部编辑后同步原始行，避免下一次派生（如当地时钟刷新）把本地修改覆盖回去 */
function syncLoadedRowPatch(id: number, patch: Record<string, any>) {
  const raw = findLoadedRawRow(id);
  if (raw) Object.assign(raw, patch);
}

/** 跟进提醒变化会影响「到期需跟进」计数与筛选：统计必刷，正在看「到期」时同步刷新当前视图 */
function refreshFollowMeta() {
  void loadStats();
  if (quickChip.value === 'due') {
    if (isKanbanActive.value) void loadKanbanColumns();
    else void loadTablePage();
  }
}

/** 列表分页器配置：受控 current / pageSize / total，可选每页 20/50/100/200 条并显示总数 */
const tablePagination = computed(() => ({
  current: tablePage.value,
  pageSize: tablePageSize.value,
  total: tableTotal.value,
  showSizeChanger: true,
  pageSizeOptions: TABLE_PAGE_SIZE_OPTIONS,
  showQuickJumper: true,
  showTotal: (total: number) => `共 ${total} 条`,
}));

/** Table @change：翻页 / 改每页条数统一走服务端分页；改每页时回到第 1 页 */
function handleTableChange(pagination: any) {
  const nextPage = Math.max(1, Number(pagination?.current) || 1);
  const rawSize = Number(pagination?.pageSize) || tablePageSize.value;
  const nextSize = TABLE_PAGE_SIZES.includes(rawSize) ? rawSize : 20;
  if (nextSize !== tablePageSize.value) {
    tablePageSize.value = nextSize;
    tablePage.value = 1;
  } else {
    tablePage.value = nextPage;
  }
  // 勾选只保留当前页：先清空，加载成功后只保留仍在本页的已选 id
  selectedIds.value = [];
  void loadTablePage();
}

async function loadTriageBadge() {
  try {
    const res: any = await getCluePage({
      pageNo: 1,
      pageSize: 100,
      transformStatus: false,
    } as any);
    // 列表最多拉 100 条，角标必须用服务端 total，不能只数当前页
    triageCount.value =
      Number(res?.total) ||
      (res?.list ?? []).filter((c: any) => !c.transformStatus).length;
  } catch {
    triageCount.value = 0;
  }
}

let taxonomySeq = 0;

async function loadTaxonomyAndUsers() {
  const seq = ++taxonomySeq;
  const [tList, nList, uList] = await Promise.all([
    getTagList().catch(() => null),
    getCustomerNatureList().catch(() => null),
    getSimpleUserList().catch(() => []),
    refreshDemandProducts(),
  ]);
  // 只采用最后一次请求的结果，避免并发刷新时旧快照覆盖新数据
  if (seq !== taxonomySeq) return;
  // 拉取失败时保留上一次的标签/性质，避免把页面上的名称误清空（并错误重置筛选）
  if (Array.isArray(tList)) {
    tags.value = tList;
    // 当前筛选引用的标签已被删除时重置筛选，避免空结果且筛选条显示 #id；watch 会自动重载列表
    if (filterTagId.value && !tList.some((t) => t.id === filterTagId.value)) {
      filterTagId.value = undefined;
    }
  }
  if (Array.isArray(nList)) {
    natures.value = nList;
    if (
      filterNatureId.value &&
      !nList.some((n) => n.id === filterNatureId.value)
    ) {
      filterNatureId.value = undefined;
    }
  }
  simpleUsers.value = (uList as any[]) || [];
}

function handleTagCreated(item?: { color: string; id: number; name: string }) {
  if (item?.id && !tags.value.some((t) => t.id === item.id)) {
    tags.value = [...tags.value, { id: item.id, name: item.name, color: item.color, parentId: 0, sort: 0 }];
  }
  void loadTaxonomyAndUsers();
}

function handleNatureCreated(item?: { color: string; id: number; name: string }) {
  if (item?.id && !natures.value.some((n) => n.id === item.id)) {
    natures.value = [...natures.value, { id: item.id, name: item.name, color: item.color, sort: 0 }];
  }
  void loadTaxonomyAndUsers();
}

/** 直观设置「下次跟进日期」（点明天/3天后/下周立即生效；填了备注则顺便写一条跟进小记） */
function openRemindPop(row: any, visible: boolean) {
  remindPopRowId.value = visible ? row.id : null;
  if (visible) {
    remindNote.value = '';
    remindCustomDate.value =
      row.contactNextTime && dayjs(row.contactNextTime).isValid()
        ? dayjs(row.contactNextTime).format('YYYY-MM-DD')
        : dayjs().add(3, 'day').format('YYYY-MM-DD');
  }
}

async function applyRemindDate(row: any, targetDateStr: string | null) {
  remindSaving.value = true;
  try {
    const curBoard = parseDealBoard(row.remark);
    if (!targetDateStr) {
      // 清除提醒日期（同时写入免提醒戳，兼容尚未重启的线上接口）
      const clearedStamp = row.contactNextTime ? dayjs(row.contactNextTime).format('YYYY-MM-DD') : '';
      const nextRemark = serializeDealBoard({
        ...curBoard,
        clearedNextTime: clearedStamp || undefined,
      });
      const payload = buildSafeCustomerPayload(row, {
        contactNextTime: null,
        remark: nextRemark,
      });
      payload.contactNextTime = null;
      await updateCustomer(payload as any);
      row.contactNextTime = null;
      row.remark = nextRemark;
      syncLoadedRowPatch(row.id, { contactNextTime: null, remark: nextRemark });
      remindPopRowId.value = null;
      refreshFollowMeta();
      message.success('已清除跟进提醒');
      return;
    }
    const nextMoment = dayjs(targetDateStr).hour(10).minute(0).second(0);
    const cleanedRemark = curBoard.clearedNextTime
      ? serializeDealBoard({ ...curBoard, clearedNextTime: undefined })
      : row.remark;
    if (remindNote.value.trim()) {
      if (cleanedRemark !== row.remark) {
        await updateCustomer(buildSafeCustomerPayload(row, { remark: cleanedRemark }) as any);
        row.remark = cleanedRemark;
      }
      await quickCreateFollowUp({
        customerId: row.id,
        content: remindNote.value.trim(),
        nextTime: nextMoment.toDate(),
      });
      row.contactLastContent = remindNote.value.trim();
      row.contactLastTime = new Date().toISOString();
    } else {
      const payload = buildSafeCustomerPayload(row, {
        contactNextTime: nextMoment.toDate(),
        remark: cleanedRemark,
      });
      await updateCustomer(payload as any);
      row.remark = cleanedRemark;
    }
    row.contactNextTime = nextMoment.toISOString();
    syncLoadedRowPatch(row.id, {
      contactNextTime: row.contactNextTime,
      remark: row.remark,
    });
    remindNote.value = '';
    remindPopRowId.value = null;
    refreshFollowMeta();
    message.success(`已设提醒：${nextMoment.format('MM-DD')} 跟进（到期自动出现在「到期需跟进」）`);
  } finally {
    remindSaving.value = false;
  }
}

/** 看板卡片一键转派给团队成员（带二次确认，防止误触丢失客户） */
function handleCardQuickAssign(card: any, newOwnerId: number) {
  cardAssignPopId.value = null;
  if (!newOwnerId || card.ownerUserId === newOwnerId) return;
  const targetName =
    simpleUsers.value.find((u) => u.id === newOwnerId)?.nickname || '该成员';
  Modal.confirm({
    title: `将「${card.name}」转交给 ${targetName}？`,
    content: '转交后该客户将归属新负责人跟进。',
    okText: '确认转交',
    cancelText: '取消',
    onOk: async () => {
      await transferCustomer({
        id: card.id,
        newOwnerUserId: newOwnerId,
      } as any);
      message.success(`已将「${card.name}」指派给 ${targetName}`);
      await loadPipeline();
    },
  });
}

function onCardDragStart(e: DragEvent, card: any) {
  draggingId.value = card.id;
  if (e.dataTransfer) {
    e.dataTransfer.effectAllowed = 'move';
    e.dataTransfer.setData('text/plain', String(card.id));
  }
}

function onCardDragEnd() {
  draggingId.value = null;
  dragOverStage.value = null;
}

async function onColumnDrop(targetStage: number) {
  const cid = draggingId.value;
  draggingId.value = null;
  dragOverStage.value = null;
  if (!cid) return;
  // 只允许拖动当前已加载的卡片（看板当前列 / 列表当前页）
  const targetCard = findLoadedRawRow(cid);
  if (!targetCard) return;
  const currentSt = getStageMeta(targetCard.stage, targetCard.dealStatus).value;
  if (currentSt === targetStage && !parseDealBoard(targetCard.remark).archived) {
    return;
  }
  await applyStageChange(targetCard, targetStage, true);
}

async function applyStageChange(
  row: any,
  nextStage: number,
  promptOrderWhenWon = false,
) {
  const prevStage = row.stage;
  const src = findLoadedRawRow(row.id);
  row.stage = nextStage;
  if (src) src.stage = nextStage;
  if (justMovedTimer) clearTimeout(justMovedTimer);
  justMovedId.value = row.id;
  justMovedTimer = setTimeout(() => {
    if (justMovedId.value === row.id) justMovedId.value = null;
  }, 900);
  try {
    if (parseDealBoard(row.remark).archived) {
      await saveCustomerDealBoard(row, { archived: false, lostReason: '' });
    }
    await updateCustomerStage(row.id, nextStage);
    const meta = getStageMeta(nextStage);
    const toastKey = `stage-undo-${row.id}-${Date.now()}`;
    message.success({
      key: toastKey,
      duration: 5,
      content: h('span', { class: 'inline-flex items-center gap-2' }, [
        h('span', `已将「${row.name}」推进至 ${meta.label}`),
        prevStage && prevStage !== nextStage
          ? h(
              'button',
              {
                type: 'button',
                class:
                  'cursor-pointer border-0 bg-transparent p-0 text-[12px] font-semibold text-[#0071E3] underline',
                onClick: async () => {
                  message.destroy(toastKey);
                  row.stage = prevStage;
                  if (src) src.stage = prevStage;
                  try {
                    await updateCustomerStage(row.id, prevStage);
                    message.info(`已撤销，恢复「${row.name}」至上一阶段`);
                    // 刷新源 / 目标阶段列与统计，保证看板卡片回到原列
                    await refreshAfterStageChange(nextStage, prevStage);
                  } catch {
                    // 撤销失败：按服务端最新状态刷新，避免界面与数据不一致
                    await refreshAfterStageChange(nextStage, nextStage);
                  }
                },
              },
              '撤销',
            )
          : null,
      ]),
    });
    if (nextStage === 5 && prevStage !== 5) {
      if (promptOrderWhenWon) {
        openCreateOrderModal(row);
      }
      Modal.confirm({
        title: `🎉 恭喜「${row.name}」成交！是否生成 AI 成交复盘案例？`,
        content: 'AI 将自动读取该客户的聊天、邮件与跟进记录生成脱敏成交案例，发布至「经营分析 → 成交案例分享」供团队复用。',
        okText: '✨ 立即生成案例',
        cancelText: '稍后再说',
        async onOk() {
          await generateCase(row.id);
          message.success('✨ 成交案例已生成，可在「经营分析 → 成交案例分享」查看与发布');
        },
      });
    }
    // 刷新源 / 目标阶段列与统计（列表视图刷新当前页）
    await refreshAfterStageChange(prevStage, nextStage);
  } catch {
    row.stage = prevStage;
    if (src) src.stage = prevStage;
  }
}

/** 一键恢复已暂缓客户到正常跟进管道 */
async function handleRestoreArchived(row: any) {
  await saveCustomerDealBoard(row, { archived: false, lostReason: '' });
  const src = findLoadedRawRow(row.id);
  if (src) src.remark = row.remark;
  message.success(`已恢复「${row.name}」到正常跟进管道`);
  await loadPipeline();
}

async function onInlineStar(row: any) {
  const next = !row.starred;
  row.starred = next;
  // 列表/看板卡片是派生对象，同步改原始行才会立即反映到派生数据
  const src = findLoadedRawRow(row.id);
  if (src) (src as any).starred = next;
  try {
    await toggleCustomerStarred(row.id, next);
    // 星标影响顶部星标计数与「星标优先」排序：刷新统计与当前列表 / 看板列
    void loadPipeline();
  } catch {
    row.starred = !next;
    if (src) (src as any).starred = !next;
  }
}

function openCreateOrderModal(cust?: null | Record<string, any>) {
  orderModalRecord.value = null;
  orderModalCustomer.value = cust ?? null;
  orderModalOpen.value = true;
}

function openEditOrderModal(
  ord: Record<string, any>,
  cust?: null | Record<string, any>,
) {
  orderModalRecord.value = ord;
  orderModalCustomer.value = cust ?? null;
  orderModalOpen.value = true;
}

function handleOrderSaved() {
  void loadPipeline();
  drawerRef.value?.reloadOrders();
  ordersPanelRef.value?.reload();
}

/** 仅在提交时校验，避免用户还没填完就报红 */
const createErrors = reactive({ contact: '', email: '', phone: '' });

/** 用户一开始修改就清掉上次的红色提示，不把旧错误一直挂在表单上 */
watch(
  () => [
    newCustForm.name,
    newCustForm.companyName,
    newCustForm.email,
    newCustForm.whatsapp,
  ],
  () => {
    createErrors.contact = '';
    createErrors.email = '';
    createErrors.phone = '';
  },
);

function openCreateCustomerModal() {
  // 取消后重开不能残留上一位客户的信息（否则容易把两个客户填串）
  Object.assign(newCustForm, {
    name: '',
    companyName: '',
    countryCode: undefined,
    whatsapp: '',
    email: '',
    ownerUserId: userStore.userInfo?.id,
    amount: undefined,
    demandProductIds: [],
    source: undefined,
    formSource: '',
    level: undefined,
    tagIds: [],
    natureId: undefined,
    createDate: dayjs().format('YYYY-MM-DD'),
    remark: '',
  });
  newCustForm.ownerUserId = userStore.userInfo?.id;
  createErrors.contact = '';
  createErrors.email = '';
  createErrors.phone = '';
  createOpen.value = true;
}

async function handleCreateCustomer() {
  // 查重预检是异步的：从入口就进入提交中状态，防止预检期间双击/连按创建出两条客户
  if (creating.value) return;
  createErrors.contact = '';
  createErrors.email = '';
  createErrors.phone = '';
  const name = newCustForm.name.trim();
  const company = newCustForm.companyName.trim();
  if (!name && !company) {
    createErrors.contact = '客户姓名与公司名称至少填写一项';
    message.warning('请填写客户姓名或海外公司名称');
    return;
  }
  const email = newCustForm.email.trim();
  if (!isValidEmail(email)) {
    createErrors.email = '邮箱格式不正确，例如 buyer@company.com';
    message.warning('电子邮箱格式不正确');
    return;
  }
  const phone = newCustForm.whatsapp.trim();
  if (!isValidPhone(phone)) {
    createErrors.phone = '请填写含国家/地区码的电话，只能包含数字、空格、+、-、()';
    message.warning('电话 / WhatsApp 格式不正确');
    return;
  }
  creating.value = true;
  try {
    // 服务端全库查重（不再依赖前端已加载的列表）：返回最多 3 条可能重复的既有客户
    let duplicates: CrmCustomerDuplicateHit[] = [];
    try {
      const res = await checkCustomerDuplicate(
        buildCreateDuplicateQuery({
          name,
          companyName: company,
          email,
          whatsapp: phone,
        }),
      );
      duplicates = Array.isArray(res) ? res : [];
    } catch {
      // 查重服务异常不阻断建档：明确提示用户自行确认未重复
      message.warning('查重服务暂不可用，已跳过重复校验；保存前请确认未重复建档');
    }
    // 任一命中为脱敏（当前账号无查看权限）时不列出任何姓名；公司名不再单独触发重复
    const duplicateNotice = buildDuplicateNotice(duplicates);
    if (duplicateNotice) {
      message.error(duplicateNotice);
      return;
    }
    await doCreateCustomer();
  } finally {
    creating.value = false;
  }
}

async function doCreateCustomer() {
  creating.value = true;
  try {
    const targetOwner = newCustForm.ownerUserId || userStore.userInfo?.id || 1;
    const remark = serializeDealBoard({
      currency: 'USD',
      amount: newCustForm.amount,
      productQty: '',
      quoteTerms: '',
      sampleInfo: '',
      note: newCustForm.remark.trim(),
    });
    const todayStr = dayjs().format('YYYY-MM-DD');
    let createTime: number | undefined;
    if (newCustForm.createDate && newCustForm.createDate !== todayStr) {
      createTime = dayjs(newCustForm.createDate).hour(12).minute(0).second(0).valueOf();
    }
    const payload = buildSafeCustomerPayload(
      {},
      {
        name: newCustForm.name.trim() || newCustForm.companyName.trim(),
        companyName: newCustForm.companyName.trim() || undefined,
        countryCode: newCustForm.countryCode,
        whatsapp: newCustForm.whatsapp.trim() || undefined,
        email: newCustForm.email.trim() || undefined,
        demandProductIds: [...newCustForm.demandProductIds],
        demandProduct:
          resolveDemandProductNames(newCustForm.demandProductIds).join('、') || undefined,
        source: newCustForm.source,
        formSource: newCustForm.formSource.trim() || undefined,
        level: newCustForm.level,
        tagIds: [...newCustForm.tagIds],
        natureId: newCustForm.natureId,
        createTime,
        remark,
        ownerUserId: targetOwner,
      },
    );
    const createdId: any = await createCustomer(payload as any);
    let transferFailed = false;
    if (
      typeof createdId === 'number' &&
      createdId > 0 &&
      targetOwner !== myUserId.value
    ) {
      try {
        await transferCustomer({
          id: createdId,
          newOwnerUserId: targetOwner,
        } as any);
      } catch {
        transferFailed = true;
      }
    }
    if (transferFailed) {
      message.warning('新客户已建档，但自动指派负责人失败（当前归属您名下），请稍后手动转交');
    } else {
      message.success('新客户已建档至「1. 新询盘」');
    }
    createOpen.value = false;
    Object.assign(newCustForm, {
      name: '',
      companyName: '',
      countryCode: undefined,
      whatsapp: '',
      email: '',
      ownerUserId: userStore.userInfo?.id,
      amount: undefined,
      demandProductIds: [],
      source: undefined,
      formSource: '',
      level: undefined,
      tagIds: [],
      natureId: undefined,
      createDate: dayjs().format('YYYY-MM-DD'),
      remark: '',
    });
    countryTouched.value = false;
    await loadPipeline();
    if (
      typeof createdId === 'number' &&
      createdId > 0 &&
      targetOwner === myUserId.value
    ) {
      inspectCustomer(createdId);
    }
  } finally {
    creating.value = false;
  }
}

async function openBatchTransfer() {
  if (!simpleUsers.value.length) {
    simpleUsers.value = ((await getSimpleUserList().catch(() => [])) as any[]) || [];
  }
  transferTo.value = undefined;
  transferOpen.value = true;
}

async function confirmBatchTransfer() {
  if (!transferTo.value) {
    message.warning('请选择新的负责人');
    return;
  }
  transferring.value = true;
  let ok = 0;
  let failed = 0;
  try {
    for (const id of selectedIds.value) {
      try {
        await transferCustomer({ id, newOwnerUserId: transferTo.value } as any);
        ok++;
      } catch {
        failed++;
      }
    }
    if (failed > 0) {
      message.warning(`已转交 ${ok} 位客户，${failed} 位转交失败`);
    } else {
      message.success(`已成功转交 ${ok} 位客户`);
    }
    transferOpen.value = false;
    selectedIds.value = [];
    await loadPipeline();
  } finally {
    transferring.value = false;
  }
}

function confirmBatchResearch() {
  const n = selectedIds.value.length;
  if (!n) return;
  Modal.confirm({
    title: `为选中的 ${Math.min(n, 10)} 位客户发起 AI 背调？`,
    content:
      n > 10
        ? `一次最多处理前 10 位，会消耗模型额度；剩余 ${n - 10} 位需要再操作一次。`
        : '会消耗模型额度，背调结果稍后在「AI 背调」列查看。',
    okText: '开始背调',
    cancelText: '取消',
    onOk: () => handleBatchResearch(),
  });
}

async function handleBatchResearch() {
  // 勾选只来自列表当前页，批量背调也只从当前页已加载行里取目标
  const targets = tableCustomers.value.filter((c) =>
    selectedIds.value.includes(c.id),
  );
  if (!targets.length) return;
  let count = 0;
  let failed = 0;
  for (const c of targets.slice(0, 10)) {
    try {
      await createResearch({
        customerId: c.id,
        companyName: c.companyName || c.name,
        website: c.website || undefined,
      });
      count++;
    } catch {
      failed++;
    }
  }
  selectedIds.value = [];
  // 背调为后台异步任务：刷新当前页背调状态与统计
  void loadPipeline();
  if (failed > 0) {
    message.warning(`已为 ${count} 位客户启动 AI 背调，${failed} 位启动失败`);
  } else {
    message.success(`已为 ${count} 位客户后台启动 AI 背调`);
  }
}

function confirmBatchPutPool() {
  const n = selectedIds.value.length;
  if (!n) return;
  Modal.confirm({
    title: `将选中的 ${n} 位客户放回公海池？`,
    content:
      '这些客户会从你的跟进管道移除，其他成员可以在公海池领取；客户资料和跟进记录会保留。',
    okText: '放回公海',
    cancelText: '取消',
    onOk: () => handleBatchPutPool(),
  });
}

async function handleBatchPutPool() {
  let ok = 0;
  let failed = 0;
  const ids = [...selectedIds.value];
  for (const id of ids) {
    try {
      await putCustomerPool(id);
      ok++;
    } catch {
      failed++;
    }
  }
  selectedIds.value = [];
  message.success(
    `已将 ${ok} 位客户放回公海池${failed ? `；${failed} 位失败` : ''}`,
  );
  await loadPipeline();
  poolPanelRef.value?.reload();
}

function pickImportFile(file: File) {
  importFile.value = file;
  importFileList.value = [file as any];
  return false;
}

async function handleDoImport() {
  if (!importFile.value) {
    message.warning('请先选择 Excel 文件');
    return;
  }
  if (importing.value) return;
  importing.value = true;
  try {
    const result: any = await importCustomer({
      file: importFile.value,
      updateSupport: false,
      ownerUserId: userStore.userInfo?.id ?? 1,
    } as any);
    const failures: CrmCustomerImportFailure[] = result?.failures || [];
    const success = Number(result?.successCount ?? result?.createCustomerNames?.length ?? 0);
    importResult.value = {
      total: Number(result?.totalCount ?? success + failures.length),
      success,
      duplicate:
        Number(result?.duplicateCount ?? failures.filter((f) => f.duplicate).length),
      formatError:
        Number(
          result?.formatErrorCount ?? failures.filter((f) => !f.duplicate).length,
        ),
      failures,
    };
    importOpen.value = false;
    importFile.value = undefined;
    importFileList.value = [];
    // 回到「全部 / 未暂缓」的第 1 页并清空勾选，避免停留在旧阶段、已暂缓、星标/到期快捷筛选或第 N 页看不到新导入客户
    tablePage.value = 1;
    activeStage.value = null;
    quickChip.value = 'all';
    selectedIds.value = [];
    // 列表/看板、需求产品、标签与客户性质一起刷新：导入时自动创建的标签/性质立刻有名称可显示
    await Promise.all([
      loadPipeline(),
      refreshDemandProducts(true),
      loadTaxonomyAndUsers(),
    ]);
    importResultOpen.value = true;
  } finally {
    importing.value = false;
  }
}

/** 下载失败明细 Excel（保留原始数据 + 失败原因） */
async function downloadImportFailures() {
  if (!importResult.value.failures.length || failureDownloading.value) return;
  failureDownloading.value = true;
  try {
    const data = await exportImportFailureExcel(importResult.value.failures);
    downloadFileFromBlobPart({ fileName: '客户导入失败明细.xlsx', source: data });
  } finally {
    failureDownloading.value = false;
  }
}

/** 点击失败明细里命中的已有客户（仅在有查看权限、返回了客户编号时） */
function openFailureCustomer(f: CrmCustomerImportFailure) {
  if (!f.existingCustomerId) return;
  importResultOpen.value = false;
  inspectCustomer(f.existingCustomerId);
}

async function handleExportCustomers() {
  // 导出与当前列表同口径：当前已生效的筛选 + keywordApplied（不带未防抖的输入）；
  // 普通视图 archived=false、已暂缓视图 archived=true，选中具体阶段时带 stage。
  try {
    const data = await exportCustomer(buildExportQuery());
    downloadFileFromBlobPart({ fileName: '客户列表.xlsx', source: data });
  } catch {
    // 行级失败提示由全局请求拦截器负责；这里只兜住下载异常，避免静默失败
    message.error('导出失败，请稍后重试');
  }
}

/** 下载导入模板同样是 Blob，必须自己落盘 */
async function handleDownloadTemplate() {
  const data = await importCustomerTemplate();
  downloadFileFromBlobPart({ fileName: '客户导入模板.xlsx', source: data });
}

function tagNameById(id: number) {
  return tags.value.find((t) => t.id === id)?.name;
}

function tagColorById(id: number) {
  return tags.value.find((t) => t.id === id)?.color || '#0071E3';
}

function natureNameById(id: number) {
  return natures.value.find((n) => n.id === id)?.name;
}

function natureColorById(id: number) {
  return natures.value.find((n) => n.id === id)?.color || '#0071E3';
}

/** 需求产品 / 预估金额列展示的文本：只显示需求产品与商务记录，不再与聊天内容重叠覆盖 */
function boardCellText(record: any) {
  const raw =
    record.demandProduct ||
    record._board?.productQty ||
    record._board?.quoteTerms ||
    '';
  return cleanTriagePreview(raw) || '—';
}

/** 最新信息列展示的文本：独立显示最新一条聊天/来信内容 */
function latestMessageCellText(record: any) {
  return cleanTriagePreview(record.latestMessageContent || '');
}

// BIZ-37：窄屏固定「快捷操作」列会压住勾选框，点勾选框反而打开客户详情 →
// 窄屏不固定（跟随横向滚动），宽屏才固定；滚动宽度按列宽之和算，不写死比实际窄
const compactTable = useMediaQuery(COMPACT_BREAKPOINT);
// ===== 列设置（顺序 / 显隐 / 列宽）：按登录用户保存到服务端 =====
const columnPrefs = ref<CustomerColumnPrefs>(defaultCustomerColumnPrefs());
const tableColumns = computed(() =>
  customerTableColumns(compactTable.value, columnPrefs.value),
);
const tableScrollX = computed(() => customerTableScrollWidth(tableColumns.value));

async function loadColumnPrefs() {
  try {
    const res: any = await getCustomerListPref();
    columnPrefs.value = normalizeCustomerColumnPrefs(res?.config);
  } catch {
    // 加载失败用默认列，不打扰用户
    columnPrefs.value = defaultCustomerColumnPrefs();
  }
}

async function persistColumnPrefs() {
  try {
    await saveCustomerListPref(columnPrefs.value);
  } catch {
    message.warning('列设置已应用，但保存到服务器失败，刷新后会恢复默认');
  }
}

function applyColumnPrefs(next: CustomerColumnPrefs, save = true) {
  columnPrefs.value = normalizeCustomerColumnPrefs(next);
  if (save) void persistColumnPrefs();
}

// 列设置弹窗
const colModalOpen = ref(false);
const colDraft = ref<CustomerColumnPrefs>(defaultCustomerColumnPrefs());
const colDragKey = ref<string>();
const draftColumnRows = computed(() =>
  colDraft.value.order
    .map((key) => CUSTOMER_COLUMN_DEFS.find((d) => d.key === key))
    .filter((d): d is (typeof CUSTOMER_COLUMN_DEFS)[number] => Boolean(d)),
);
function openColumnSettings() {
  colDraft.value = normalizeCustomerColumnPrefs(columnPrefs.value);
  colModalOpen.value = true;
}
function toggleDraftColumn(key: string) {
  colDraft.value = toggleCustomerColumnHidden(colDraft.value, key);
}
function shiftDraftColumn(key: string, delta: -1 | 1) {
  colDraft.value = shiftCustomerColumn(colDraft.value, key, delta);
}
function resetDraftColumns() {
  colDraft.value = defaultCustomerColumnPrefs();
}
function saveDraftColumns() {
  applyColumnPrefs(colDraft.value);
  colModalOpen.value = false;
  message.success('列设置已保存');
}
function onColDragStart(e: DragEvent, key: string) {
  if (isLockedColumn(key)) {
    e.preventDefault();
    return;
  }
  colDragKey.value = key;
  e.dataTransfer?.setData('text/plain', key);
  if (e.dataTransfer) e.dataTransfer.effectAllowed = 'move';
}
function onColDragOver(e: DragEvent, key: string) {
  if (!colDragKey.value || colDragKey.value === key || isLockedColumn(key)) return;
  e.preventDefault();
}
function onColDrop(e: DragEvent, key: string) {
  const from = colDragKey.value || e.dataTransfer?.getData('text/plain');
  colDragKey.value = undefined;
  if (!from || from === key || isLockedColumn(key)) return;
  colDraft.value = moveCustomerColumn(colDraft.value, from, key);
}

// 表头拖拽排序：松手自动保存
const headerDragKey = ref<string>();
function onHeaderDragStart(e: DragEvent, key: string) {
  if (isLockedColumn(key)) {
    e.preventDefault();
    return;
  }
  headerDragKey.value = key;
  e.dataTransfer?.setData('text/plain', key);
  if (e.dataTransfer) e.dataTransfer.effectAllowed = 'move';
}
function onHeaderDragOver(e: DragEvent, key: string) {
  if (!headerDragKey.value || headerDragKey.value === key || isLockedColumn(key)) return;
  e.preventDefault();
  if (e.dataTransfer) e.dataTransfer.dropEffect = 'move';
}
function onHeaderDrop(e: DragEvent, key: string) {
  const from = headerDragKey.value || e.dataTransfer?.getData('text/plain');
  headerDragKey.value = undefined;
  if (!from || from === key || isLockedColumn(key)) return;
  applyColumnPrefs(moveCustomerColumn(columnPrefs.value, from, key));
}
function onHeaderDragEnd() {
  headerDragKey.value = undefined;
}

// 表头拖动列宽：拖动中实时生效，松手保存
let resizeState: { key: string; startWidth: number; startX: number } | null = null;
function startColumnResize(e: MouseEvent, key: string) {
  const col = tableColumns.value.find((c) => c.key === key);
  if (!col) return;
  resizeState = { key, startX: e.clientX, startWidth: col.width };
  window.addEventListener('mousemove', onColumnResizeMove);
  window.addEventListener('mouseup', stopColumnResize);
  document.body.style.cursor = 'col-resize';
  document.body.style.userSelect = 'none';
}
function onColumnResizeMove(e: MouseEvent) {
  if (!resizeState) return;
  const width = resizeState.startWidth + (e.clientX - resizeState.startX);
  columnPrefs.value = setCustomerColumnWidth(columnPrefs.value, resizeState.key, width);
}
function stopColumnResize() {
  if (!resizeState) return;
  window.removeEventListener('mousemove', onColumnResizeMove);
  window.removeEventListener('mouseup', stopColumnResize);
  document.body.style.cursor = '';
  document.body.style.userSelect = '';
  resizeState = null;
  void persistColumnPrefs();
}
onBeforeUnmount(stopColumnResize);

// ===== 列表行内操作：备注快速编辑 / 跟进小记查看历史 =====
const remarkEditId = ref<number>();
const remarkDraft = ref('');
const remarkSaving = ref(false);
const remarkInputRef = ref<any>();
function startRemarkEdit(record: any) {
  remarkEditId.value = record.id;
  remarkDraft.value = record.remark || '';
  void nextTick(() => remarkInputRef.value?.focus?.());
}
function cancelRemarkEdit() {
  remarkEditId.value = undefined;
  remarkDraft.value = '';
}
async function saveRemarkEdit(record: any) {
  if (remarkSaving.value) return;
  remarkSaving.value = true;
  try {
    const next = remarkDraft.value.trim();
    await updateCustomer(
      buildSafeCustomerPayload(record, { remark: next }) as any,
    );
    record.remark = next;
    syncLoadedRowPatch(record.id, { remark: next });
    remarkEditId.value = undefined;
    message.success('备注已保存');
    // 编辑后同步更新客户详情中的备注
    if (drawerOpen.value && activeCustomerId.value === record.id) {
      (drawerRef.value as any)?.reloadOrders?.();
    }
  } catch {
    // 失败提示由全局拦截器负责
  } finally {
    remarkSaving.value = false;
  }
}
function openFollowUpHistory(record: any) {
  inspectCustomer(record.id);
  // 抽屉切到「跟进小记」筛选，直接看历史跟进记录
  setTimeout(() => {
    (drawerRef.value as any)?.focusFollowUp?.();
  }, 120);
}
function followUpTimeText(v: any) {
  return v ? dayjs(v).format('MM-DD HH:mm') : '';
}

watch(
  () => route.query,
  (q) => {
    if (q.tab === 'salesmind') return;
    if (q.tab === 'pool' || q.tab === 'dedup') {
      mainTab.value = 'pool';
      poolView.value = q.tab === 'dedup' || q.view === 'dedup' ? 'dedup' : 'pool';
    }
    else if (q.tab === 'order') mainTab.value = 'order';
    else if (q.tab === 'pipeline' || q.tab === 'customer' || q.tab === undefined) mainTab.value = 'pipeline';
    else if (q.tab === 'settings' && isAdminRole.value) settingsOpen.value = true;
    else if (q.tab === 'agenda') {
      mainTab.value = 'pipeline';
      // 必须离开已暂缓视图：followDue 与 archived 互斥，否则列表恒为空
      applyStageChipState(agendaChipState());
    }
    if (q.customerId && Number(q.customerId) > 0) {
      inspectCustomer(Number(q.customerId));
    }
    if (q.triage === '1') {
      triageOpen.value = true;
    }
  },
  { immediate: true },
);

watch(sceneScope, (sc) => {
  // 切换数据范围后，若负责人筛选不在新范围内则清掉，避免两个条件叠加出空列表
  if (
    filterOwnerId.value &&
    !isOwnerAllowedInScope(
      sc,
      filterOwnerId.value,
      myUserId.value,
      scopeOptions.value.subordinateUserIds ?? [],
    )
  ) {
    filterOwnerId.value = undefined;
  }
});

// 搜索（防抖生效后）/ 阶段 / 快捷筛选 / 负责人 / 标签 / 范围变化时：
// 回到列表第 1 页、清空勾选，并重新向后端取统计 + 当前视图（列表当前页 / 看板可见列）。
// 否则批量操作会作用到已经被筛掉、当前看不见的客户，分页也会停在旧筛选的页码上。
watch(
  () => [
    sceneScope.value,
    keywordApplied.value,
    activeStage.value,
    quickChip.value,
    filterCountries.value.join(','),
    filterProduct.value,
    filterDateRange.value?.join(','),
    filterOwnerId.value,
    filterSource.value,
    filterFormSource.value,
    filterLevel.value,
    filterTagId.value,
    filterNatureId.value,
  ],
  () => {
    tablePage.value = 1;
    selectedIds.value = [];
    if (!isSalesmind.value) void loadPipeline();
  },
);

function onWorkbenchKeydown(e: KeyboardEvent) {
  if (e.key !== '/' || e.ctrlKey || e.metaKey || e.altKey) return;
  if (mainTab.value !== 'pipeline' || drawerOpen.value || triageOpen.value) return;
  const tag = (e.target as HTMLElement)?.tagName;
  if (tag === 'INPUT' || tag === 'TEXTAREA' || (e.target as HTMLElement)?.isContentEditable) {
    return;
  }
  e.preventDefault();
  searchInputRef.value?.focus?.();
}

let lastPipelineRefreshAt = 0;

function startClockTimer() {
  if (clockTimer) return;
  clockTimer = setInterval(() => {
    clockTick.value = Date.now();
  }, 60_000);
}

function stopClockTimer() {
  if (!clockTimer) return;
  clearInterval(clockTimer);
  clockTimer = null;
}

onMounted(() => {
  window.addEventListener('keydown', onWorkbenchKeydown);
  void loadColumnPrefs();
  if (!isSalesmind.value) {
    lastPipelineRefreshAt = Date.now();
    void loadPipeline();
    void loadTriageBadge();
    void loadTaxonomyAndUsers();
  }
  startClockTimer();
});

onActivated(() => {
  window.addEventListener('keydown', onWorkbenchKeydown);
  startClockTimer();
  // KeepAlive 瞬切回客户工作台时，距上次加载超过 15 秒则后台静默同步最新客户与待处理徽标
  if (!isSalesmind.value && lastPipelineRefreshAt > 0 && Date.now() - lastPipelineRefreshAt > 15_000) {
    lastPipelineRefreshAt = Date.now();
    void loadPipeline();
    void loadTriageBadge();
  }
});

onDeactivated(() => {
  window.removeEventListener('keydown', onWorkbenchKeydown);
  stopClockTimer();
});

watch(isSalesmind, (sm) => {
  // 从「CRM 智枢」切回工作台：尚无任何已加载数据时补拉统计 / 列表
  if (!sm && !hasAnyCustomer.value && stats.value === null) {
    lastPipelineRefreshAt = Date.now();
    void loadPipeline();
    void loadTriageBadge();
    void loadTaxonomyAndUsers();
  }
});

onBeforeUnmount(() => {
  window.removeEventListener('keydown', onWorkbenchKeydown);
  stopClockTimer();
});
</script>

<template>
  <!-- 路由为 /v3/crm?tab=salesmind 时无缝呈现 CRM 智枢工作台 -->
  <ClawView v-if="isSalesmind" />

  <div v-else class="wb-page">
    <AiHealthBanner />
    <!-- ==================== 1. 顶部主导航与动作栏 ==================== -->
    <header class="wb-top">
      <div class="flex flex-wrap items-center gap-3">
        <nav class="wb-main-tabs">
          <Tooltip
            v-for="item in [
              { k: 'pipeline', l: '客户跟进', icon: 'lucide:kanban', tip: '跟进中的全部外贸客户，按阶段推进直至成交' },
              { k: 'pool', l: '客户公海', icon: 'lucide:globe', tip: '未及时跟进自动回收的客户池，团队成员可随时认领' },
              { k: 'order', l: '成交订单', icon: 'lucide:receipt', tip: '记录已成交订单金额、交期与回款情况' },
            ]"
            :key="item.k"
            :title="item.tip"
          >
            <button
              type="button"
              class="wb-main-tab"
              :class="{ on: mainTab === item.k }"
              @click="setMainTab(item.k as MainTab)"
            >
              <IconifyIcon :icon="item.icon" class="size-3.5" />
              <span>{{ item.l }}</span>
            </button>
          </Tooltip>
        </nav>

        <div
          v-if="mainTab === 'pipeline' && totalActiveUsd > 0"
          class="wb-pipeline-sum"
        >
          <span>预估总金额</span>
          <strong>{{ formatDealMoney(totalActiveUsd, 'USD') }}</strong>
        </div>
      </div>

      <div class="flex flex-wrap items-center gap-2">
        <template v-if="mainTab === 'pipeline'">
          <button
            type="button"
            class="wb-triage-pill"
            :class="{ active: triageCount > 0 }"
            @click="triageOpen = true"
          >
            <span v-if="triageCount > 0" class="wb-pulse-dot" />
            <IconifyIcon icon="lucide:inbox" class="size-3.5" />
            <span>待甄别来信</span>
            <span class="wb-triage-count">{{ triageCount }}</span>
          </button>

          <button
            v-if="canCreateCustomer"
            type="button"
            class="wb-primary-btn"
            @click="openCreateCustomerModal"
          >
            <IconifyIcon icon="lucide:plus" class="size-4" />
            <span>新建客户</span>
          </button>

          <button
            v-if="canImportCustomer"
            type="button"
            class="wb-ghost-btn"
            @click="importOpen = true"
          >
            <IconifyIcon icon="lucide:upload" class="size-3.5" />
            <span>导入</span>
          </button>

          <button
            v-if="canExportCustomer"
            type="button"
            class="wb-ghost-btn"
            @click="handleExportCustomers"
          >
            <IconifyIcon icon="lucide:download" class="size-3.5" />
            <span>导出</span>
          </button>

          <button
            v-if="canDedupCustomer"
            type="button"
            class="wb-ghost-btn"
            title="扫描并安全合并名下重复客户（自动迁移聊天记录与跟进小记）"
            @click="dedupCleanupOpen = true"
          >
            <IconifyIcon icon="lucide:copy-check" class="size-3.5" />
            <span>去重清理</span>
          </button>
        </template>

        <template v-else-if="mainTab === 'order'">
          <button
            type="button"
            class="wb-primary-btn"
            @click="openCreateOrderModal(null)"
          >
            <IconifyIcon icon="lucide:plus" class="size-4" />
            <span>登记成交订单</span>
          </button>
        </template>

        <button
          v-if="mainTab === 'pipeline' && guideCollapsed"
          type="button"
          class="wb-ghost-btn"
          title="展开今日 3 步行动导览，快速了解常用功能"
          @click="toggleGuideCollapsed(false)"
        >
          <IconifyIcon icon="lucide:compass" class="size-3.5" />
          <span>上手导览</span>
        </button>

        <button
          v-if="isAdminRole"
          type="button"
          class="wb-ghost-btn"
          title="配置新客自动分流、公海回收规则与客户标签"
          @click="settingsOpen = true"
        >
          <IconifyIcon icon="lucide:sliders-horizontal" class="size-3.5" />
          <span>自动分客设置</span>
        </button>
      </div>
    </header>

    <!-- ==================== 2A. 客户跟进主工作台 ==================== -->
    <template v-if="mainTab === 'pipeline'">
      <!-- 方案一：今日 3 步行动导览条（让外贸业务员一进来就知道先干嘛、功能多实用，可一键收起） -->
      <section
        v-if="!guideCollapsed && hasAnyCustomer"
        class="wb-guide-strip"
      >
        <div class="wb-guide-cards">
          <button
            type="button"
            class="wb-guide-card"
            :class="{ 'is-highlight': triageCount > 0 }"
            @click="triageOpen = true"
          >
            <span class="wb-guide-num">1</span>
            <div class="min-w-0 flex-1 text-left">
              <div class="wb-guide-title">
                <span>挑新客 · 待甄别来信</span>
                <b v-if="triageCount > 0" class="wb-guide-badge wb-guide-badge--orange">
                  {{ triageCount }} 条待看
                </b>
                <b v-else class="wb-guide-badge wb-guide-badge--ok">已清空</b>
              </div>
              <div class="wb-guide-desc">
                AI 自动过滤广告与通知，看初筛建议后一键立项进新询盘
              </div>
            </div>
            <IconifyIcon icon="lucide:chevron-right" class="size-4 shrink-0 text-[#AEAEB2]" />
          </button>

          <button
            type="button"
            class="wb-guide-card"
            :class="{ 'is-highlight': chipCounts.due > 0 }"
            @click="focusDueCustomers"
          >
            <span class="wb-guide-num wb-guide-num--red">2</span>
            <div class="min-w-0 flex-1 text-left">
              <div class="wb-guide-title">
                <span>催到期 · 今日需跟进</span>
                <b v-if="chipCounts.due > 0" class="wb-guide-badge wb-guide-badge--red">
                  {{ chipCounts.due }} 位到期
                </b>
                <b v-else class="wb-guide-badge wb-guide-badge--ok">无逾期</b>
              </div>
              <div class="wb-guide-desc">
                点客户卡片「✦ AI跟进」可按当前阶段一键生成英文追单话术
              </div>
            </div>
            <IconifyIcon icon="lucide:chevron-right" class="size-4 shrink-0 text-[#AEAEB2]" />
          </button>

          <button
            type="button"
            class="wb-guide-card"
            @click="focusAdvanceCustomers"
          >
            <span class="wb-guide-num wb-guide-num--green">3</span>
            <div class="min-w-0 flex-1 text-left">
              <div class="wb-guide-title">
                <span>推成交 · 阶段跟进与背调</span>
                <b v-if="chipCounts.stage1 > 0" class="wb-guide-badge wb-guide-badge--blue">
                  {{ chipCounts.stage1 }} 位新询盘
                </b>
              </div>
              <div class="wb-guide-desc">
                点「→ 推进」或拖卡片换阶段；点开客户可一键 AI 背调公司
              </div>
            </div>
            <IconifyIcon icon="lucide:chevron-right" class="size-4 shrink-0 text-[#AEAEB2]" />
          </button>
        </div>

        <button
          type="button"
          class="wb-guide-close"
          title="收起导览条（随时可在右上角「上手导览」重新打开）"
          aria-label="收起上手导览条"
          @click="toggleGuideCollapsed(true)"
        >
          <IconifyIcon icon="lucide:x" class="size-3.5" />
        </button>
      </section>

      <!-- 简洁干净的阶段筛选条（去掉密密麻麻的无意义口号文字） -->
      <section class="wb-funnel">
        <button
          type="button"
          class="wb-stage-pill"
          :class="{ on: activeStage === null }"
          :title="`共 ${activePoolCount} 位跟进中客户（跟随当前搜索/筛选，不随当前选中阶段变化）`"
          @click="activeStage = null"
        >
          <span class="wb-stage-bar" style="background: #0071e3" />
          <div class="flex items-center justify-between gap-2">
            <span class="wb-stage-name">全部跟进中</span>
            <span class="wb-stage-num">{{ activePoolCount }}</span>
          </div>
          <div v-if="totalActiveUsd > 0" class="wb-stage-usd">
            {{ formatDealMoney(totalActiveUsd, 'USD') }}
          </div>
        </button>

        <button
          v-for="(st, idx) in stageFunnelStats"
          :key="st.value"
          type="button"
          class="wb-stage-pill"
          :class="{ on: activeStage === st.value }"
          :title="`${st.label}：${st.count} 个（跟随当前搜索/筛选，不随当前选中阶段变化）`"
          :style="
            activeStage === st.value
              ? { borderColor: st.color, background: st.bg }
              : undefined
          "
          @click="activeStage = activeStage === st.value ? null : st.value"
        >
          <div class="flex items-center justify-between gap-1.5">
            <span class="wb-stage-name">{{ idx + 1 }}. {{ st.label }}</span>
            <span class="wb-stage-num">{{ st.count }}</span>
          </div>
          <div class="wb-stage-meter">
            <i
              :style="{
                width: `${activePoolCount ? Math.round((st.count / activePoolCount) * 100) : 0}%`,
                background: st.color,
              }"
            />
          </div>
          <div v-if="st.usdSum > 0" class="wb-stage-usd font-semibold text-[#1D1D1F]">
            {{ formatDealMoney(st.usdSum, 'USD') }}
          </div>
        </button>

        <button
          type="button"
          class="wb-stage-pill wb-stage-pill--archived"
          :class="{ on: activeStage === 'archived' }"
          :title="`已暂缓 ${archivedPoolCount} 位（跟随当前搜索/筛选，不随当前选中阶段变化）`"
          @click="toggleArchivedStage"
        >
          <span class="wb-stage-bar" style="background: #8e8e93" />
          <div class="flex items-center justify-between gap-1.5">
            <span class="wb-stage-name inline-flex items-center gap-1">
              <IconifyIcon icon="lucide:pause-circle" class="size-3.5 text-[#636366]" />
              <span>已暂缓</span>
            </span>
            <span class="wb-stage-num">{{ archivedPoolCount }}</span>
          </div>
        </button>
      </section>

      <!-- 统计加载失败时显式提示并支持重试；列表仍可独立使用 -->
      <div
        v-if="statsError"
        class="flex items-center justify-between gap-2 rounded-xl border border-[#FF9500]/30 bg-[#FFF8EB] px-3 py-1.5 text-[12px] text-[#9A4400]"
      >
        <span class="inline-flex items-center gap-1.5">
          <IconifyIcon icon="lucide:alert-triangle" class="size-3.5 shrink-0" />
          <span>{{ statsErrorHint }}</span>
        </span>
        <button
          type="button"
          class="shrink-0 cursor-pointer border-none bg-transparent p-0 text-[12px] font-semibold text-[#0071E3] hover:underline"
          @click="loadStats"
        >
          重试
        </button>
      </div>

      <!-- 筛选栏：只保留最直白、人人都知道在哪标记的 2 个快捷筛选项 -->
      <section class="wb-filter-bar">
        <div class="wb-scope-seg">
          <button
            v-for="sc in scopeButtons"
            :key="sc.k"
            type="button"
            class="wb-scope-btn"
            :class="{ on: sceneScope === sc.k }"
            @click="sceneScope = sc.k as any"
          >
            {{ sc.l }}
          </button>
        </div>

        <div class="flex flex-wrap items-center gap-1.5">
          <Tooltip title="点击客户旁边的星标即可加入星标重点；数字随当前搜索/筛选统计，不随当前选中阶段变化">
            <button
              type="button"
              class="wb-chip"
              :class="{ 'wb-chip--amber': quickChip === 'starred' }"
              @click="toggleStarChip"
            >
              <IconifyIcon icon="lucide:star" class="size-3.5 text-[#FF9500]" />
              <span>星标重点</span>
              <b v-if="chipCounts.starred">{{ chipCounts.starred }}</b>
            </button>
          </Tooltip>

          <Tooltip title="在客户卡片或详情里点了「设跟进提醒」且今天到期/已逾期的客户会自动汇总到这里；数字随当前搜索/筛选统计，不随当前选中阶段变化">
            <button
              type="button"
              class="wb-chip"
              :class="{ 'wb-chip--red': quickChip === 'due' }"
              @click="toggleDueChip"
            >
              <IconifyIcon icon="lucide:calendar-clock" class="size-3.5 text-[#D70015]" />
              <span>到期需跟进</span>
              <b v-if="chipCounts.due">{{ chipCounts.due }}</b>
            </button>
          </Tooltip>

          <button
            v-if="hasActiveFilter"
            type="button"
            class="cursor-pointer border-none bg-transparent px-1.5 text-[12px] font-medium text-[#0071E3] hover:underline"
            @click="resetFilters"
          >
            清除筛选
          </button>
        </div>

        <div class="ml-auto flex flex-wrap items-center gap-2">
          <Input
            ref="searchInputRef"
            v-model:value="keyword"
            allow-clear
            placeholder="搜索客户、公司、产品… ( / )"
            class="!w-52 shrink-0"
            @press-enter="applyKeywordNow"
          >
            <template #prefix>
              <IconifyIcon icon="lucide:search" class="size-3.5 text-[#86868B]" />
            </template>
          </Input>

          <Popover
            v-model:open="moreFilterOpen"
            trigger="click"
            placement="bottomRight"
          >
            <template #content>
              <div class="flex w-[520px] max-w-[90vw] flex-col gap-3 p-1">
                <div class="flex items-center justify-between border-b border-black/[0.06] pb-2">
                  <span class="text-[13px] font-bold text-[#1D1D1F]">多维条件筛选</span>
                  <button
                    v-if="extraFilterCount > 0"
                    type="button"
                    class="cursor-pointer border-none bg-transparent p-0 text-[12px] font-medium text-[#0071E3] hover:underline"
                    @click="clearExtraFilters"
                  >
                    清空全部（{{ extraFilterCount }}）
                  </button>
                </div>

                <div class="grid grid-cols-2 gap-3">
                  <div>
                    <div class="mb-1 text-[11.5px] font-semibold text-[#3A3A3C]">
                      国家 / 地区
                    </div>
                    <Select
                      v-model:value="filterCountries"
                      mode="multiple"
                      :max-tag-count="2"
                      allow-clear
                      show-search
                      option-filter-prop="label"
                      placeholder="全部国家/地区"
                      :options="COUNTRY_OPTIONS"
                      class="w-full"
                    />
                  </div>

                  <div>
                    <div class="mb-1 text-[11.5px] font-semibold text-[#3A3A3C]">
                      需求产品
                    </div>
                    <AutoComplete
                      v-model:value="filterProduct"
                      allow-clear
                      :options="demandProductOptions"
                      :filter-option="
                        (input: string, opt: any) =>
                          String(opt?.value || '')
                            .toLowerCase()
                            .includes(input.toLowerCase())
                      "
                      placeholder="选择或输入需求产品关键词"
                      class="w-full"
                    />
                  </div>

                  <div>
                    <div class="mb-1 text-[11.5px] font-semibold text-[#3A3A3C]">
                      跟进负责人
                    </div>
                    <Select
                      :value="filterOwnerId"
                      allow-clear
                      show-search
                      option-filter-prop="label"
                      placeholder="全部负责人"
                      :options="ownerFilterOptions"
                      class="w-full"
                      @change="(v: any) => onSelectOwnerFilter(v ? Number(v) : undefined)"
                    />
                  </div>

                  <div>
                    <div class="mb-1 text-[11.5px] font-semibold text-[#3A3A3C]">
                      线索来源
                    </div>
                    <Select
                      v-model:value="filterSource"
                      allow-clear
                      placeholder="全部线索来源"
                      :options="sourceOptions"
                      class="w-full"
                    />
                  </div>

                  <div>
                    <div class="mb-1 text-[11.5px] font-semibold text-[#3A3A3C]">
                      表单来源
                    </div>
                    <AutoComplete
                      v-model:value="filterFormSource"
                      allow-clear
                      :options="formSourceOptions"
                      :filter-option="
                        (input: string, opt: any) =>
                          String(opt?.value || '')
                            .toLowerCase()
                            .includes(input.toLowerCase())
                      "
                      placeholder="选择或输入表单来源"
                      class="w-full"
                    />
                  </div>

                  <div>
                    <div class="mb-1 text-[11.5px] font-semibold text-[#3A3A3C]">
                      客户分类
                    </div>
                    <Select
                      v-model:value="filterLevel"
                      allow-clear
                      placeholder="全部等级（A/B/C/D）"
                      :options="LEVEL_FILTER_OPTIONS"
                      class="w-full"
                    />
                  </div>

                  <div class="col-span-2">
                    <div class="mb-1 flex items-center justify-between">
                      <span class="text-[11.5px] font-semibold text-[#3A3A3C]">
                        创建日期
                      </span>
                      <div class="flex items-center gap-2 text-[11px] text-[#0071E3]">
                        <button
                          type="button"
                          class="cursor-pointer border-none bg-transparent p-0 hover:underline"
                          @click="applyQuickDateRange('today')"
                        >
                          今天
                        </button>
                        <button
                          type="button"
                          class="cursor-pointer border-none bg-transparent p-0 hover:underline"
                          @click="applyQuickDateRange('week')"
                        >
                          近7天
                        </button>
                        <button
                          type="button"
                          class="cursor-pointer border-none bg-transparent p-0 hover:underline"
                          @click="applyQuickDateRange('30d')"
                        >
                          近30天
                        </button>
                        <button
                          type="button"
                          class="cursor-pointer border-none bg-transparent p-0 hover:underline"
                          @click="applyQuickDateRange('month')"
                        >
                          本月
                        </button>
                      </div>
                    </div>
                    <RangePicker
                      v-model:value="filterDateRange"
                      value-format="YYYY-MM-DD"
                      format="YYYY-MM-DD"
                      :placeholder="['开始日期', '结束日期']"
                      class="w-full"
                    />
                  </div>

                  <div v-if="tags.length">
                    <div class="mb-1 text-[11.5px] font-semibold text-[#3A3A3C]">
                      客户标签
                    </div>
                    <Select
                      v-model:value="filterTagId"
                      allow-clear
                      placeholder="全部标签"
                      :options="tags.map((t) => ({ label: t.name, value: t.id }))"
                      class="w-full"
                    />
                  </div>
                  <div v-if="natures.length">
                    <div class="mb-1 text-[11.5px] font-semibold text-[#3A3A3C]">
                      客户性质
                    </div>
                    <Select
                      v-model:value="filterNatureId"
                      allow-clear
                      placeholder="全部性质"
                      :options="natures.map((n) => ({ label: n.name, value: n.id }))"
                      class="w-full"
                    />
                  </div>
                </div>
              </div>
            </template>
            <button
              type="button"
              class="wb-chip"
              :class="{ 'wb-chip--blue': extraFilterCount > 0 }"
            >
              <IconifyIcon icon="lucide:filter" class="size-3.5" />
              <span>筛选</span>
              <b v-if="extraFilterCount">{{ extraFilterCount }}</b>
            </button>
          </Popover>

          <button
            type="button"
            class="wb-chip"
            title="自定义列表表头顺序、显示隐藏与列宽"
            @click="openColumnSettings"
          >
            <IconifyIcon icon="lucide:settings-2" class="size-3.5" />
            <span>列设置</span>
          </button>

          <div class="wb-view-seg">
            <button
              type="button"
              class="wb-view-btn"
              :class="{ on: viewMode === 'kanban' && activeStage !== 'archived' }"
              :disabled="activeStage === 'archived'"
              @click="setViewMode('kanban')"
            >
              <IconifyIcon icon="lucide:columns-3" class="size-3.5" />
              <span>看板视图</span>
            </button>
            <button
              type="button"
              class="wb-view-btn"
              :class="{ on: viewMode === 'table' || activeStage === 'archived' }"
              @click="setViewMode('table')"
            >
              <IconifyIcon icon="lucide:table-2" class="size-3.5" />
              <span>列表视图</span>
            </button>
          </div>
        </div>
      </section>

      <!-- 已选多维筛选条件回显条（有筛选才出现，一键单个移除） -->
      <div
        v-if="activeFilterChips.length > 0"
        class="flex flex-wrap items-center gap-1.5 px-0.5 text-[12px]"
      >
        <span class="text-[#86868B]">已选筛选：</span>
        <span
          v-for="chip in activeFilterChips"
          :key="chip.key"
          class="inline-flex items-center gap-1 rounded-full border border-[#0071E3]/20 bg-[#EBF5FF] px-2.5 py-0.5 font-medium text-[#005BB5]"
        >
          <span>{{ chip.label }}</span>
          <button
            type="button"
            class="inline-flex cursor-pointer items-center border-none bg-transparent p-0 text-[#005BB5]/70 hover:text-[#005BB5]"
            :aria-label="`移除${chip.label}`"
            @click="chip.clear"
          >
            <IconifyIcon icon="lucide:x" class="size-3" />
          </button>
        </span>
        <button
          type="button"
          class="ml-1 cursor-pointer border-none bg-transparent p-0 text-[12px] text-[#6E6E73] hover:text-[#1D1D1F] hover:underline"
          @click="clearExtraFilters"
        >
          清空全部
        </button>
      </div>

      <!-- 新手零客户引导态 -->
      <div
        v-if="!loading && !hasAnyCustomer && !keyword && !statsError"
        class="wb-onboarding"
      >
        <div class="wb-ob-head">
          <span class="wb-ob-icon">
            <IconifyIcon icon="lucide:sparkles" class="size-5" />
          </span>
          <div>
            <h3 class="m-0 text-[16px] font-bold text-[#1D1D1F]">
              欢迎使用客户跟进看板
            </h3>
            <p class="m-0 text-[12.5px] text-[#6E6E73]">
              渠道询盘自动识别建档 → 拖拽卡片推进阶段 → 设跟进提醒防遗忘 → 成交一键记订单
            </p>
          </div>
        </div>
        <div class="mt-4 grid grid-cols-3 gap-3">
          <div class="wb-ob-step">
            <b>① 接入海外沟通渠道</b>
            <p>绑定邮箱或 WhatsApp，买家发来询盘自动建入「1. 新询盘」。</p>
            <button
              type="button"
              class="wb-ghost-btn mt-auto self-start"
              @click="router.push('/v3/channel')"
            >
              去绑定渠道 ›
            </button>
          </div>
          <div class="wb-ob-step">
            <b>② 甄别来信或导入老客</b>
            <p>未确认意向的来信可在右上角「待甄别来信」一键立项，也支持 Excel 导入。</p>
            <div class="mt-auto flex gap-2">
              <button
                v-if="triageCount > 0"
                type="button"
                class="wb-primary-btn"
                @click="triageOpen = true"
              >
                处理待甄别 ({{ triageCount }})
              </button>
              <button
                v-if="canImportCustomer"
                type="button"
                class="wb-ghost-btn"
                @click="importOpen = true"
              >
                Excel 导入
              </button>
            </div>
          </div>
          <div class="wb-ob-step">
            <b>③ 手动新建客户</b>
            <p>填写买家称呼、国家与联系方式即可建档跟进。</p>
            <button
              type="button"
              class="wb-primary-btn mt-auto self-start"
              @click="openCreateCustomerModal"
            >
              + 新建客户
            </button>
          </div>
        </div>
      </div>

      <!-- ========== 视图 1：极简直观 6 列看板视图 ========== -->
      <Spin
        v-else-if="isKanbanActive"
        :spinning="loading"
        wrapper-class-name="wb-kanban-spin"
      >
        <div
          v-if="!loading && kanbanTotalCards === 0"
          class="wb-kanban-empty"
        >
          <Empty
            :image="Empty.PRESENTED_IMAGE_SIMPLE"
            :description="kanbanEmptyText"
          />
          <button
            v-if="kanbanAnyError || statsError"
            type="button"
            class="wb-ghost-btn !h-8"
            @click="retryCurrentFilter"
          >
            重试
          </button>
          <button
            v-if="hasActiveFilter"
            type="button"
            class="wb-ghost-btn !h-8"
            @click="resetFilters"
          >
            清空筛选
          </button>
        </div>
        <div
          v-else
          class="wb-kanban"
          :class="{ 'wb-kanban--single': typeof activeStage === 'number' }"
        >
          <div
            v-for="col in kanbanColumns"
            :key="col.value"
            class="wb-col"
            :class="{
              'wb-col--drop': dragOverStage === col.value,
              'wb-col--dim':
                typeof activeStage === 'number' && activeStage !== col.value,
            }"
            @dragover.prevent="dragOverStage = col.value"
            @dragleave="
              () => {
                if (dragOverStage === col.value) dragOverStage = null;
              }
            "
            @drop.prevent="onColumnDrop(col.value)"
          >
            <div class="wb-col-head">
              <div class="flex items-center gap-1.5">
                <span class="wb-col-dot" :style="{ background: col.color }" />
                <span class="text-[13px] font-bold text-[#1D1D1F]">
                  {{ col.label }}
                </span>
                <span class="wb-col-count">{{ col.total }}</span>
              </div>
              <span
                v-if="col.usd > 0"
                class="text-[11.5px] font-bold tabular-nums text-[#3A3A3C]"
              >
                {{ formatDealMoney(col.usd, 'USD') }}
              </span>
            </div>

            <div class="wb-col-body">
              <div v-if="col.cards.length === 0" class="wb-col-empty">
                {{ col.loading ? '加载中…' : '拖拽客户卡片到此列' }}
              </div>

              <article
                v-for="card in col.cards"
                :key="card.id"
                draggable="true"
                role="button"
                tabindex="0"
                class="wb-card"
                :class="{
                  'wb-card--dragging': draggingId === card.id,
                  'wb-card--urgent': card._health.overdueDays > 0,
                  'wb-card--arrived': justMovedId === card.id,
                }"
                @dragstart="(e) => onCardDragStart(e, card)"
                @dragend="onCardDragEnd"
                @click="inspectCustomer(card.id)"
                @keydown.enter.prevent="inspectCustomer(card.id)"
              >
                <!-- 第一行：头像 + 客户名 + 星标 -->
                <div class="flex items-start justify-between gap-2">
                  <div class="flex min-w-0 items-center gap-2">
                    <span
                      class="wb-card-avatar"
                      :style="{ background: crmAvatarBg(card.name || card.id) }"
                    >
                      {{ crmInitial(card.name) }}
                    </span>
                    <div class="min-w-0">
                      <div class="truncate text-[13.5px] font-bold text-[#1D1D1F]">
                        {{ card.name }}
                      </div>
                      <div class="truncate text-[11.5px] text-[#6E6E73]">
                        {{ card.companyName || card.email || card.whatsapp || '点击补充客户资料' }}
                      </div>
                    </div>
                  </div>
                  <button
                    type="button"
                    class="wb-star"
                    :class="{ on: card.starred }"
                    title="设为星标重点客户"
                    :aria-label="card.starred ? '取消星标重点客户' : '设为星标重点客户'"
                    @click.stop="onInlineStar(card)"
                  >
                    <IconifyIcon icon="lucide:star" class="size-4" />
                  </button>
                </div>

                <!-- 第二行：客户分类 + 国旗与当地时间 + 负责人 + 已背调 -->
                <div
                  v-if="
                    card.level ||
                    card.countryCode ||
                    (card.ownerUserName && sceneScope !== 'mine') ||
                    researchMap[card.id]?.status === 'done' ||
                    card._peerHint
                  "
                  class="mt-2 flex flex-wrap items-center gap-1.5 text-[11px]"
                >
                  <span
                    v-if="card.level"
                    class="wb-mini-tag wb-mini-tag--level"
                  >
                    {{ levelLabel(card.level) }}
                  </span>

                  <span
                    v-if="card.countryCode"
                    class="wb-mini-tag"
                    :class="{ 'wb-mini-tag--awake': card._clock?.period === 'day' }"
                  >
                    {{ countryFlag(card.countryCode) }}
                    {{ countryName(card.countryCode) }}
                    <template v-if="card._clock">
                      · {{ card._clock.icon }} {{ card._clock.time }}
                    </template>
                  </span>

                  <span
                    v-if="card.ownerUserName && sceneScope !== 'mine'"
                    class="wb-mini-tag wb-mini-tag--owner"
                  >
                    {{ card.ownerUserName }}
                  </span>

                  <span
                    v-if="researchMap[card.id]?.status === 'done'"
                    class="wb-mini-tag wb-mini-tag--blue"
                  >
                    已背调
                  </span>

                  <span
                    v-if="card._peerHint"
                    class="wb-mini-tag wb-mini-tag--warn"
                    :title="card._peerHint"
                  >
                    同企撞单提醒
                  </span>
                </div>

                <!-- 第三行：需求产品与预估金额（有填写才显示，不占空位） -->
                <div
                  v-if="
                    card._board.amount ||
                    card.demandProduct ||
                    card._board.productQty ||
                    card._board.quoteTerms
                  "
                  class="wb-card-deal"
                >
                  <span
                    v-if="card._board.amount"
                    class="shrink-0 font-bold tabular-nums text-[#0071E3]"
                  >
                    {{ formatDealMoney(card._board.amount, card._board.currency) }}
                  </span>
                  <span class="truncate text-[#3A3A3C]">
                    {{ card.demandProduct || card._board.productQty || card._board.quoteTerms }}
                  </span>
                </div>

                <!-- 彩色业务标签 -->
                <div
                  v-if="
                    Array.isArray(card.tagIds) &&
                    card.tagIds.some((tid: number) => Boolean(tagNameById(tid)))
                  "
                  class="mt-1.5 flex flex-wrap gap-1"
                >
                  <span
                    v-for="tid in card.tagIds
                      .filter((tid: number) => Boolean(tagNameById(tid)))
                      .slice(0, 3)"
                    :key="tid"
                    class="rounded-full px-2 py-0.5 text-[10px] font-semibold"
                    :style="{
                      color: tagColorById(tid),
                      background: `${tagColorById(tid)}15`,
                    }"
                  >
                    {{ tagNameById(tid) }}
                  </span>
                </div>

                <!-- 快捷实用动作行：一键联系 + AI 帮跟进 + 一键推进下一阶段 -->
                <div class="wb-card-actions" @click.stop>
                  <button
                    type="button"
                    class="wb-card-act"
                    :title="
                      card.whatsapp || card.mobile
                        ? '打开 WhatsApp/社媒会话直接发消息'
                        : card.email
                          ? '打开写邮件页面直接联系'
                          : '点开补充联系方式'
                    "
                    @click="quickContactCustomer(card)"
                  >
                    <IconifyIcon
                      :icon="card.whatsapp || card.mobile ? 'lucide:message-circle' : 'lucide:mail'"
                      class="size-3"
                    />
                    <span>联系</span>
                  </button>
                  <button
                    v-if="aiHealth.configured"
                    type="button"
                    class="wb-card-act wb-card-act--ai"
                    title="让 AI 根据当前阶段一键生成针对性英文跟进话术"
                    @click="quickOpenAiPitch(card)"
                  >
                    <IconifyIcon icon="lucide:sparkles" class="size-3" />
                    <span>AI跟进</span>
                  </button>
                  <button
                    v-if="nextStageMetaOf(card)"
                    type="button"
                    class="wb-card-act wb-card-act--next"
                    :title="`将客户推进至「${nextStageMetaOf(card)?.label}」`"
                    @click="quickAdvanceStage(card)"
                  >
                    <span>→ {{ nextStageMetaOf(card)?.short }}</span>
                  </button>
                </div>

                <!-- 底部：极其直观的「📅 设跟进提醒」按钮（与顶部「到期需跟进」一一对应） + 可读文字「转交」 -->
                <div
                  class="mt-2.5 flex items-center justify-between gap-2 border-t border-[#F2F2F7] pt-2"
                  @click.stop
                >
                  <Popover
                    :open="remindPopRowId === card.id"
                    trigger="click"
                    placement="bottomLeft"
                    @open-change="(v) => openRemindPop(card, v)"
                  >
                    <template #content>
                      <div class="w-64 p-1" @click.stop>
                        <div class="mb-1.5 text-[12px] font-bold text-[#1D1D1F]">
                          设置下次跟进提醒 · {{ card.name }}
                        </div>
                        <div class="grid grid-cols-4 gap-1">
                          <button
                            v-for="d in [
                              { l: '明天', v: 1 },
                              { l: '3天后', v: 3 },
                              { l: '一周后', v: 7 },
                              { l: '两周后', v: 14 },
                            ]"
                            :key="d.v"
                            type="button"
                            class="wb-quick-day"
                            :disabled="remindSaving"
                            @click="
                              applyRemindDate(
                                card,
                                dayjs().add(d.v, 'day').format('YYYY-MM-DD'),
                              )
                            "
                          >
                            {{ d.l }}
                          </button>
                        </div>
                        <div class="mt-2 flex gap-1.5">
                          <DatePicker
                            v-model:value="remindCustomDate"
                            size="small"
                            value-format="YYYY-MM-DD"
                            format="YYYY-MM-DD"
                            :allow-clear="false"
                            class="flex-1"
                          />
                          <button
                            type="button"
                            class="wb-primary-btn !h-7 !px-2.5 !text-[11.5px]"
                            :disabled="remindSaving"
                            @click="applyRemindDate(card, remindCustomDate)"
                          >
                            确定
                          </button>
                        </div>
                        <Input
                          v-model:value="remindNote"
                          size="small"
                          class="mt-2"
                          placeholder="选填：顺便记一句跟进备注…"
                        />
                        <div v-if="card._health.nextLabel && !card._board.archived" class="mt-1.5 text-right">
                          <button
                            type="button"
                            class="cursor-pointer border-none bg-transparent p-0 text-[11px] text-[#86868B] hover:text-[#D70015]"
                            @click="applyRemindDate(card, null)"
                          >
                            清除提醒日期
                          </button>
                        </div>
                      </div>
                    </template>

                    <button
                      type="button"
                      class="wb-remind-btn"
                      :class="
                        card._health.nextLabel
                          ? `wb-remind-btn--${card._health.nextTone}`
                          : 'wb-remind-btn--empty'
                      "
                    >
                      <IconifyIcon icon="lucide:calendar-clock" class="size-3" />
                      <span>{{ card._health.nextLabel || '设跟进提醒' }}</span>
                    </button>
                  </Popover>

                  <!-- 仅当公司有多位成员时，提供带文字的「转交」链接，不再放看不懂的小图标 -->
                  <Popover
                    v-if="simpleUsers.length > 1"
                    :open="cardAssignPopId === card.id"
                    trigger="click"
                    placement="bottomRight"
                    @open-change="(v) => (cardAssignPopId = v ? card.id : null)"
                  >
                    <template #content>
                      <div class="w-44 p-1" @click.stop>
                        <div class="mb-1 px-1.5 text-[11.5px] font-bold text-[#1D1D1F]">
                          转交给团队成员：
                        </div>
                        <div class="flex max-h-52 flex-col gap-0.5 overflow-y-auto">
                          <button
                            v-for="u in simpleUsers"
                            :key="u.id"
                            type="button"
                            class="flex cursor-pointer items-center justify-between rounded-lg border-none px-2.5 py-1.5 text-left text-[12px]"
                            :class="
                              card.ownerUserId === u.id
                                ? 'bg-[#E8F2FF] font-semibold text-[#0071E3]'
                                : 'bg-transparent text-[#1D1D1F] hover:bg-[#F2F2F7]'
                            "
                            @click="handleCardQuickAssign(card, u.id)"
                          >
                            <span>{{ u.nickname }}</span>
                            <span v-if="card.ownerUserId === u.id" class="text-[10px]">
                              当前
                            </span>
                          </button>
                        </div>
                      </div>
                    </template>
                    <button type="button" class="wb-text-link">转交</button>
                  </Popover>
                </div>
              </article>

              <!-- 本列加载失败：保留已加载卡片，可重试 -->
              <div
                v-if="col.error && !col.loading"
                class="flex justify-center"
              >
                <button
                  type="button"
                  class="wb-ghost-btn !h-7 !text-[11.5px]"
                  @click="retryKanbanColumn(col.value)"
                >
                  加载失败，点击重试
                </button>
              </div>

              <!-- 本列独立分页：加载更多（按每列自己的页码向后端追加） -->
              <div v-if="col.hasMore" class="flex justify-center">
                <button
                  type="button"
                  class="wb-ghost-btn !h-7 !text-[11.5px]"
                  :disabled="col.loading"
                  @click="loadMoreKanban(col.value)"
                >
                  {{
                    col.loading
                      ? '加载中…'
                      : `加载更多（已加载 ${col.loaded} / ${col.total}）`
                  }}
                </button>
              </div>
            </div>
          </div>
        </div>
      </Spin>

      <!-- ========== 视图 2：清爽列表视图 ========== -->
      <div v-else class="wb-table-wrap">
        <!-- 列表加载失败：筛选变化后保留旧结果时必须说明当前展示的是上次筛选的数据 -->
        <div
          v-if="tableErrorHint"
          class="mb-2 flex items-center justify-between gap-2 rounded-xl border border-[#FF9500]/30 bg-[#FFF8EB] px-3 py-1.5 text-[12px] text-[#9A4400]"
        >
          <span class="inline-flex items-center gap-1.5">
            <IconifyIcon icon="lucide:alert-triangle" class="size-3.5 shrink-0" />
            <span>{{ tableErrorHint }}</span>
          </span>
          <button
            type="button"
            class="shrink-0 cursor-pointer border-none bg-transparent p-0 text-[12px] font-semibold text-[#0071E3] hover:underline"
            @click="retryCurrentFilter"
          >
            点此重试
          </button>
        </div>

        <div v-if="selectedIds.length > 0" class="wb-batch-bar">
          <span class="text-[12.5px] font-semibold text-[#1D1D1F]">
            已勾选 <b class="text-[#0071E3]">{{ selectedIds.length }}</b> 位客户
          </span>
          <button type="button" class="wb-ghost-btn !h-8" @click="openBatchTransfer">
            <IconifyIcon icon="lucide:arrow-right-left" class="size-3.5" />
            <span>批量转交成员</span>
          </button>
          <button type="button" class="wb-ghost-btn !h-8" @click="confirmBatchResearch">
            <IconifyIcon icon="lucide:radar" class="size-3.5" />
            <span>批量 AI 背调</span>
          </button>
          <button type="button" class="wb-ghost-btn !h-8" @click="confirmBatchPutPool">
            <IconifyIcon icon="lucide:globe" class="size-3.5" />
            <span>放回公海</span>
          </button>
          <button
            type="button"
            class="ml-auto cursor-pointer border-none bg-transparent text-[12px] text-[#6E6E73] hover:text-[#1D1D1F]"
            @click="selectedIds = []"
          >
            取消选择
          </button>
        </div>

        <Spin :spinning="loading">
          <Table
            :columns="tableColumns"
            :data-source="tableCustomers"
            :row-key="(r: any) => r.id"
            :scroll="{ x: tableScrollX }"
            :row-selection="{
              columnWidth: 44,
              selectedRowKeys: selectedIds,
              onChange: (keys: any[]) => {
                selectedIds = keys.map(Number);
              },
            }"
            :pagination="tablePagination"
            @change="handleTableChange"
            :custom-row="
              (record: any) => ({
                onClick: (event: MouseEvent) => {
                  // 勾选框/按钮等控件上的点击不要顺带打开详情（窄屏尤其容易误触）
                  if (shouldOpenCustomerOnRowClick(event.target)) {
                    inspectCustomer(record.id);
                  }
                },
                style: 'cursor: pointer',
              })
            "
            size="middle"
          >
            <template #headerCell="{ column }">
              <div
                class="wb-th"
                :class="{
                  'is-locked': isLockedColumn(String(column.key)),
                  'is-dragging': headerDragKey === column.key,
                }"
                :draggable="!isLockedColumn(String(column.key))"
                :title="
                  isLockedColumn(String(column.key))
                    ? '固定列，不可拖动'
                    : '按住表头拖动可调整列顺序'
                "
                @dragstart="onHeaderDragStart($event, String(column.key))"
                @dragover="onHeaderDragOver($event, String(column.key))"
                @drop="onHeaderDrop($event, String(column.key))"
                @dragend="onHeaderDragEnd"
              >
                <span class="wb-th__title">{{ column.title }}</span>
                <span
                  v-if="column.key !== 'quick'"
                  class="wb-th__resize"
                  title="拖动调整列宽"
                  @mousedown.stop.prevent="startColumnResize($event, String(column.key))"
                  @click.stop
                />
              </div>
            </template>

            <template #emptyText>
              <Empty
                :image="Empty.PRESENTED_IMAGE_SIMPLE"
                :description="tableEmptyText"
              />
            </template>

            <template #bodyCell="{ column, record }">
              <template v-if="column.key === 'buyer'">
                <div class="flex items-center gap-2.5">
                  <button
                    type="button"
                    class="wb-star"
                    :class="{ on: record.starred }"
                    title="设为星标重点"
                    @click.stop="onInlineStar(record)"
                  >
                    <IconifyIcon icon="lucide:star" class="size-4" />
                  </button>
                  <span
                    class="wb-card-avatar"
                    :style="{ background: crmAvatarBg(record.name || record.id) }"
                  >
                    {{ crmInitial(record.name) }}
                  </span>
                  <div class="min-w-0">
                    <div class="flex items-center gap-1.5">
                      <span class="truncate font-semibold text-[#1D1D1F]">
                        {{ record.name }}
                      </span>
                      <span
                        v-if="record.level"
                        class="wb-mini-tag wb-mini-tag--level shrink-0"
                      >
                        {{ levelLabel(record.level) }}
                      </span>
                      <span
                        v-if="record._peerHint"
                        class="rounded bg-[#FFF2ED] px-1.5 py-0.5 text-[10px] font-semibold text-[#C93400]"
                        :title="record._peerHint"
                      >
                        同企撞单
                      </span>
                    </div>
                    <div class="truncate text-[11.5px] text-[#6E6E73]">
                      {{ record.companyName || record.email || record.whatsapp || '—' }}
                    </div>
                  </div>
                </div>
              </template>

              <template v-else-if="column.key === 'tags'">
                <div
                  v-if="
                    Array.isArray(record.tagIds) &&
                    record.tagIds.some((tid: number) => Boolean(tagNameById(tid)))
                  "
                  class="flex flex-wrap gap-1"
                >
                  <template v-for="tid in record.tagIds" :key="tid">
                    <span
                      v-if="tagNameById(tid)"
                      class="inline-flex items-center gap-1 rounded-full px-2 py-0.5 text-[11px] font-medium"
                      :style="{
                        color: tagColorById(tid),
                        background: `${tagColorById(tid)}14`,
                      }"
                    >
                      {{ tagNameById(tid) }}
                    </span>
                  </template>
                </div>
                <span v-else class="text-[#C7C7CC]">—</span>
              </template>

              <template v-else-if="column.key === 'nature'">
                <span
                  v-if="record.natureId && natureNameById(record.natureId)"
                  class="inline-flex items-center gap-1 rounded-full px-2 py-0.5 text-[11px] font-medium"
                  :style="{
                    color: natureColorById(record.natureId),
                    background: `${natureColorById(record.natureId)}14`,
                  }"
                >
                  {{ natureNameById(record.natureId) }}
                </span>
                <span v-else class="text-[#C7C7CC]">—</span>
              </template>

              <template v-else-if="column.key === 'country'">
                <div v-if="record.countryCode" class="text-[12.5px] text-[#3A3A3C]">
                  <div>
                    {{ countryFlag(record.countryCode) }}
                    {{ countryName(record.countryCode) }}
                  </div>
                  <div
                    v-if="record._clock"
                    class="text-[11px]"
                    :class="
                      record._clock.period === 'day'
                        ? 'font-medium text-[#1E7E34]'
                        : 'text-[#86868B]'
                    "
                  >
                    {{ record._clock.icon }} 当地 {{ record._clock.time }}
                  </div>
                </div>
                <span v-else class="text-[#C7C7CC]">—</span>
              </template>

              <template v-else-if="column.key === 'stage'">
                <div @click.stop>
                  <Select
                    size="small"
                    class="w-32"
                    :value="record._stage"
                    :options="
                      PIPELINE_STAGES.map((s) => ({ label: s.label, value: s.value }))
                    "
                    @change="(v: any) => applyStageChange(record, Number(v), true)"
                  />
                </div>
              </template>

              <template v-else-if="column.key === 'outreach'">
                <div @click.stop>
                  <OutreachProgressBar
                    :progress="outreachMap[record.id]?.progress"
                    :reminder="outreachMap[record.id]?.reminder"
                    compact
                    @click="inspectCustomer(record.id)"
                  />
                </div>
              </template>

              <template v-else-if="column.key === 'board'">
                <div class="wb-board-cell text-[12px]">
                  <span
                    v-if="record._board.amount"
                    class="wb-board-amount font-bold tabular-nums text-[#0071E3]"
                  >
                    {{ formatDealMoney(record._board.amount, record._board.currency) }}
                  </span>
                  <span
                    v-if="boardCellText(record) !== '—' || !record._board.amount"
                    class="wb-board-text text-[#3A3A3C]"
                    :title="boardCellText(record)"
                  >
                    {{ boardCellText(record) }}
                  </span>
                </div>
              </template>

              <template v-else-if="column.key === 'latestMsg'">
                <div
                  class="wb-cell-followup"
                  :title="latestMessageCellText(record) || '暂无聊天信息'"
                >
                  <template v-if="latestMessageCellText(record)">
                    <span class="wb-clamp2 text-[#1D1D1F]">
                      {{ latestMessageCellText(record) }}
                    </span>
                    <span
                      v-if="record.latestMessageTime || record.latestMessageChannel"
                      class="wb-followup-meta"
                    >
                      {{
                        [
                          followUpTimeText(record.latestMessageTime),
                          record.latestMessageChannel,
                        ]
                          .filter(Boolean)
                          .join(' · ')
                      }}
                    </span>
                  </template>
                  <span v-else class="text-[#86868B]">—</span>
                </div>
              </template>

              <template v-else-if="column.key === 'remark'">
                <div class="wb-cell-remark" @click.stop>
                  <template v-if="remarkEditId === record.id">
                    <Input.TextArea
                      ref="remarkInputRef"
                      v-model:value="remarkDraft"
                      :rows="2"
                      :maxlength="500"
                      placeholder="填写客户备注，回车保存"
                      class="wb-remark-input"
                      @press-enter.prevent="saveRemarkEdit(record)"
                      @keydown.esc.stop="cancelRemarkEdit"
                    />
                    <div class="mt-1 flex items-center gap-2">
                      <button
                        type="button"
                        class="wb-remark-btn is-primary"
                        :disabled="remarkSaving"
                        @click="saveRemarkEdit(record)"
                      >
                        {{ remarkSaving ? '保存中…' : '保存' }}
                      </button>
                      <button
                        type="button"
                        class="wb-remark-btn"
                        :disabled="remarkSaving"
                        @click="cancelRemarkEdit"
                      >
                        取消
                      </button>
                    </div>
                  </template>
                  <button
                    v-else
                    type="button"
                    class="wb-remark-view"
                    :title="record.remark || '点击填写备注'"
                    @click="startRemarkEdit(record)"
                  >
                    <span v-if="record.remark" class="wb-clamp2">{{ record.remark }}</span>
                    <span v-else class="text-[#86868B]">—</span>
                    <IconifyIcon
                      icon="lucide:pencil"
                      class="wb-remark-edit-icon size-3"
                    />
                  </button>
                </div>
              </template>

              <template v-else-if="column.key === 'followup'">
                <button
                  type="button"
                  class="wb-cell-followup"
                  :title="
                    record.latestFollowUpContent
                      ? `${record.latestFollowUpContent}\n（点击查看全部历史跟进记录）`
                      : '暂无跟进小记，点击查看客户跟进'
                  "
                  @click.stop="openFollowUpHistory(record)"
                >
                  <template v-if="record.latestFollowUpContent">
                    <span class="wb-clamp2">{{ record.latestFollowUpContent }}</span>
                    <span class="wb-followup-meta">
                      {{ followUpTimeText(record.latestFollowUpTime) }}
                      <template v-if="record.latestFollowUpCreator">
                        · {{ record.latestFollowUpCreator }}
                      </template>
                    </span>
                  </template>
                  <span v-else class="text-[#86868B]">—</span>
                </button>
              </template>

              <template v-else-if="column.key === 'origin'">
                <div class="min-w-0 text-[12px]">
                  <div class="truncate text-[#3A3A3C]">
                    {{
                      [
                        record.source ? sourceLabel(record.source) : '',
                        record.formSource || '',
                      ]
                        .filter((v) => v && v !== '-')
                        .join(' · ') || '—'
                    }}
                  </div>
                  <div class="tabular-nums text-[11px] text-[#86868B]">
                    {{ record.createTime ? dayjs(record.createTime).format('YYYY-MM-DD') : '—' }}
                  </div>
                </div>
              </template>

              <template v-else-if="column.key === 'research'">
                <span
                  v-if="researchMap[record.id]?.status === 'done'"
                  class="line-clamp-2 text-[11.5px] text-[#3A3A3C]"
                  :title="researchMap[record.id]?.summary"
                >
                  ✦ {{ researchMap[record.id]?.summary || '已完成背调' }}
                </span>
                <span
                  v-else-if="researchMap[record.id]?.status === 'running'"
                  class="text-[11.5px] text-[#0071E3]"
                >
                  背调中…
                </span>
                <span v-else class="text-[11.5px] text-[#C7C7CC]">未背调</span>
              </template>

              <!-- 列表行内也能直接点击设置/修改下次跟进日期 -->
              <template v-else-if="column.key === 'next'">
                <div @click.stop>
                  <Popover
                    :open="remindPopRowId === record.id"
                    trigger="click"
                    placement="bottomLeft"
                    @open-change="(v) => openRemindPop(record, v)"
                  >
                    <template #content>
                      <div class="w-60 p-1" @click.stop>
                        <div class="mb-1.5 text-[12px] font-bold text-[#1D1D1F]">
                          设置下次跟进提醒
                        </div>
                        <div class="grid grid-cols-4 gap-1">
                          <button
                            v-for="d in [
                              { l: '明天', v: 1 },
                              { l: '3天后', v: 3 },
                              { l: '一周后', v: 7 },
                              { l: '两周后', v: 14 },
                            ]"
                            :key="d.v"
                            type="button"
                            class="wb-quick-day"
                            :disabled="remindSaving"
                            @click="
                              applyRemindDate(
                                record,
                                dayjs().add(d.v, 'day').format('YYYY-MM-DD'),
                              )
                            "
                          >
                            {{ d.l }}
                          </button>
                        </div>
                        <div class="mt-2 flex gap-1.5">
                          <DatePicker
                            v-model:value="remindCustomDate"
                            size="small"
                            value-format="YYYY-MM-DD"
                            format="YYYY-MM-DD"
                            :allow-clear="false"
                            class="flex-1"
                          />
                          <button
                            type="button"
                            class="wb-primary-btn !h-7 !px-2.5 !text-[11.5px]"
                            :disabled="remindSaving"
                            @click="applyRemindDate(record, remindCustomDate)"
                          >
                            确定
                          </button>
                        </div>
                        <Input
                          v-model:value="remindNote"
                          size="small"
                          class="mt-2"
                          placeholder="选填：顺便记一句跟进备注…"
                        />
                        <div v-if="record._health.nextLabel && !record._board.archived" class="mt-1.5 text-right">
                          <button
                            type="button"
                            class="cursor-pointer border-none bg-transparent p-0 text-[11px] text-[#86868B] hover:text-[#D70015]"
                            @click="applyRemindDate(record, null)"
                          >
                            清除提醒日期
                          </button>
                        </div>
                      </div>
                    </template>
                    <button
                      type="button"
                      class="wb-remind-btn"
                      :class="
                        record._health.nextLabel
                          ? `wb-remind-btn--${record._health.nextTone}`
                          : outreachMap[record.id]?.reminder?.source === 'system'
                            ? outreachMap[record.id]?.reminder?.overdue
                              ? 'wb-remind-btn--danger'
                              : 'wb-remind-btn--info'
                            : 'wb-remind-btn--empty'
                      "
                    >
                      <IconifyIcon icon="lucide:calendar-clock" class="size-3" />
                      <span v-if="record._health.nextLabel">
                        {{ record._health.nextLabel }}
                      </span>
                      <span
                        v-else-if="
                          outreachMap[record.id]?.reminder?.source === 'system' &&
                          outreachMap[record.id]?.reminder?.primaryTime
                        "
                      >
                        智能触达 ·
                        {{
                          fmtDateTime(
                            outreachMap[record.id]!.reminder!.primaryTime,
                            'MM-DD',
                            '',
                          )
                        }}
                      </span>
                      <span v-else>设跟进提醒</span>
                    </button>
                  </Popover>
                </div>
              </template>

              <template v-else-if="column.key === 'owner'">
                <span class="text-[12px] font-medium text-[#3A3A3C]">
                  {{ record.ownerUserName || '—' }}
                </span>
              </template>

              <template v-else-if="column.key === 'quick'">
                <div class="flex items-center justify-end gap-1" @click.stop>
                  <Tooltip
                    :title="
                      record.whatsapp || record.mobile
                        ? '直达会话发消息'
                        : record.email
                          ? '直达发邮件'
                          : '补充联系方式'
                    "
                  >
                    <button
                      type="button"
                      class="wb-card-act"
                      @click="quickContactCustomer(record)"
                    >
                      <IconifyIcon
                        :icon="
                          record.whatsapp || record.mobile
                            ? 'lucide:message-circle'
                            : 'lucide:mail'
                        "
                        class="size-3"
                      />
                      <span>联系</span>
                    </button>
                  </Tooltip>
                  <Tooltip v-if="aiHealth.configured" title="一键生成当前阶段 AI 英文追单话术">
                    <button
                      type="button"
                      class="wb-card-act wb-card-act--ai"
                      @click="quickOpenAiPitch(record)"
                    >
                      <IconifyIcon icon="lucide:sparkles" class="size-3" />
                      <span>AI跟进</span>
                    </button>
                  </Tooltip>
                  <Tooltip
                    v-if="record._board?.archived"
                    title="恢复到正常跟进管道"
                  >
                    <button
                      type="button"
                      class="wb-card-act wb-card-act--next"
                      @click="handleRestoreArchived(record)"
                    >
                      <span>恢复跟进</span>
                    </button>
                  </Tooltip>
                  <Tooltip
                    v-else-if="nextStageMetaOf(record)"
                    :title="`一键推进到「${nextStageMetaOf(record)?.label}」`"
                  >
                    <button
                      type="button"
                      class="wb-card-act wb-card-act--next"
                      @click="quickAdvanceStage(record)"
                    >
                      <span>→ {{ nextStageMetaOf(record)?.short }}</span>
                    </button>
                  </Tooltip>
                </div>
              </template>
            </template>
          </Table>
        </Spin>
      </div>
    </template>

    <!-- ==================== 2B. 客户公海与查重 ==================== -->
    <PoolPanel
      v-else-if="mainTab === 'pool'"
      ref="poolPanelRef"
      :initial-mode="poolView"
      @claimed="loadPipeline"
      @inspect="inspectCustomer"
    />

    <!-- ==================== 2C. 成交订单台账 ==================== -->
    <OrdersPanel
      v-else
      ref="ordersPanelRef"
      @create-order="openCreateOrderModal(null)"
      @edit-order="(ord) => openEditOrderModal(ord, null)"
      @inspect-customer="inspectCustomer"
    />

    <!-- ==================== 抽屉与弹窗组 ==================== -->
    <TriageDrawer
      v-model:open="triageOpen"
      @count-change="(n) => (triageCount = n)"
      @promoted="
        (newId) => {
          loadPipeline();
          if (newId) inspectCustomer(newId);
        }
      "
    />

    <CustomerDrawer
      ref="drawerRef"
      v-model:open="drawerOpen"
      :customer-id="activeCustomerId"
      :tags="tags"
      :natures="natures"
      :position-label="
        activeIndexInList >= 0
          ? `${activeIndexInList + 1} / ${drawerCustomers.length}`
          : ''
      "
      :has-prev="activeIndexInList > 0"
      :has-next="
        activeIndexInList >= 0 &&
        activeIndexInList < drawerCustomers.length - 1
      "
      @prev="stepDrawer(-1)"
      @next="stepDrawer(1)"
      @changed="loadPipeline"
      @tags-changed="handleTagCreated"
      @natures-changed="handleNatureCreated"
      @open-order-modal="openCreateOrderModal"
      @edit-order-modal="openEditOrderModal"
    />

    <Drawer
      v-model:open="settingsOpen"
      :width="660"
      placement="right"
      :closable="false"
    >
      <div class="wb-set-drawer">
        <header class="wb-set-head">
          <div class="flex items-center gap-2.5">
            <span class="wb-set-orb">
              <IconifyIcon icon="lucide:sliders-horizontal" class="size-4" />
            </span>
            <div>
              <h3 class="m-0 text-[16px] font-bold text-[#1D1D1F]">
                询盘分流、标签与公海规则
              </h3>
              <p class="m-0 text-[12px] text-[#86868B]">
                配置新询盘自动分配规则、客户标签、客户性质与公海自动回收策略
              </p>
            </div>
          </div>
          <button
            type="button"
            class="wb-set-close"
            @click="settingsOpen = false"
          >
            <IconifyIcon icon="lucide:x" class="size-4" />
          </button>
        </header>
        <div class="wb-set-body">
          <SettingsView
            @tags-changed="loadTaxonomyAndUsers"
            @natures-changed="loadTaxonomyAndUsers"
          />
        </div>
      </div>
    </Drawer>

    <QuickOrderModal
      v-model:open="orderModalOpen"
      :customer="orderModalCustomer"
      :order="orderModalRecord"
      @success="handleOrderSaved"
    />

    <!-- 新建客户弹窗（对齐 20 列标准客户资料） -->
    <Modal
      v-model:open="createOpen"
      title="新建客户"
      :width="560"
      centered
      :confirm-loading="creating"
      ok-text="保存建档"
      cancel-text="取消"
      wrap-class-name="ap-modal-sheet"
      @ok="handleCreateCustomer"
    >
      <p class="wb-modal-hint">
        <span>*</span> 客户姓名与公司名称至少填一项；保存后自动进入「1. 新询盘」。
      </p>
      <div class="grid grid-cols-2 gap-3 pt-1">
        <div>
          <label class="wb-modal-lbl">客户姓名 / 称呼</label>
          <Input
            v-model:value="newCustForm.name"
            aria-label="客户姓名或称呼"
            placeholder="例如：Michael Miller"
          />
          <p v-if="createErrors.contact" class="wb-modal-err">{{ createErrors.contact }}</p>
        </div>
        <div>
          <label class="wb-modal-lbl">公司名称</label>
          <Input
            v-model:value="newCustForm.companyName"
            aria-label="公司名称"
            placeholder="例如：Nordic Home GmbH"
          />
        </div>
        <div>
          <label class="wb-modal-lbl">国家 / 地区</label>
          <Select
            v-model:value="newCustForm.countryCode"
            aria-label="国家或地区"
            show-search
            option-filter-prop="label"
            placeholder="选择国家/地区（可自动识别）"
            :options="COUNTRY_OPTIONS"
            class="w-full"
            @change="countryTouched = true"
          />
        </div>
        <div>
          <label class="wb-modal-lbl">跟进负责人</label>
          <Select
            v-model:value="newCustForm.ownerUserId"
            aria-label="跟进负责人"
            show-search
            option-filter-prop="label"
            placeholder="默认归属自己"
            :options="simpleUsers.map((u) => ({ label: u.nickname, value: u.id }))"
            class="w-full"
          />
        </div>
        <div>
          <label class="wb-modal-lbl">WhatsApp / 电话</label>
          <Input
            v-model:value="newCustForm.whatsapp"
            aria-label="WhatsApp 或电话"
            placeholder="+49 151 23456789"
          />
          <p v-if="createErrors.phone" class="wb-modal-err">{{ createErrors.phone }}</p>
        </div>
        <div>
          <label class="wb-modal-lbl">电子邮箱</label>
          <Input
            v-model:value="newCustForm.email"
            aria-label="电子邮箱"
            placeholder="buyer@company.com"
          />
          <p v-if="createErrors.email" class="wb-modal-err">{{ createErrors.email }}</p>
        </div>
        <div>
          <label class="wb-modal-lbl">需求产品</label>
          <DemandProductSelect
            v-model="newCustForm.demandProductIds"
            placeholder="搜索或选择需求产品"
          />
        </div>
        <div>
          <label class="wb-modal-lbl">预估金额 USD（选填）</label>
          <InputNumber
            v-model:value="newCustForm.amount"
            aria-label="预估金额 USD"
            :min="0"
            placeholder="如 15000"
            class="w-full"
          />
        </div>
        <div>
          <label class="wb-modal-lbl">线索来源</label>
          <Select
            v-model:value="newCustForm.source"
            aria-label="线索来源"
            allow-clear
            placeholder="选择线索来源"
            :options="sourceOptions"
            class="w-full"
          />
        </div>
        <div>
          <label class="wb-modal-lbl">表单来源</label>
          <Input
            v-model:value="newCustForm.formSource"
            aria-label="表单来源"
            :maxlength="128"
            placeholder="如：独立站表单 / 广交会 / Facebook 广告"
          />
        </div>
        <div>
          <label class="wb-modal-lbl">创建日期</label>
          <DatePicker
            v-model:value="newCustForm.createDate"
            aria-label="创建日期"
            value-format="YYYY-MM-DD"
            format="YYYY-MM-DD"
            :allow-clear="false"
            class="w-full"
          />
        </div>
        <div>
          <label class="wb-modal-lbl">客户分类（选填）</label>
          <Select
            v-model:value="newCustForm.level"
            aria-label="客户分类"
            allow-clear
            placeholder="A / B / C / D 类客户"
            :options="LEVEL_FILTER_OPTIONS"
            class="w-full"
          />
        </div>
        <div>
          <label class="wb-modal-lbl">客户标签（选填，多选）</label>
          <TagOrNatureSelect
            v-model="newCustForm.tagIds"
            kind="tag"
            :options="tags"
            placeholder="选择或创建客户标签"
            @created="handleTagCreated"
          />
        </div>
        <div>
          <label class="wb-modal-lbl">客户性质（选填，单选）</label>
          <TagOrNatureSelect
            v-model="newCustForm.natureId"
            kind="nature"
            :options="natures"
            placeholder="选择或创建客户性质"
            @created="handleNatureCreated"
          />
        </div>
        <div class="col-span-2">
          <label class="wb-modal-lbl">备注</label>
          <Input.TextArea
            v-model:value="newCustForm.remark"
            aria-label="客户备注"
            :rows="2"
            placeholder="记录客户背景、采购意向、沟通要点等备注…"
          />
        </div>
      </div>
    </Modal>

    <Modal
      v-model:open="transferOpen"
      title="批量转交负责人"
      :width="420"
      centered
      :confirm-loading="transferring"
      ok-text="确认转交"
      cancel-text="取消"
      wrap-class-name="ap-modal-sheet"
      @ok="confirmBatchTransfer"
    >
      <div class="py-2">
        <p class="mb-2 text-[12.5px] text-[#6E6E73]">
          将选中的 {{ selectedIds.length }} 位客户统一移交给：
        </p>
        <Select
          v-model:value="transferTo"
          show-search
          option-filter-prop="label"
          placeholder="选择新的负责人"
          :options="simpleUsers.map((u) => ({ label: u.nickname, value: u.id }))"
          class="w-full"
        />
      </div>
    </Modal>

    <DedupCleanupModal
      v-model:open="dedupCleanupOpen"
      :can-all-scope="isAdminRole"
      @merged="loadPipeline()"
    />

    <Modal
      v-model:open="importOpen"
      title="Excel 批量导入客户"
      :width="500"
      centered
      :confirm-loading="importing"
      ok-text="开始导入"
      cancel-text="取消"
      wrap-class-name="ap-modal-sheet"
      @ok="handleDoImport"
    >
      <div class="flex flex-col gap-3.5 py-2">
        <div class="flex items-center justify-between gap-3 rounded-xl border border-black/[0.06] bg-[#F5F5F7] p-3.5">
          <div class="min-w-0">
            <div class="text-[13px] font-semibold text-[#1D1D1F]">
              ① 下载标准导入模板
            </div>
            <p class="mt-0.5 text-[12px] leading-relaxed text-[#6E6E73]">
              内置 22 个标准字段（含客户标签、客户性质），同时包含需求产品、负责人姓名自动匹配、跟进情况、表单来源与下拉字典。
            </p>
          </div>
          <button
            type="button"
            class="wb-ghost-btn shrink-0"
            @click="handleDownloadTemplate"
          >
            <IconifyIcon icon="lucide:file-spreadsheet" class="size-4 text-[#0071E3]" />
            <span>下载模板</span>
          </button>
        </div>

        <div class="flex flex-col gap-2 rounded-xl border border-black/[0.06] bg-white p-3.5">
          <div class="text-[13px] font-semibold text-[#1D1D1F]">
            ② 上传填写好的 Excel 文件
          </div>
          <Upload
            :file-list="importFileList"
            :before-upload="pickImportFile"
            :max-count="1"
            accept=".xlsx,.xls"
          >
            <button type="button" class="wb-ghost-btn">
              <IconifyIcon icon="lucide:upload" class="size-4" />
              <span>选择 Excel 文件（.xlsx / .xls）</span>
            </button>
          </Upload>
          <div class="mt-1 rounded-lg bg-[#F5F5F7] px-3 py-2 text-[12px] leading-relaxed text-[#48484A]">
            <b class="text-[#1D1D1F]">导入前自动查重：</b>
            按「客户名称 / 联系电话 / 客户邮箱」任一重复即判定为重复客户，<b>禁止导入、不覆盖已有客户资料</b>，其余正常客户继续导入。<br />
            · 名称/邮箱忽略首尾空格与英文大小写；联系电话统一国际区号并去掉空格、括号、连接符后匹配<br />
            · 空白字段不参与查重；查重范围覆盖公司全部客户（含其他业务员名下与公海），同一份文件内也会查重
          </div>
          <div class="rounded-lg border border-[#0071E3]/15 bg-[#F5F9FF] px-3 py-2 text-[12px] leading-relaxed text-[#48484A]">
            <b class="text-[#1D1D1F]">客户标签 / 客户性质说明：</b>
            <div class="mt-1">
              · <b>客户标签：</b>多选，多个标签用逗号或顿号分隔（如 高意向、VIP）；未创建的标签会自动新增，并同步到「询盘分流、标签与公海规则 → 客户标签」。
            </div>
            <div class="mt-0.5">
              · <b>客户性质：</b>单选；未创建的性质会自动新增，并同步到对应「客户性质」选项卡。
            </div>
            <div class="mt-0.5">
              · 两者独立读取/存储/展示，同名互不影响；哪个字段没填就保持为空，列表显示「—」。
            </div>
          </div>
        </div>
      </div>
    </Modal>

    <!-- 导入结果弹窗：成功 / 重复 / 格式错误 + 失败明细（可下载 Excel） -->
    <Modal
      v-model:open="importResultOpen"
      title="客户导入完成"
      :width="720"
      :footer="null"
      wrap-class-name="ap-modal-sheet"
    >
      <div class="wb-import-result">
        <div class="wb-import-result__summary">
          <div class="text-[13px] text-[#3A3A3C]">
            本次共上传 <b>{{ importResult.total }}</b> 条客户数据
          </div>
          <div class="mt-2 flex flex-wrap gap-x-5 gap-y-1 text-[13px]">
            <span class="inline-flex items-center gap-1.5 text-[#248A3D]">
              <i class="wb-dot wb-dot--green" />成功导入：<b>{{ importResult.success }}</b> 条
            </span>
            <span class="inline-flex items-center gap-1.5 text-[#D70015]">
              <i class="wb-dot wb-dot--red" />重复客户：<b>{{ importResult.duplicate }}</b> 条
            </span>
            <span class="inline-flex items-center gap-1.5 text-[#C93400]">
              <i class="wb-dot wb-dot--orange" />格式错误：<b>{{ importResult.formatError }}</b> 条
            </span>
          </div>
        </div>

        <template v-if="importResult.failures.length">
          <div class="mb-2 mt-3 flex flex-wrap items-center justify-between gap-2">
            <span class="text-[13px] font-semibold text-[#1D1D1F]">
              失败明细（{{ importResult.failures.length }} 条）— 重复客户禁止导入、不覆盖已有资料
            </span>
            <button
              type="button"
              class="wb-ghost-btn !h-8"
              :disabled="failureDownloading"
              @click="downloadImportFailures"
            >
              <IconifyIcon icon="lucide:download" class="size-3.5" />
              <span>{{ failureDownloading ? '生成中…' : '下载失败明细 Excel' }}</span>
            </button>
          </div>
          <div class="wb-import-failures" role="table" aria-label="导入失败明细">
            <div class="wb-import-failures__head" role="row">
              <span>Excel 行号</span>
              <span>客户名称</span>
              <span>导入状态</span>
              <span>失败原因</span>
              <span>已有客户</span>
            </div>
            <div
              v-for="f in importResult.failures.slice(0, 200)"
              :key="`${f.rowNo}-${f.name || ''}`"
              class="wb-import-failures__row"
              role="row"
            >
              <span class="tabular-nums text-[#6E6E73]">第{{ f.rowNo }}行</span>
              <span class="truncate font-medium text-[#1D1D1F]" :title="f.name || ''">
                {{ f.name || '—' }}
              </span>
              <span class="text-[#D70015]">{{ f.status || '导入失败' }}</span>
              <span class="text-[#3A3A3C]">{{ f.reason }}</span>
              <span class="min-w-0">
                <template v-if="f.existingCustomerId">
                  <button
                    type="button"
                    class="wb-link-btn"
                    :title="`查看客户「${f.existingCustomerName || f.name || ''}」`"
                    @click="openFailureCustomer(f)"
                  >
                    {{ f.existingCustomerName || '查看客户' }}
                    <template v-if="f.existingOwnerName">
                      （{{ f.existingOwnerName }}）
                    </template>
                  </button>
                </template>
                <span v-else class="text-[#86868B]">—</span>
              </span>
            </div>
            <div
              v-if="importResult.failures.length > 200"
              class="px-2 pt-1.5 text-[12px] text-[#86868B]"
            >
              共 {{ importResult.failures.length }} 条失败明细，列表仅显示前 200 条；完整明细请点上方「下载失败明细 Excel」。
            </div>
          </div>
        </template>
        <div v-else class="mt-4 rounded-lg bg-[#EAF9EE] px-3 py-2 text-[12.5px] text-[#1E7E34]">
          全部数据导入成功，没有重复或格式错误。
        </div>

        <div class="mt-4 flex justify-end">
          <button
            type="button"
            class="wb-import-result__done"
            @click="importResultOpen = false"
          >
            完成
          </button>
        </div>
      </div>
    </Modal>

    <!-- 列设置弹窗：拖拽/勾选调整字段顺序与显隐 -->
    <Modal
      v-model:open="colModalOpen"
      title="自定义列表字段"
      :width="480"
      wrap-class-name="ap-modal-sheet"
      :footer="null"
    >
      <div class="wb-colset">
        <div class="wb-colset__tip">
          拖动左侧手柄或用上下箭头调整顺序；勾选控制显示 / 隐藏。「客户 / 公司」与「快捷操作」为固定列，不可移动或隐藏。
          保存后立即生效，并绑定到当前账号。
        </div>
        <div class="wb-colset__list">
          <div
            v-for="(col, idx) in draftColumnRows"
            :key="col.key"
            class="wb-colset__row"
            :class="{
              'is-locked': col.locked,
              'is-dragging': colDragKey === col.key,
              'is-hidden': colDraft.hidden.includes(col.key),
            }"
            :draggable="!col.locked"
            @dragstart="onColDragStart($event, col.key)"
            @dragover="onColDragOver($event, col.key)"
            @drop="onColDrop($event, col.key)"
            @dragend="colDragKey = undefined"
          >
            <span class="wb-colset__handle" :title="col.locked ? '固定列' : '拖动调整顺序'">
              <IconifyIcon
                :icon="col.locked ? 'lucide:lock' : 'lucide:grip-vertical'"
                class="size-3.5"
                :class="col.locked ? 'text-[#C93400]' : 'text-[#86868B]'"
              />
            </span>
            <Checkbox
              :checked="!colDraft.hidden.includes(col.key)"
              :disabled="Boolean(col.locked)"
              :aria-label="`显示 ${col.title}`"
              @change="toggleDraftColumn(col.key)"
            />
            <span class="wb-colset__title">{{ col.title }}</span>
            <span class="wb-colset__width tabular-nums">{{ colDraft.widths[col.key] }}px</span>
            <template v-if="!col.locked">
              <button
                type="button"
                class="wb-colset__arrow"
                title="上移"
                aria-label="上移"
                :disabled="idx <= 1"
                @click="shiftDraftColumn(col.key, -1)"
              >
                <IconifyIcon icon="lucide:chevron-up" class="size-3.5" />
              </button>
              <button
                type="button"
                class="wb-colset__arrow"
                title="下移"
                aria-label="下移"
                :disabled="idx >= draftColumnRows.length - 2"
                @click="shiftDraftColumn(col.key, 1)"
              >
                <IconifyIcon icon="lucide:chevron-down" class="size-3.5" />
              </button>
            </template>
            <span v-else class="wb-colset__locked">固定</span>
          </div>
        </div>
        <div class="wb-colset__foot">
          <button type="button" class="wb-colset__restore" @click="resetDraftColumns">
            恢复默认
          </button>
          <div class="flex items-center gap-2">
            <button type="button" class="wb-colset__cancel" @click="colModalOpen = false">
              取消
            </button>
            <button type="button" class="wb-colset__save" @click="saveDraftColumns">
              保存
            </button>
          </div>
        </div>
      </div>
    </Modal>
  </div>
</template>

<style scoped>
.wb-page {
  display: flex;
  flex-direction: column;
  gap: 12px;
  height: 100%;
  padding: 16px 20px 20px;
  overflow: auto;
  background: #f5f5f7;
}

.wb-top {
  display: flex;
  flex-shrink: 0;
  flex-wrap: wrap;
  gap: 10px;
  align-items: center;
  justify-content: space-between;
}

.wb-kanban-empty {
  display: flex;
  flex-direction: column;
  gap: 10px;
  align-items: center;
  justify-content: center;
  padding: 64px 16px;
}

.wb-board-cell {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
}

.wb-board-amount {
  white-space: nowrap;
}

/* 来信原文等长文本最多 2 行，行高不再被撑到 176px */
.wb-board-text {
  display: -webkit-box;
  overflow: hidden;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 2;
  overflow-wrap: anywhere;
}

.wb-main-tabs {
  display: inline-flex;
  /* 375px 下三个标签放不下：允许横向滚动，文字不能竖着断行 */
  max-width: 100%;
  padding: 3.5px;
  overflow-x: auto;
  scrollbar-width: none;
  -webkit-overflow-scrolling: touch;
  background: rgb(255 255 255 / 82%);
  backdrop-filter: blur(18px);
  border: 0.5px solid rgb(60 60 67 / 10%);
  border-radius: 12px;
  box-shadow: 0 1px 2px rgb(0 0 0 / 4%);
}

.wb-main-tabs::-webkit-scrollbar {
  display: none;
}

.wb-main-tab {
  display: inline-flex;
  flex: 0 0 auto;
  gap: 6px;
  align-items: center;
  white-space: nowrap;
  height: 32px;
  padding: 0 15px;
  font-size: 13px;
  font-weight: 600;
  color: #6e6e73;
  cursor: pointer;
  background: transparent;
  border: none;
  border-radius: 9px;
  transition: all 0.16s ease;
}

.wb-main-tab:hover {
  color: #1d1d1f;
}

.wb-main-tab.on {
  color: #1d1d1f;
  background: #fff;
  box-shadow:
    0 1px 4px rgb(0 0 0 / 8%),
    0 0 0 0.5px rgb(0 0 0 / 4%);
}

.wb-pipeline-sum {
  display: inline-flex;
  gap: 6px;
  align-items: center;
  padding: 4px 12px;
  font-size: 12px;
  color: #6e6e73;
  background: rgb(255 255 255 / 80%);
  border: 0.5px solid rgb(60 60 67 / 10%);
  border-radius: 999px;
}

.wb-pipeline-sum strong {
  font-weight: 800;
  color: #0071e3;
  font-variant-numeric: tabular-nums;
}

.wb-triage-pill {
  display: inline-flex;
  gap: 6px;
  align-items: center;
  height: 34px;
  padding: 0 13px;
  font-size: 12.5px;
  font-weight: 600;
  color: #3a3a3c;
  cursor: pointer;
  background: #fff;
  border: 0.5px solid rgb(60 60 67 / 14%);
  border-radius: 999px;
  transition: all 0.16s ease;
}

.wb-triage-pill:hover {
  border-color: rgb(0 113 227 / 32%);
}

.wb-triage-pill.active {
  color: #9a4400;
  background: #fff7eb;
  border-color: rgb(255 149 0 / 40%);
}

.wb-pulse-dot {
  width: 7px;
  height: 7px;
  background: #ff9500;
  border-radius: 999px;
  box-shadow: 0 0 0 3px rgb(255 149 0 / 22%);
}

.wb-triage-count {
  padding: 0 6px;
  font-size: 11px;
  font-weight: 700;
  background: rgb(0 0 0 / 6%);
  border-radius: 999px;
  font-variant-numeric: tabular-nums;
}

.wb-icon-pill {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 34px;
  height: 34px;
  color: #3a3a3c;
  cursor: pointer;
  background: #fff;
  border: 0.5px solid rgb(60 60 67 / 14%);
  border-radius: 10px;
  transition: all 0.15s ease;
}

.wb-icon-pill:hover {
  background: #f2f2f7;
}

.wb-ghost-btn {
  display: inline-flex;
  gap: 5px;
  align-items: center;
  height: 34px;
  padding: 0 12px;
  font-size: 12.5px;
  font-weight: 600;
  color: #3a3a3c;
  cursor: pointer;
  background: #fff;
  border: 0.5px solid rgb(60 60 67 / 14%);
  border-radius: 10px;
  transition: all 0.15s ease;
}

.wb-ghost-btn:hover {
  background: #f2f2f7;
}

.wb-primary-btn {
  display: inline-flex;
  gap: 5px;
  align-items: center;
  height: 34px;
  padding: 0 14px;
  font-size: 12.5px;
  font-weight: 600;
  color: #fff;
  cursor: pointer;
  background: #0071e3;
  border: none;
  border-radius: 10px;
  box-shadow: 0 2px 6px rgb(0 113 227 / 24%);
  transition: all 0.15s ease;
}

.wb-primary-btn:hover {
  background: #0077ed;
}

/* 阶段筛选条：单行紧凑横排（窄屏支持平滑横滑，避免 2 行挤压下方客户列表） */
.wb-funnel {
  display: grid;
  flex: none;
  flex-shrink: 0;
  grid-template-columns: repeat(9, minmax(104px, 1fr));
  gap: 7px;
  overflow-x: auto;
  scrollbar-width: none;
  padding-bottom: 2px;
}

.wb-funnel::-webkit-scrollbar {
  display: none;
}

.wb-stage-pill {
  position: relative;
  display: flex;
  flex-direction: column;
  justify-content: center;
  gap: 2px;
  min-height: 44px;
  padding: 7px 11px;
  overflow: hidden;
  text-align: left;
  cursor: pointer;
  background: rgb(255 255 255 / 94%);
  border: 1px solid rgb(60 60 67 / 8%);
  border-radius: 12px;
  box-shadow: 0 1px 2px rgb(0 0 0 / 3%);
  transition: all 0.16s ease;
}

.wb-stage-bar {
  position: absolute;
  top: 0;
  right: 0;
  left: 0;
  height: 2.5px;
  opacity: 0.72;
}

.wb-stage-pill.on .wb-stage-bar {
  height: 3px;
  opacity: 1;
}

.wb-stage-pill:hover {
  background: #fff;
  box-shadow: 0 4px 12px rgb(0 0 0 / 6%);
  transform: translateY(-1px);
}

.wb-stage-pill.on {
  background: #eef5ff;
  border-color: #0071e3;
}

.wb-stage-pill--archived.on {
  background: #ebebf0;
  border-color: #6e6e73;
}

.wb-stage-name {
  overflow: hidden;
  text-overflow: ellipsis;
  font-size: 12.5px;
  font-weight: 700;
  color: #1d1d1f;
  white-space: nowrap;
}

.wb-stage-num {
  font-size: 14px;
  font-weight: 800;
  color: #1d1d1f;
  font-variant-numeric: tabular-nums;
}

.wb-stage-usd {
  overflow: hidden;
  text-overflow: ellipsis;
  font-size: 11px;
  color: #0071e3;
  white-space: nowrap;
  font-variant-numeric: tabular-nums;
}

/* 筛选条：统一收进一张轻透白底工具条，视觉更有秩序 */
.wb-filter-bar {
  display: flex;
  flex-shrink: 0;
  flex-wrap: wrap;
  gap: 8px;
  align-items: center;
  padding: 7px 10px;
  background: rgb(255 255 255 / 88%);
  backdrop-filter: blur(14px);
  border: 0.5px solid rgb(60 60 67 / 9%);
  border-radius: 13px;
  box-shadow: 0 1px 3px rgb(0 0 0 / 3%);
}

.wb-scope-seg {
  display: inline-flex;
  gap: 2px;
  padding: 3px;
  background: rgb(118 118 128 / 11%);
  border-radius: 9px;
}

.wb-scope-btn {
  display: inline-flex;
  gap: 4px;
  align-items: center;
  height: 26px;
  padding: 0 10px;
  font-size: 12px;
  font-weight: 600;
  color: #6e6e73;
  cursor: pointer;
  background: transparent;
  border: none;
  border-radius: 7px;
  transition: all 0.15s ease;
}

.wb-scope-btn.on {
  color: #1d1d1f;
  background: #fff;
  box-shadow: 0 1px 2px rgb(0 0 0 / 8%);
}

.wb-view-seg {
  display: inline-flex;
  gap: 2px;
  padding: 3px;
  background: #fff;
  border: 0.5px solid rgb(60 60 67 / 14%);
  border-radius: 10px;
  box-shadow: 0 1px 2px rgb(0 0 0 / 4%);
}

.wb-view-btn {
  display: inline-flex;
  gap: 5px;
  align-items: center;
  height: 26px;
  padding: 0 11px;
  font-size: 12px;
  font-weight: 600;
  color: #6e6e73;
  cursor: pointer;
  background: transparent;
  border: none;
  border-radius: 7px;
  transition: all 0.15s ease;
}

.wb-view-btn:hover:not(:disabled) {
  color: #1d1d1f;
}

.wb-view-btn.on {
  color: #0071e3;
  background: #e8f2ff;
}

.wb-view-btn:disabled {
  cursor: not-allowed;
  opacity: 0.4;
}

.wb-chip {
  display: inline-flex;
  gap: 5px;
  align-items: center;
  height: 30px;
  padding: 0 12px;
  font-size: 12px;
  font-weight: 600;
  color: #48484a;
  cursor: pointer;
  background: #fff;
  border: 0.5px solid rgb(60 60 67 / 12%);
  border-radius: 999px;
  transition: all 0.15s ease;
}

.wb-chip:hover {
  border-color: rgb(0 113 227 / 35%);
}

.wb-chip--red {
  color: #d70015;
  background: #ffeceb;
  border-color: rgb(255 59 48 / 35%);
}

.wb-chip--amber {
  color: #9a4400;
  background: #fff4e0;
  border-color: rgb(255 149 0 / 40%);
}

/* 看板视图 */
.wb-kanban-spin {
  flex: 1;
  min-height: 0;
}

.wb-kanban {
  display: grid;
  grid-template-columns: repeat(6, minmax(240px, 1fr));
  gap: 10px;
  align-items: stretch;
  min-height: 520px;
  padding-bottom: 8px;
  overflow-x: auto;
}

/* 选中具体阶段时只展示该阶段列，单列占满整行 */
.wb-kanban--single {
  grid-template-columns: minmax(0, 1fr);
}

.wb-col {
  display: flex;
  flex-direction: column;
  min-height: 500px;
  padding: 10px;
  background: rgb(238 240 245 / 72%);
  border: 0.5px solid rgb(60 60 67 / 8%);
  border-radius: 15px;
  transition:
    background-color 0.2s cubic-bezier(0.16, 1, 0.3, 1),
    border-color 0.2s cubic-bezier(0.16, 1, 0.3, 1),
    opacity 0.22s cubic-bezier(0.16, 1, 0.3, 1),
    box-shadow 0.2s cubic-bezier(0.16, 1, 0.3, 1);
}

.wb-col--drop {
  background: #e8f2ff;
  border-color: #0071e3;
  box-shadow: inset 0 0 0 1px #0071e3;
  animation: wbColDropPulse 1.4s cubic-bezier(0.16, 1, 0.3, 1) infinite;
}

.wb-col--dim {
  opacity: 0.42;
}

.wb-col-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 2px 4px 8px;
}

.wb-col-dot {
  width: 8px;
  height: 8px;
  border-radius: 999px;
}

.wb-col-count {
  padding: 0 6px;
  font-size: 11px;
  font-weight: 700;
  color: #6e6e73;
  background: rgb(255 255 255 / 84%);
  border-radius: 999px;
  font-variant-numeric: tabular-nums;
}

.wb-col-body {
  display: flex;
  flex: 1;
  flex-direction: column;
  gap: 8px;
  min-height: 0;
  padding-right: 2px;
  overflow-y: auto;
}

.wb-col-empty {
  display: flex;
  align-items: center;
  justify-content: center;
  height: 84px;
  font-size: 11.5px;
  color: #aeaeb2;
  border: 1px dashed rgb(60 60 67 / 14%);
  border-radius: 12px;
}

.wb-card {
  padding: 11px 12px;
  cursor: pointer;
  background: #fff;
  border: 0.5px solid rgb(60 60 67 / 9%);
  border-radius: 14px;
  box-shadow: 0 1px 3px rgb(0 0 0 / 4%);
  transition:
    transform 0.26s cubic-bezier(0.16, 1, 0.3, 1),
    box-shadow 0.26s cubic-bezier(0.16, 1, 0.3, 1),
    border-color 0.2s ease;
}

.wb-card:hover,
.wb-card:focus-within {
  border-color: rgb(0 113 227 / 32%);
  box-shadow: 0 8px 22px rgb(0 0 0 / 7%);
}

.wb-card--urgent {
  border-left: 3px solid #ff3b30;
}

.wb-card--dragging {
  opacity: 0.55;
  transform: rotate(-1.5deg) scale(1.02);
  box-shadow: 0 12px 28px rgb(0 0 0 / 12%);
}

.wb-card--arrived {
  animation: wbCardArrive 0.72s cubic-bezier(0.16, 1, 0.3, 1);
}

.wb-card-avatar {
  display: inline-flex;
  flex-shrink: 0;
  align-items: center;
  justify-content: center;
  width: 32px;
  height: 32px;
  font-size: 13px;
  font-weight: 700;
  color: #fff;
  border-radius: 9px;
}

.wb-star {
  display: inline-flex;
  flex-shrink: 0;
  align-items: center;
  justify-content: center;
  width: 24px;
  height: 24px;
  color: #d1d1d6;
  cursor: pointer;
  background: transparent;
  border: none;
  border-radius: 6px;
}

.wb-star.on,
.wb-star:hover {
  color: #ff9500;
}

.wb-mini-tag {
  display: inline-flex;
  gap: 3px;
  align-items: center;
  padding: 1px 6px;
  font-size: 10.5px;
  color: #48484a;
  background: #f2f2f7;
  border-radius: 5px;
}

.wb-mini-tag--awake {
  font-weight: 600;
  color: #1e7e34;
  background: #eaf9ee;
}

.wb-mini-tag--owner {
  font-weight: 600;
  color: #5856d6;
  background: #ededfc;
}

.wb-mini-tag--blue {
  font-weight: 600;
  color: #0071e3;
  background: #e8f2ff;
}

.wb-mini-tag--warn {
  font-weight: 600;
  color: #c93400;
  background: #fff2ed;
}

.wb-mini-tag--level {
  font-weight: 600;
  color: #b25e00;
  background: #fff4e0;
}

.wb-card-deal {
  display: flex;
  gap: 6px;
  align-items: center;
  padding: 5px 8px;
  margin-top: 7px;
  font-size: 11.5px;
  background: #f8f9fb;
  border-radius: 8px;
}

/* 直观的跟进提醒胶囊按钮 */
.wb-remind-btn {
  display: inline-flex;
  flex-shrink: 0;
  gap: 4px;
  align-items: center;
  height: 24px;
  padding: 0 8px;
  font-size: 11px;
  font-weight: 600;
  white-space: nowrap;
  cursor: pointer;
  border: none;
  border-radius: 6px;
  transition: all 0.15s ease;
}

.wb-remind-btn--empty {
  font-weight: 500;
  color: #3a3a3c;
  background: #fff;
  border: 0.5px solid rgb(60 60 67 / 18%);
}

.wb-remind-btn--empty:hover {
  color: #0071e3;
  background: #e8f2ff;
}

.wb-remind-btn--red {
  color: #d70015;
  background: #ffeceb;
}

.wb-remind-btn--amber {
  color: #9a4400;
  background: #fff4e0;
}

.wb-remind-btn--blue {
  color: #0071e3;
  background: #e8f2ff;
}

.wb-remind-btn--gray {
  color: #6e6e73;
  background: #f2f2f7;
}

.wb-quick-day {
  height: 26px;
  font-size: 11.5px;
  font-weight: 600;
  color: #3a3a3c;
  cursor: pointer;
  background: #f2f2f7;
  border: none;
  border-radius: 6px;
  transition: all 0.14s ease;
}

.wb-quick-day:hover:not(:disabled) {
  color: #0071e3;
  background: #e8f2ff;
}

.wb-text-link {
  padding: 2px 6px;
  font-size: 11px;
  font-weight: 600;
  color: #6e6e73;
  cursor: pointer;
  background: transparent;
  border: none;
  border-radius: 5px;
}

.wb-text-link:hover {
  color: #0071e3;
  background: #eef5ff;
}

/* 列表视图与批量栏 */
.wb-table-wrap {
  flex-shrink: 0;
  overflow: hidden;
  background: #fff;
  border: 0.5px solid rgb(60 60 67 / 10%);
  border-radius: 16px;
  box-shadow: 0 1px 3px rgb(0 0 0 / 4%);
}

.wb-batch-bar {
  display: flex;
  gap: 10px;
  align-items: center;
  padding: 10px 16px;
  background: #f0f7ff;
  border-bottom: 0.5px solid rgb(0 113 227 / 18%);
}

/* 设置抽屉 */
.wb-set-drawer {
  display: flex;
  flex-direction: column;
  height: calc(100vh - 0px);
  margin: -24px;
  background: #f5f5f7;
}

.wb-set-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 18px 22px 14px;
  background: rgb(255 255 255 / 90%);
  backdrop-filter: blur(20px);
  border-bottom: 0.5px solid rgb(60 60 67 / 12%);
}

.wb-set-orb {
  display: grid;
  place-items: center;
  width: 34px;
  height: 34px;
  color: #fff;
  background: linear-gradient(180deg, #3395ff 0%, #0071e3 100%);
  border-radius: 10px;
}

.wb-set-close {
  display: grid;
  place-items: center;
  width: 28px;
  height: 28px;
  color: #6e6e73;
  cursor: pointer;
  background: rgb(118 118 128 / 10%);
  border: none;
  border-radius: 8px;
}

.wb-set-close:hover {
  color: #1d1d1f;
  background: rgb(118 118 128 / 18%);
}

.wb-set-body {
  flex: 1;
  min-height: 0;
  padding: 16px 20px 28px;
  overflow-y: auto;
}

/* 零客户引导卡 */
.wb-onboarding {
  padding: 22px 24px;
  background: #fff;
  border: 0.5px solid rgb(60 60 67 / 10%);
  border-radius: 18px;
}

.wb-ob-head {
  display: flex;
  gap: 12px;
  align-items: center;
}

.wb-ob-icon {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 40px;
  height: 40px;
  color: #fff;
  background: linear-gradient(180deg, #3395ff 0%, #0071e3 100%);
  border-radius: 12px;
}

.wb-ob-step {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding: 14px 16px;
  background: #f8f8fa;
  border-radius: 14px;
}

.wb-ob-step b {
  font-size: 13.5px;
  color: #1d1d1f;
}

.wb-ob-step p {
  margin: 0 0 8px;
  font-size: 12px;
  line-height: 1.55;
  color: #6e6e73;
}

.wb-modal-lbl {
  display: block;
  margin-bottom: 4px;
  font-size: 12px;
  font-weight: 600;
  color: #3a3a3c;
}

.wb-modal-lbl span {
  color: #ff3b30;
}

.wb-modal-hint {
  margin: 0 0 10px;
  font-size: 11.5px;
  line-height: 1.5;
  color: #6e6e73;
}

.wb-modal-hint span {
  color: #ff3b30;
}

.wb-modal-err {
  margin: 4px 0 0;
  font-size: 11.5px;
  line-height: 1.4;
  color: #d70015;
}

/* 方案一：今日 3 步行动导览条 */
.wb-guide-strip {
  position: relative;
  display: flex;
  flex-shrink: 0;
  gap: 8px;
  align-items: stretch;
  padding: 10px 12px;
  background: linear-gradient(180deg, #ffffff 0%, #f8faff 100%);
  border: 0.5px solid rgb(0 113 227 / 14%);
  border-radius: 16px;
  box-shadow: 0 2px 10px rgb(0 113 227 / 4%);
}

.wb-guide-cards {
  display: grid;
  flex: 1;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 8px;
}

@media (max-width: 1024px) {
  .wb-guide-cards {
    grid-template-columns: 1fr;
  }
}

.wb-guide-card {
  display: flex;
  gap: 10px;
  align-items: center;
  padding: 9px 11px;
  cursor: pointer;
  background: #fff;
  border: 0.5px solid rgb(60 60 67 / 10%);
  border-radius: 12px;
  transition: all 0.16s ease;
}

.wb-guide-card:hover {
  border-color: rgb(0 113 227 / 35%);
  box-shadow: 0 4px 12px rgb(0 113 227 / 8%);
  transform: translateY(-1px);
}

.wb-guide-card.is-highlight {
  background: #fffdf9;
  border-color: rgb(255 149 0 / 30%);
}

.wb-guide-num {
  display: inline-flex;
  flex-shrink: 0;
  align-items: center;
  justify-content: center;
  width: 24px;
  height: 24px;
  font-size: 12px;
  font-weight: 700;
  color: #fff;
  background: #ff9500;
  border-radius: 8px;
}

.wb-guide-num--red {
  background: #ff3b30;
}

.wb-guide-num--green {
  background: #0071e3;
}

.wb-guide-title {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  align-items: center;
  font-size: 12.5px;
  font-weight: 700;
  color: #1d1d1f;
}

.wb-guide-desc {
  margin-top: 2px;
  font-size: 11px;
  line-height: 1.4;
  color: #6e6e73;
}

.wb-guide-badge {
  padding: 0 6px;
  font-size: 10.5px;
  font-weight: 700;
  border-radius: 999px;
}

.wb-guide-badge--orange {
  color: #b25000;
  background: #fff1d6;
}

.wb-guide-badge--red {
  color: #d70015;
  background: #ffeceb;
}

.wb-guide-badge--blue {
  color: #0071e3;
  background: #e8f2ff;
}

.wb-guide-badge--ok {
  color: #1f7a34;
  background: #e6f7eb;
}

.wb-guide-close {
  display: inline-flex;
  flex-shrink: 0;
  align-items: center;
  justify-content: center;
  align-self: flex-start;
  width: 24px;
  height: 24px;
  color: #86868b;
  cursor: pointer;
  background: transparent;
  border: none;
  border-radius: 6px;
}

.wb-guide-close:hover {
  color: #1d1d1f;
  background: rgb(60 60 67 / 8%);
}

.wb-chip--blue {
  color: #0071e3;
  background: #e8f2ff;
  border-color: rgb(0 113 227 / 25%);
}

/* 方案二：卡片与表格行内实用快捷按钮（桌面端悬浮/聚焦渐显，减少看板卡片的常驻按钮噪音） */
.wb-card-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 5px;
  align-items: center;
  margin-top: 8px;
  opacity: 0;
  transition: opacity 0.14s cubic-bezier(0.16, 1, 0.3, 1);
}

.wb-card:hover .wb-card-actions,
.wb-card:focus-within .wb-card-actions {
  opacity: 1;
  transition-delay: 50ms;
}

@media (hover: none) {
  .wb-card-actions {
    opacity: 1;
  }
}

.wb-card-act {
  display: inline-flex;
  gap: 3px;
  align-items: center;
  height: 24px;
  padding: 0 8px;
  font-size: 11px;
  font-weight: 600;
  color: #1d1d1f;
  white-space: nowrap;
  cursor: pointer;
  background: #f2f2f7;
  border: none;
  border-radius: 7px;
  transition:
    color 0.14s ease,
    background-color 0.14s ease,
    transform 0.12s cubic-bezier(0.16, 1, 0.3, 1);
}

.wb-card-act:hover {
  color: #0071e3;
  background: #e8f2ff;
}

.wb-card-act--ai {
  color: #6d28d9;
  background: #f3eefe;
}

.wb-card-act--ai:hover {
  color: #5b21b6;
  background: #e8defe;
}

.wb-card-act--next {
  margin-left: auto;
  color: #0071e3;
  background: #eef6ff;
}

.wb-card-act--next:hover {
  color: #fff;
  background: #0071e3;
}

/* 阶段比例迷你进度条 & 苹果精修动效 + 无障碍焦点环 */
.wb-stage-meter {
  height: 3px;
  margin-top: 3px;
  overflow: hidden;
  background: rgb(60 60 67 / 8%);
  border-radius: 999px;
}

.wb-stage-meter i {
  display: block;
  height: 100%;
  border-radius: 999px;
  transition: width 0.42s cubic-bezier(0.32, 0.72, 0, 1);
}

.wb-page ::selection {
  color: #1d1d1f;
  background: rgb(0 113 227 / 16%);
}

.wb-kanban::-webkit-scrollbar,
.wb-col-body::-webkit-scrollbar {
  width: 6px;
  height: 6px;
}

.wb-kanban::-webkit-scrollbar-track,
.wb-col-body::-webkit-scrollbar-track {
  background: transparent;
}

.wb-kanban::-webkit-scrollbar-thumb,
.wb-col-body::-webkit-scrollbar-thumb {
  background: rgb(60 60 67 / 18%);
  border-radius: 999px;
}

.wb-kanban::-webkit-scrollbar-thumb:hover,
.wb-col-body::-webkit-scrollbar-thumb:hover {
  background: rgb(60 60 67 / 32%);
}

.wb-kanban,
.wb-table-wrap {
  animation: wbFadeIn 0.2s cubic-bezier(0.16, 1, 0.3, 1);
}

.wb-primary-btn:active,
.wb-ghost-btn:active,
.wb-chip:active,
.wb-card-act:active,
.wb-triage-pill:active,
.wb-icon-pill:active {
  transform: scale(0.97);
}

.wb-page button:focus-visible,
.wb-card:focus-visible {
  outline: 2px solid #0071e3;
  outline-offset: 2px;
}

.wb-star.on {
  animation: wbStarPop 0.32s cubic-bezier(0.16, 1, 0.3, 1);
}

@keyframes wbStarPop {
  0% { transform: scale(1); }
  45% { transform: scale(1.35) rotate(-10deg); }
  100% { transform: scale(1); }
}

@keyframes wbFadeIn {
  from {
    opacity: 0;
    transform: translateY(4px);
  }
  to {
    opacity: 1;
    transform: translateY(0);
  }
}

@keyframes wbCardArrive {
  0% {
    box-shadow: 0 0 0 0 rgb(0 113 227 / 38%);
    border-color: #0071e3;
  }
  55% {
    box-shadow: 0 0 0 6px rgb(0 113 227 / 14%);
    border-color: rgb(0 113 227 / 65%);
  }
  100% {
    box-shadow: 0 1px 3px rgb(0 0 0 / 4%);
    border-color: rgb(60 60 67 / 9%);
  }
}

@keyframes wbColDropPulse {
  0%,
  100% {
    background: #e8f2ff;
  }
  50% {
    background: #dcebff;
  }
}

.wb-pipeline-sum,
.wb-scope-btn,
.wb-view-btn,
.wb-col-count,
.wb-remind-btn--gray,
.wb-text-link,
.wb-ob-step p,
.wb-modal-hint,
.wb-guide-desc {
  color: #636366;
}

@media (prefers-reduced-motion: reduce) {
  .wb-kanban,
  .wb-table-wrap,
  .wb-card--arrived,
  .wb-col--drop,
  .wb-star.on {
    animation: none;
  }

  .wb-card,
  .wb-stage-pill,
  .wb-guide-card,
  .wb-primary-btn,
  .wb-ghost-btn,
  .wb-chip,
  .wb-card-act {
    transition:
      opacity 0.12s ease,
      color 0.12s ease,
      background-color 0.12s ease,
      border-color 0.12s ease;
  }

  .wb-card--dragging,
  .wb-stage-pill:hover,
  .wb-guide-card:hover,
  .wb-primary-btn:active,
  .wb-ghost-btn:active,
  .wb-chip:active,
  .wb-card-act:active {
    transform: none;
  }
}

/* CRM-04：窄屏阶段胶囊不再挤成"只露半截"，改为换行铺满 */
@media (width <= 1250px) {
  .wb-funnel {
    grid-template-columns: repeat(4, minmax(0, 1fr));
    overflow: visible;
  }
}

@media (width <= 700px) {
  .wb-funnel {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }

  .wb-stage-name {
    font-size: 12px;
  }
}

/* ===== 客户列表：备注 / 跟进小记单元格 ===== */
.wb-clamp2 {
  display: -webkit-box;
  overflow: hidden;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  word-break: break-word;
}

.wb-cell-remark {
  min-width: 0;
  font-size: 12px;
}

.wb-remark-view {
  position: relative;
  display: block;
  width: 100%;
  padding: 0 18px 0 0;
  font-size: 12px;
  line-height: 1.55;
  color: #3a3a3c;
  text-align: left;
  cursor: pointer;
  background: transparent;
  border: 0;
}

.wb-remark-view:hover {
  color: #1d1d1f;
}

.wb-remark-edit-icon {
  position: absolute;
  top: 2px;
  right: 0;
  color: #86868b;
  opacity: 0;
  transition: opacity 0.15s;
}

.wb-remark-view:hover .wb-remark-edit-icon {
  opacity: 1;
}

.wb-remark-input {
  font-size: 12px;
}

.wb-remark-btn {
  padding: 2px 9px;
  font-size: 11.5px;
  color: #3a3a3c;
  cursor: pointer;
  background: #fff;
  border: 0.5px solid rgb(0 0 0 / 12%);
  border-radius: 999px;
}

.wb-remark-btn.is-primary {
  color: #fff;
  background: #0071e3;
  border-color: #0071e3;
}

.wb-remark-btn:disabled {
  cursor: not-allowed;
  opacity: 0.55;
}

.wb-cell-followup {
  display: flex;
  flex-direction: column;
  gap: 3px;
  width: 100%;
  min-width: 0;
  padding: 0;
  font-size: 12px;
  line-height: 1.5;
  color: #3a3a3c;
  text-align: left;
  cursor: pointer;
  background: transparent;
  border: 0;
}

.wb-cell-followup:hover {
  color: #0071e3;
}

.wb-followup-meta {
  overflow: hidden;
  font-size: 11px;
  color: #86868b;
  text-overflow: ellipsis;
  white-space: nowrap;
}

/* ===== 表头：拖拽排序 + 列宽手柄 ===== */
.wb-th {
  position: relative;
  display: flex;
  gap: 6px;
  align-items: center;
  width: 100%;
  cursor: grab;
  user-select: none;
}

.wb-th.is-locked {
  cursor: default;
}

.wb-th.is-dragging {
  opacity: 0.4;
}

.wb-th__title {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.wb-th__resize {
  position: absolute;
  top: -6px;
  right: -10px;
  bottom: -6px;
  z-index: 2;
  width: 10px;
  cursor: col-resize;
}

.wb-th__resize::after {
  position: absolute;
  top: 25%;
  right: 4px;
  bottom: 25%;
  width: 1px;
  content: '';
  background: transparent;
  transition: background 0.15s;
}

.wb-th:hover .wb-th__resize::after,
.wb-th__resize:hover::after {
  background: #c7c7cc;
}

/* ===== 导入结果弹窗 ===== */
.wb-import-result {
  font-size: 13px;
}

.wb-import-result__summary {
  padding: 12px 14px;
  background: #f5f5f7;
  border-radius: 12px;
}

.wb-dot {
  display: inline-block;
  width: 9px;
  height: 9px;
  border-radius: 50%;
}

.wb-dot--green {
  background: #28cd41;
}

.wb-dot--red {
  background: #ff3b30;
}

.wb-dot--orange {
  background: #ff9500;
}

.wb-import-failures {
  max-height: 320px;
  overflow: auto;
  font-size: 12px;
  border: 0.5px solid rgb(0 0 0 / 8%);
  border-radius: 10px;
}

.wb-import-failures__head,
.wb-import-failures__row {
  display: grid;
  grid-template-columns: 76px 120px 66px minmax(140px, 1fr) 130px;
  gap: 8px;
  align-items: center;
  padding: 7px 10px;
}

.wb-import-failures__head {
  position: sticky;
  top: 0;
  z-index: 1;
  font-weight: 600;
  color: #6e6e73;
  background: #f5f5f7;
}

.wb-import-failures__row + .wb-import-failures__row {
  border-top: 0.5px solid rgb(0 0 0 / 6%);
}

.wb-link-btn {
  padding: 0;
  font-size: 12px;
  color: #0071e3;
  cursor: pointer;
  background: transparent;
  border: 0;
}

.wb-link-btn:hover {
  text-decoration: underline;
}

.wb-import-result__done {
  padding: 7px 20px;
  font-size: 13px;
  font-weight: 600;
  color: #fff;
  cursor: pointer;
  background: #0071e3;
  border: 0;
  border-radius: 999px;
}

/* ===== 列设置弹窗 ===== */
.wb-colset__tip {
  padding: 9px 11px;
  font-size: 12px;
  line-height: 1.6;
  color: #48484a;
  background: #f5f5f7;
  border-radius: 10px;
}

.wb-colset__list {
  max-height: 380px;
  margin-top: 10px;
  overflow: auto;
  border: 0.5px solid rgb(0 0 0 / 8%);
  border-radius: 10px;
}

.wb-colset__row {
  display: flex;
  gap: 8px;
  align-items: center;
  padding: 9px 10px;
  font-size: 13px;
  cursor: grab;
  background: #fff;
  border-bottom: 0.5px solid rgb(0 0 0 / 6%);
}

.wb-colset__row:last-child {
  border-bottom: 0;
}

.wb-colset__row.is-locked {
  cursor: default;
  background: #fafafa;
}

.wb-colset__row.is-dragging {
  opacity: 0.45;
}

.wb-colset__row.is-hidden .wb-colset__title {
  color: #86868b;
}

.wb-colset__handle {
  display: inline-flex;
  flex: none;
  align-items: center;
  justify-content: center;
  width: 18px;
}

.wb-colset__title {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  font-weight: 500;
  color: #1d1d1f;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.wb-colset__width {
  flex: none;
  font-size: 11px;
  color: #86868b;
}

.wb-colset__arrow {
  display: inline-flex;
  flex: none;
  align-items: center;
  justify-content: center;
  width: 22px;
  height: 22px;
  color: #48484a;
  cursor: pointer;
  background: transparent;
  border: 0;
  border-radius: 6px;
}

.wb-colset__arrow:hover:not(:disabled) {
  background: rgb(0 0 0 / 6%);
}

.wb-colset__arrow:disabled {
  cursor: not-allowed;
  opacity: 0.3;
}

.wb-colset__locked {
  flex: none;
  padding: 0 4px;
  font-size: 11px;
  color: #c93400;
}

.wb-colset__foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-top: 12px;
}

.wb-colset__restore {
  padding: 0;
  font-size: 12.5px;
  color: #0071e3;
  cursor: pointer;
  background: transparent;
  border: 0;
}

.wb-colset__restore:hover {
  text-decoration: underline;
}

.wb-colset__cancel,
.wb-colset__save {
  padding: 6px 16px;
  font-size: 13px;
  cursor: pointer;
  border: 0;
  border-radius: 999px;
}

.wb-colset__cancel {
  color: #3a3a3c;
  background: #f2f2f7;
}

.wb-colset__save {
  font-weight: 600;
  color: #fff;
  background: #0071e3;
}
</style>
