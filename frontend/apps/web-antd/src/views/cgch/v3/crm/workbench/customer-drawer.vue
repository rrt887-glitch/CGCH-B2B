<script lang="ts" setup>
/**
 * 右侧滑出式客户详情抽屉（极简清爽版）：
 * - 头部减负：主按钮只保留 3 个核心高频动作（发消息 / 发邮件 / 记订单）+ 直观的「📅 跟进提醒日期」，其余低频操作全部收纳进「⋯ 更多」菜单
 * - 去黑话：将晦涩的“商务黑板”与“智能提取”简化为直白的「核心交易备忘（意向产品 · 报价/样品 · 预估金额）」
 * - 暂缓一键切换，无需繁琐必选原因；备用联系人默认收起，保持页面清爽一眼到底
 */
import type { AiFollowupResp } from '#/api/channel/ai';
import type { ChannelResearchApi } from '#/api/channel/research';
import type { CgchCrmApi } from '#/api/crm/cgch';

import {
  computed,
  onBeforeUnmount,
  onMounted,
  reactive,
  ref,
  watch,
} from 'vue';
import { useRouter } from 'vue-router';

import { DICT_TYPE } from '@vben/constants';
import { getDictOptions } from '@vben/hooks';
import { useAccess } from '@vben/access';
import { IconifyIcon } from '@vben/icons';
import { useUserStore } from '@vben/stores';

import {
  Checkbox,
  DatePicker,
  Drawer,
  Dropdown,
  Empty,
  Input,
  InputNumber,
  Menu,
  MenuItem,
  message,
  Modal,
  Popconfirm,
  Popover,
  Select,
  Spin,
  Switch,
  Tooltip,
} from 'ant-design-vue';
import dayjs from 'dayjs';

import {
  assistFollowup,
  assistSummarize,
} from '#/api/channel/ai';
import { generateCase } from '#/api/channel/cases';
import {
  applyResearch,
  createResearch,
  getResearch,
  getResearchPage,
} from '#/api/channel/research';
import {
  refreshTenantAiHealth,
  useTenantAiStatus,
} from '#/components/apple/AiHealthBanner.vue';
import OutreachDetailPanel from '#/components/cgch/OutreachDetailPanel.vue';
import { updateCustomerTags } from '#/api/crm/cgch';
import {
  createContact,
  deleteContact,
  getContactPageByCustomer,
} from '#/api/crm/contact';
import { deleteContract, getContractPageByCustomer } from '#/api/crm/contract';
import {
  deleteCustomer,
  getCustomer,
  lockCustomer,
  putCustomerPool,
  transferCustomer,
  updateCustomer,
  updateCustomerStage,
} from '#/api/crm/customer';
import { deleteFollowUpRecord, getFollowUpRecordPage } from '#/api/crm/followup';
import { BizTypeEnum } from '#/api/crm/permission';
import { requestClient } from '#/api/request';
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
  resolveDemandProductNames,
} from '#/views/cgch/v3/crm/components/DemandProductSelect.vue';
import TagOrNatureSelect from '#/views/cgch/v3/crm/components/TagOrNatureSelect.vue';

import {
  buildSafeCustomerPayload,
  quickCreateFollowUp,
  saveCustomerDealBoard,
  toggleCustomerStarred,
} from './crm-actions';
import { isValidEmail, isValidPhone } from './customer-input';
import type { CurrencyCode } from './deal-meta';
import {
  analyzeCustomerHealth,
  corporateDomain,
  countryFlag,
  CURRENCIES,
  formatDealMoney,
  getBuyerLocalClock,
  getStageMeta,
  getStageOrder,
  parseDealBoard,
  PIPELINE_STAGES,
  serializeDealBoard,
  toUsdAmount,
} from './deal-meta';
import { cleanTriagePreview } from './triage-note';

interface TimelineChannelItem {
  ai?: boolean;
  channel: 'im' | 'mail';
  contact?: string;
  conversationId?: number;
  direction: number;
  fileName?: string;
  mailId?: number;
  platform: string;
  subject?: string;
  text?: string;
  time: number | string;
  type?: string;
}

const props = defineProps<{
  customerId: null | number;
  hasNext?: boolean;
  hasPrev?: boolean;
  natures?: CgchCrmApi.CustomerNature[];
  open: boolean;
  positionLabel?: string;
  tags?: CgchCrmApi.TreeNode[];
}>();

const emit = defineEmits<{
  changed: [];
  'edit-order-modal': [order: Record<string, any>, customer: Record<string, any>];
  'natures-changed': [created?: { color: string; id: number; name: string }];
  next: [];
  'open-order-modal': [customer: Record<string, any>];
  prev: [];
  'tags-changed': [created?: { color: string; id: number; name: string }];
  'update:open': [val: boolean];
}>();

const router = useRouter();
const userStore = useUserStore();
const { hasAccessByCodes } = useAccess();
const canDeleteCustomer = computed(() =>
  hasAccessByCodes(['crm:customer:delete']),
);

const loading = ref(false);
const detail = ref<null | Record<string, any>>(null);
const subTab = ref<'orders' | 'profile' | 'research' | 'timeline'>('timeline');

const { aiHealth } = useTenantAiStatus();

// 核心交易备忘编辑态 & 2.0 AI 提炼/追单助手
const boardEditing = ref(false);
const boardSaving = ref(false);
const boardAiExtracting = ref(false);
const pitchOpen = ref(false);
const pitchLoading = ref(false);
const pitchResult = ref<AiFollowupResp | null>(null);
const boardForm = reactive({
  currency: 'USD' as CurrencyCode,
  amount: undefined as number | undefined,
  demandProductIds: [] as number[],
  productQty: '',
  quoteTerms: '',
  sampleInfo: '',
});

// 顶部快捷设置下次跟进日期浮窗 + 管理开关防连点 + 资料校验行内提示
const headerRemindOpen = ref(false);
const moreOpen = ref(false);
const headerRemindDate = ref('');
const headerRemindSaving = ref(false);
const switchBusy = reactive({ ai: false, lock: false, archive: false });
const profileErrors = reactive({ name: '', email: '', whatsapp: '' });

// 融合时间轴 & 写跟进
const timelineLoading = ref(false);
const channelItems = ref<TimelineChannelItem[]>([]);
const followUpItems = ref<any[]>([]);
const streamFilter = ref<'all' | 'followup' | 'message' | 'stage'>('all');
const expandedStreamKeys = reactive<Record<string, boolean>>({});
function cleanStreamText(raw?: null | string): string {
  return cleanTriagePreview(raw) || '—';
}
function isLongStreamText(raw?: null | string): boolean {
  const s = cleanStreamText(raw);
  return s.length > 180 || s.split(/\r?\n/).length > 4;
}
function toggleStreamExpand(key: string) {
  expandedStreamKeys[key] = !expandedStreamKeys[key];
}
function researchTypeLabel(report: any): string {
  if (report?.buyerKind?.kind === 'end_user') return '🏭 终端品牌 / 制造客户';
  if (report?.buyerKind?.kind === 'trader') return '🚢 进口批发 / 分销商';
  const raw = String(report?.businessType || '').trim();
  if (!raw) return '🌐 海外采购商';
  const map: Record<string, string> = {
    other: '🌐 综合类海外企业',
    manufacturer: '🏭 生产制造商',
    wholesaler: '🚢 进口批发商',
    distributor: '🚢 区域分销商',
    retailer: '🛍️ 零售商',
    brand: '🏷️ 品牌商',
    importer: '🚢 进口贸易商',
    ecommerce: '🛒 跨境电商卖家',
  };
  return map[raw.toLowerCase()] || raw;
}
const followNote = ref('');
/** 每个客户各留一份未保存的跟进草稿，切回来还在，但绝不串到别的客户 */
const followDrafts = new Map<number, string>();
const followQuickKey = ref<'2w' | '3d' | 'custom' | 'mon' | 'tmr'>('3d');
const followCustomDate = ref(dayjs().add(3, 'day').format('YYYY-MM-DD'));
const submittingFollow = ref(false);

// AI 背调
const researchLoading = ref(false);
const researchRunning = ref(false);
const latestResearch = ref<ChannelResearchApi.Research | null>(null);
let researchTimer: null | ReturnType<typeof setInterval> = null;

// 客户资料编辑
const profileSaving = ref(false);
const profileForm = reactive({
  name: '',
  companyName: '',
  countryCode: undefined as string | undefined,
  email: '',
  whatsapp: '',
  website: '',
  level: undefined as number | undefined,
  source: undefined as number | undefined,
  demandProductIds: [] as number[],
  demandProduct: '',
  formSource: '',
  tagIds: [] as number[],
  natureId: undefined as number | undefined,
  note: '',
});

// 备用联系人（默认收起，保持页面简洁）
const contacts = ref<any[]>([]);
const contactAddOpen = ref(false);
const contactSaving = ref(false);
const contactForm = reactive({
  name: '',
  post: '',
  email: '',
  whatsapp: '',
  master: false,
});

// 订单列表
const ordersLoading = ref(false);
const customerOrders = ref<any[]>([]);

// 转交负责人弹窗
const transferModalOpen = ref(false);
const transferTargetId = ref<number | undefined>();
const transferring = ref(false);
const simpleUsers = ref<{ id: number; nickname: string }[]>([]);

const board = computed(() => parseDealBoard(detail.value?.remark));
const stageMeta = computed(() =>
  getStageMeta(detail.value?.stage, detail.value?.dealStatus),
);
const localClock = computed(() =>
  getBuyerLocalClock(detail.value?.countryCode),
);
const health = computed(() =>
  detail.value ? analyzeCustomerHealth(detail.value, board.value) : undefined,
);
const corpDomain = computed(() =>
  corporateDomain(detail.value?.email, detail.value?.website),
);

const CUSTOMER_LEVELS = [
  { value: 1, label: 'A', full: 'A类客户' },
  { value: 2, label: 'B', full: 'B类客户' },
  { value: 3, label: 'C', full: 'C类客户' },
  { value: 4, label: 'D', full: 'D类客户' },
];
const levelSaving = ref(false);

const levelOptions = computed(() => {
  const opts = getDictOptions(DICT_TYPE.CRM_CUSTOMER_LEVEL, 'number');
  return opts.length
    ? opts
    : CUSTOMER_LEVELS.map((lv) => ({ label: lv.full, value: lv.value }));
});

async function handleSetLevel(lvl: number) {
  if (!detail.value || levelSaving.value) return;
  const next = detail.value.level === lvl ? undefined : lvl;
  const prev = detail.value.level;
  levelSaving.value = true;
  detail.value.level = next;
  profileForm.level = next;
  try {
    await updateCustomer(
      buildSafeCustomerPayload(detail.value, { level: next }) as any,
    );
    message.success(next ? `已标记为 ${levelLabel(next)}` : '已清除客户分类');
    emit('changed');
  } catch {
    detail.value.level = prev;
    profileForm.level = prev;
  } finally {
    levelSaving.value = false;
  }
}
const sourceOptions = computed(() =>
  getDictOptions(DICT_TYPE.CRM_CUSTOMER_SOURCE, 'number'),
);

const latestImConvId = computed(
  () => channelItems.value.find((i) => i.channel === 'im' && i.conversationId)?.conversationId,
);
const latestMailId = computed(
  () => channelItems.value.find((i) => i.channel === 'mail' && i.mailId)?.mailId,
);

/** 兼容历史已导入客户：旧版导入只写了 customer.contactLastContent 未建跟进记录，兜底在时间轴展示 */
const importedFollowUpFallback = computed(() => {
  const text = String(detail.value?.contactLastContent || '').trim();
  if (!text) return null;
  // 有聊天/邮件时间轴时，contactLastContent 通常就是最后一条消息（渠道同步会覆盖成消息原文），
  // 再当「导入跟进」展示会与消息重复且标错来源；只对完全没有消息的历史导入客户做兜底。
  if (channelItems.value.length > 0) return null;
  const alreadyInList = followUpItems.value.some(
    (f) => String(f.content || '').trim() === text,
  );
  if (alreadyInList) return null;
  const rawTime = detail.value?.contactLastTime || detail.value?.createTime;
  const ts = dayjs(rawTime as any).isValid() ? dayjs(rawTime as any).valueOf() : 0;
  return {
    id: `fu-imported-${detail.value?.id ?? 0}`,
    kind: 'followup' as const,
    stageLog: false,
    followupId: undefined as number | undefined,
    ts,
    platformLabel: '导入跟进',
    creator: detail.value?.ownerUserName || '导入记录',
    content: text,
    nextTime: undefined as string | undefined,
  };
});

const unifiedStream = computed(() => {
  const merged: Array<{
    ai?: boolean;
    channel?: 'im' | 'mail';
    content: string;
    conversationId?: number;
    creator?: string;
    direction?: number;
    followupId?: number;
    id: string;
    kind: 'followup' | 'message';
    mailId?: number;
    nextTime?: any;
    platformLabel: string;
    stageLog?: boolean;
    subject?: string;
    ts: number;
  }> = [];

  if (streamFilter.value === 'all' || streamFilter.value === 'message') {
    const PLATFORM_NAME: Record<string, string> = {
      whatsapp: 'WhatsApp',
      messenger: 'Facebook',
      instagram: 'Instagram',
      web: '官网客服',
      youtube: 'YouTube',
      tiktok: 'TikTok',
      mail: '邮件',
    };
    channelItems.value.forEach((m, idx) => {
      const ts = dayjs(m.time as any).isValid() ? dayjs(m.time as any).valueOf() : 0;
      const body =
        m.text ||
        (m.fileName ? `[附件] ${m.fileName}` : m.type && m.type !== 'text' ? `[${m.type}]` : '');
      merged.push({
        id: `msg-${m.channel}-${m.conversationId ?? m.mailId ?? idx}-${idx}`,
        kind: 'message',
        ts,
        platformLabel: PLATFORM_NAME[m.platform] || m.platform || '消息',
        channel: m.channel,
        direction: m.direction,
        ai: m.ai,
        subject: m.subject,
        content: body,
        conversationId: m.conversationId,
        mailId: m.mailId,
      });
    });
  }

  if (streamFilter.value !== 'message') {
    followUpItems.value.forEach((f) => {
      const isStageLog = String(f.content || '').startsWith('客户阶段：');
      if (streamFilter.value === 'followup' && isStageLog) return;
      if (streamFilter.value === 'stage' && !isStageLog) return;
      const ts = dayjs(f.createTime).isValid() ? dayjs(f.createTime).valueOf() : 0;
      merged.push({
        id: `fu-${f.id}`,
        kind: 'followup',
        stageLog: isStageLog,
        followupId: f.id,
        ts,
        platformLabel: isStageLog ? '阶段变更' : '跟进小记',
        creator: f.creatorName || '我方跟进',
        content: f.content || '',
        nextTime: f.nextTime,
      });
    });
    if (streamFilter.value !== 'stage' && importedFollowUpFallback.value) {
      merged.push(importedFollowUpFallback.value);
    }
  }

  return merged.sort((a, b) => b.ts - a.ts);
});

/** 阶段变更和人工跟进小记分开计数，筛选条上的数字才不会把两者混为一谈 */
const stageLogCount = computed(
  () =>
    followUpItems.value.filter((f) =>
      String(f.content || '').startsWith('客户阶段：'),
    ).length,
);
const followNoteCount = computed(
  () =>
    followUpItems.value.length -
    stageLogCount.value +
    (importedFollowUpFallback.value ? 1 : 0),
);

/** 空态按当前筛选说明「没有哪一类记录」，不再一律说没有聊天与跟进 */
const streamEmptyText = computed(() => {
  if (streamFilter.value === 'message') return '暂无聊天与邮件记录';
  if (streamFilter.value === 'stage') return '暂无阶段变更记录';
  if (streamFilter.value === 'followup') return '暂无跟进小记';
  return '暂无聊天与跟进记录';
});

/** 多币种订单统一折合美金汇总（若全部为同一币种则按原币种展示） */
const totalOrderSummary = computed(() => {
  if (!customerOrders.value.length) return '';
  const currencies = new Set(
    customerOrders.value.map(
      (o) => o.remark?.match(/\[币种:([A-Z]{3})\]/)?.[1] || board.value.currency || 'USD',
    ),
  );
  if (currencies.size === 1) {
    const cur = [...currencies][0] || 'USD';
    const rawSum = customerOrders.value.reduce((s, o) => s + Number(o.totalPrice || 0), 0);
    return `累计金额：${formatDealMoney(rawSum, cur)}`;
  }
  const usdSum = customerOrders.value.reduce((s, o) => {
    const cur = o.remark?.match(/\[币种:([A-Z]{3})\]/)?.[1] || board.value.currency || 'USD';
    return s + toUsdAmount(o.totalPrice, cur);
  }, 0);
  return `累计折合：${formatDealMoney(usdSum, 'USD')}（多币种）`;
});

async function copyText(val?: string, label = '内容') {
  if (!val) return;
  try {
    await navigator.clipboard.writeText(val);
    message.success(`${label}已复制：${val}`);
  } catch {
    message.info(val);
  }
}

function syncFormsFromDetail(d: Record<string, any>) {
  const b = parseDealBoard(d.remark);
  const dpIds = Array.isArray(d.demandProductIds) ? [...d.demandProductIds] : [];
  boardForm.currency = b.currency || 'USD';
  boardForm.amount = b.amount;
  boardForm.demandProductIds = [...dpIds];
  boardForm.productQty = d.demandProduct || b.productQty || '';
  boardForm.quoteTerms = b.quoteTerms || '';
  boardForm.sampleInfo = b.sampleInfo || '';

  headerRemindDate.value =
    d.contactNextTime && dayjs(d.contactNextTime).isValid()
      ? dayjs(d.contactNextTime).format('YYYY-MM-DD')
      : dayjs().add(3, 'day').format('YYYY-MM-DD');

  profileForm.name = d.name || '';
  profileForm.companyName = d.companyName || '';
  profileForm.countryCode = d.countryCode || undefined;
  profileForm.email = d.email || '';
  profileForm.whatsapp = d.whatsapp || d.mobile || d.telephone || '';
  profileForm.website = d.website || '';
  profileForm.level = d.level ?? undefined;
  profileForm.source = d.source ?? undefined;
  profileForm.demandProductIds = [...dpIds];
  profileForm.demandProduct = d.demandProduct || '';
  profileForm.formSource = d.formSource || '';
  profileForm.tagIds = Array.isArray(d.tagIds) ? [...d.tagIds] : [];
  profileForm.natureId = d.natureId ?? undefined;
  profileForm.note = b.note || '';
}

let drawerLoadSeq = 0;
async function loadCustomerAll(id: number) {
  // ↑↓ 快速切客户时，旧请求后到不能把 A 客户资料显示在 B 客户上
  const seq = ++drawerLoadSeq;
  loading.value = true;
  stopResearchPoll();
  try {
    const cust: any = await getCustomer(id);
    if (seq !== drawerLoadSeq) return;
    detail.value = cust;
    if (cust) {
      syncFormsFromDetail(cust);
    }
    if (seq !== drawerLoadSeq) return;
    await Promise.all([
      loadTimeline(id),
      loadResearch(id),
      loadOrders(id),
      loadContacts(id),
    ]);
  } finally {
    loading.value = false;
  }
}

async function loadContacts(id: number) {
  const res: any = await getContactPageByCustomer({
    customerId: id,
    pageNo: 1,
    pageSize: 50,
  } as any).catch(() => ({ list: [] }));
  contacts.value = res?.list ?? [];
}

async function handleCreateContact() {
  if (!detail.value) return;
  if (!contactForm.name.trim()) {
    message.warning('请填写联系人姓名');
    return;
  }
  if (!isValidEmail(contactForm.email)) {
    message.warning('联系人邮箱格式不正确');
    return;
  }
  if (!isValidPhone(contactForm.whatsapp)) {
    message.warning('联系人 WhatsApp / 电话格式不正确');
    return;
  }
  contactSaving.value = true;
  try {
    const rawEmail = contactForm.email.trim();
    const rawWa = contactForm.whatsapp.trim();
    await createContact({
      name: contactForm.name.trim(),
      customerId: detail.value.id,
      ownerUserId: detail.value.ownerUserId || userStore.userInfo?.id || 1,
      post: contactForm.post.trim() || undefined,
      email: rawEmail && rawEmail.includes('@') ? rawEmail : undefined,
      // 表单这一栏是 WhatsApp / 电话，应该落到 mobile；写进 wechat 会让按手机号查联系人失效
      mobile: rawWa || undefined,
      master: contactForm.master,
    } as any);
    message.success(`已添加联系人「${contactForm.name.trim()}」`);
    contactAddOpen.value = false;
    Object.assign(contactForm, {
      name: '',
      post: '',
      email: '',
      whatsapp: '',
      master: false,
    });
    await loadContacts(detail.value.id);
  } finally {
    contactSaving.value = false;
  }
}

async function handleDeleteContact(cid: number) {
  if (!detail.value) return;
  await deleteContact(cid);
  message.success('已移除联系人');
  await loadContacts(detail.value.id);
}

async function loadTimeline(id: number) {
  timelineLoading.value = true;
  try {
    const [chRes, fuRes] = await Promise.all([
      requestClient
        .get<{ list: TimelineChannelItem[] }>('/channel/customer-timeline/list', {
          params: { customerId: id, limit: 60 },
        })
        .catch(() => ({ list: [] as TimelineChannelItem[] })),
      getFollowUpRecordPage({
        bizType: BizTypeEnum.CRM_CUSTOMER,
        bizId: id,
        pageNo: 1,
        pageSize: 50,
      } as any).catch(() => ({ list: [] as any[] })),
    ]);
    channelItems.value = chRes?.list ?? [];
    followUpItems.value = fuRes?.list ?? [];
  } finally {
    timelineLoading.value = false;
  }
}

async function loadResearch(id: number) {
  researchLoading.value = true;
  try {
    const pageRes = await getResearchPage({
      pageNo: 1,
      pageSize: 1,
      customerId: id,
    } as any).catch(() => ({ list: [] as ChannelResearchApi.Research[] }));
    const first = pageRes?.list?.[0];
    if (first?.id) {
      const full = await getResearch(first.id).catch(() => first);
      latestResearch.value = full;
      researchRunning.value = full.status === 'running';
      if (researchRunning.value) startResearchPoll(full.id);
    } else {
      latestResearch.value = null;
      researchRunning.value = false;
    }
  } finally {
    researchLoading.value = false;
  }
}

function stopResearchPoll() {
  if (researchTimer) {
    clearInterval(researchTimer);
    researchTimer = null;
  }
}

function startResearchPoll(researchId: number) {
  stopResearchPoll();
  researchTimer = setInterval(async () => {
    try {
      const r = await getResearch(researchId);
      latestResearch.value = r;
      if (r.status !== 'running') {
        researchRunning.value = false;
        stopResearchPoll();
        if (r.status === 'done') {
          message.success('AI 背调已完成');
          emit('changed');
        }
      }
    } catch {
      stopResearchPoll();
    }
  }, 4000);
}

async function loadOrders(id: number) {
  ordersLoading.value = true;
  try {
    const res: any = await getContractPageByCustomer({
      customerId: id,
      pageNo: 1,
      pageSize: 50,
    } as any).catch(() => ({ list: [] }));
    customerOrders.value = res?.list ?? [];
  } finally {
    ordersLoading.value = false;
  }
}

async function handleDeleteOrder(orderId: number) {
  if (!detail.value) return;
  await deleteContract(orderId);
  message.success('已删除该订单');
  await loadOrders(detail.value.id);
  emit('changed');
}

/** 左栏快捷修改下次跟进提醒日期 */
async function handleSaveHeaderRemind(dateStr: string | null) {
  if (!detail.value || headerRemindSaving.value) return;
  headerRemindSaving.value = true;
  try {
    const curBoard = parseDealBoard(detail.value.remark);
    if (!dateStr) {
      const clearedStamp = detail.value.contactNextTime
        ? dayjs(detail.value.contactNextTime).format('YYYY-MM-DD')
        : '';
      const nextRemark = serializeDealBoard({
        ...curBoard,
        clearedNextTime: clearedStamp || undefined,
      });
      const payload = buildSafeCustomerPayload(detail.value, {
        contactNextTime: null,
        remark: nextRemark,
      });
      payload.contactNextTime = null;
      await updateCustomer(payload as any);
      detail.value.contactNextTime = null;
      detail.value.remark = nextRemark;
      headerRemindOpen.value = false;
      message.success('已清除跟进提醒');
      emit('changed');
      return;
    }
    const nextMoment = dayjs(dateStr).hour(10).minute(0).second(0);
    const cleanedRemark = curBoard.clearedNextTime
      ? serializeDealBoard({ ...curBoard, clearedNextTime: undefined })
      : detail.value.remark;
    const payload = buildSafeCustomerPayload(detail.value, {
      contactNextTime: nextMoment.toDate(),
      remark: cleanedRemark,
    });
    await updateCustomer(payload as any);
    detail.value.contactNextTime = nextMoment.toISOString();
    detail.value.remark = cleanedRemark;
    headerRemindOpen.value = false;
    message.success(`已设提醒：${nextMoment.format('MM-DD')} 跟进`);
    emit('changed');
  } finally {
    headerRemindSaving.value = false;
  }
}

/** 切换阶段（推进至 5. 已成交时与看板/列表一致自动弹出登记订单） */
async function handleStageSelect(stageVal: number) {
  if (!detail.value) return;
  const prevStage = detail.value.stage;
  if (board.value.archived) {
    await saveCustomerDealBoard(detail.value, { archived: false, lostReason: '' });
  }
  await updateCustomerStage(detail.value.id, stageVal);
  detail.value.stage = stageVal;
  const meta = getStageMeta(stageVal);
  message.success(`客户阶段已更新为「${meta.label}」`);
  emit('changed');
  void loadTimeline(detail.value.id);
  if (stageVal === 5) {
    emit('open-order-modal', detail.value);
    if (prevStage !== 5) {
      const targetId = detail.value.id;
      const targetName = detail.value.name || '该客户';
      Modal.confirm({
        title: `🎉 恭喜「${targetName}」成交！是否生成 AI 成交复盘案例？`,
        content: 'AI 将自动读取该客户的聊天、邮件与跟进记录生成脱敏成交案例，发布至「经营分析 → 成交案例分享」供团队复用。',
        okText: '✨ 立即生成案例',
        cancelText: '稍后再说',
        async onOk() {
          await generateCase(targetId);
          message.success('✨ 成交案例已生成，可在「经营分析 → 成交案例分享」查看与发布');
        },
      });
    }
  }
}

/** 星标重点关注 */
async function handleToggleStar() {
  if (!detail.value) return;
  const next = !detail.value.starred;
  await toggleCustomerStarred(detail.value.id, next);
  detail.value.starred = next;
  message.success(next ? '已加入「星标重点」' : '已取消星标');
  emit('changed');
}

/** 公海保护锁（带防连点） */
async function handleToggleLock() {
  if (!detail.value || switchBusy.lock) return;
  switchBusy.lock = true;
  try {
    const next = !detail.value.lockStatus;
    await lockCustomer(detail.value.id, next);
    detail.value.lockStatus = next;
    message.success(
      next ? '已锁定保护，该客户不会自动掉入公海' : '已解除公海锁定',
    );
    emit('changed');
  } finally {
    switchBusy.lock = false;
  }
}

/** AI 托管接待开关（带防连点） */
async function handleToggleAiHosted() {
  if (!detail.value || switchBusy.ai) return;
  switchBusy.ai = true;
  try {
    const val = !detail.value.aiHosted;
    const payload = buildSafeCustomerPayload(detail.value, { aiHosted: val });
    await updateCustomer(payload as any);
    detail.value.aiHosted = val;
    message.success(val ? '已开启 AI 自动接待' : '已关闭 AI 自动接待');
    emit('changed');
  } finally {
    switchBusy.ai = false;
  }
}

/** 保存核心交易备忘（需求产品按 ID 读写同一份客户数据，左右两栏始终一致） */
async function handleSaveBoard() {
  if (!detail.value) return;
  boardSaving.value = true;
  try {
    const prevIds: number[] = Array.isArray(detail.value.demandProductIds)
      ? detail.value.demandProductIds
      : [];
    const dpIds = [...boardForm.demandProductIds];
    const displayNames =
      dpIds.length > 0
        ? resolveDemandProductNames(dpIds).join('、')
        : prevIds.length > 0
          ? ''
          : detail.value.demandProduct || board.value.productQty || '';
    const nextRemark = serializeDealBoard(
      {
        ...board.value,
        currency: boardForm.currency,
        amount: boardForm.amount ?? undefined,
        productQty: displayNames,
        quoteTerms: boardForm.quoteTerms,
        sampleInfo: boardForm.sampleInfo,
      },
      board.value.collisionHint,
    );
    const payload = buildSafeCustomerPayload(detail.value, {
      demandProductIds: dpIds,
      demandProduct: displayNames || undefined,
      remark: nextRemark,
    });
    await updateCustomer(payload as any);
    detail.value.remark = nextRemark;
    detail.value.demandProductIds = [...dpIds];
    detail.value.demandProduct = displayNames;
    profileForm.demandProductIds = [...dpIds];
    profileForm.demandProduct = displayNames;
    boardForm.productQty = displayNames;
    boardEditing.value = false;
    message.success('交易备忘已保存');
    emit('changed');
  } finally {
    boardSaving.value = false;
  }
}

/** 2.0 租户 AI 一键从往来对话提炼核心交易备忘 */
async function handleAiExtractBoard() {
  if (!detail.value?.id) return;
  boardAiExtracting.value = true;
  try {
    const res = await assistSummarize({
      channel: 'crm',
      customerId: detail.value.id,
    });
    const nextProd = res.productQty || boardForm.productQty;
    const nextQuote = res.quoteTerms || boardForm.quoteTerms;
    const nextSample = res.sampleInfo || boardForm.sampleInfo;
    if (!nextProd && !nextQuote && !nextSample) {
      message.info('当前沟通记录暂未提及明确的产品数量、报价或寄样单号');
      return;
    }
    boardForm.productQty = nextProd || '';
    boardForm.quoteTerms = nextQuote || '';
    boardForm.sampleInfo = nextSample || '';
    await saveCustomerDealBoard(detail.value, {
      currency: boardForm.currency,
      amount: boardForm.amount ?? undefined,
      productQty: boardForm.productQty,
      quoteTerms: boardForm.quoteTerms,
      sampleInfo: boardForm.sampleInfo,
    });
    message.success('✦ AI 已提炼并更新核心交易备忘');
    emit('changed');
  } catch (e) {
    refreshTenantAiHealth(true);
    throw e;
  } finally {
    boardAiExtracting.value = false;
  }
}

/** 2.0 租户 AI 生成阶段感知追单破冰话术 */
async function handleGeneratePitch(angle?: string) {
  if (!detail.value?.id) return;
  pitchLoading.value = true;
  try {
    const res = await assistFollowup({
      customerId: detail.value.id,
      stage: stageMeta.value.label,
      angle,
    });
    pitchResult.value = res;
  } catch (e) {
    refreshTenantAiHealth(true);
    throw e;
  } finally {
    pitchLoading.value = false;
  }
}

function openPitchPopover(open: boolean) {
  pitchOpen.value = open;
  if (open && !pitchResult.value && !pitchLoading.value) {
    void handleGeneratePitch();
  }
}

function sendPitchViaIm() {
  if (!pitchResult.value?.message || !detail.value) return;
  try {
    sessionStorage.setItem('cgch_ai_im_prefill', pitchResult.value.message);
  } catch {
    // ignore
  }
  pitchOpen.value = false;
  if (latestImConvId.value) {
    router.push({
      path: '/v3/conversation',
      query: { channel: 'whatsapp', ref: String(latestImConvId.value) },
    });
  } else {
    router.push({
      path: '/v3/conversation',
      query: { customerId: String(detail.value.id) },
    });
  }
}

function sendPitchViaMail() {
  if (!pitchResult.value?.message || !detail.value) return;
  try {
    sessionStorage.setItem(
      'cgch_ai_mail_prefill',
      JSON.stringify({
        to: detail.value.email || '',
        subject: pitchResult.value.subject || `Following up — ${detail.value.companyName || detail.value.name}`,
        body: pitchResult.value.message,
      }),
    );
  } catch {
    // ignore
  }
  pitchOpen.value = false;
  router.push({ path: '/v3/conversation', query: { channel: 'mail' } });
}

/** 一键暂缓 / 一键恢复跟进（带防连点） */
async function handleToggleArchive() {
  if (!detail.value || switchBusy.archive) return;
  switchBusy.archive = true;
  try {
    const nextArchived = !board.value.archived;
    await saveCustomerDealBoard(detail.value, {
      archived: nextArchived,
      lostReason: '',
    });
    message.success(nextArchived ? '已移入「已暂缓」列表' : '已恢复到正常跟进管道');
    emit('changed');
  } finally {
    switchBusy.archive = false;
  }
}

function resolveNextFollowTime(): dayjs.Dayjs {
  const base = dayjs().hour(10).minute(0).second(0);
  if (followQuickKey.value === 'tmr') return base.add(1, 'day');
  if (followQuickKey.value === '3d') return base.add(3, 'day');
  if (followQuickKey.value === '2w') return base.add(14, 'day');
  if (followQuickKey.value === 'mon') {
    const d = base.day();
    const diff = d === 0 ? 1 : 8 - d;
    return base.add(diff, 'day');
  }
  const custom = dayjs(followCustomDate.value).hour(10).minute(0).second(0);
  return custom.isValid() ? custom : base.add(3, 'day');
}

async function handleAddFollowUp() {
  if (!detail.value) return;
  if (!followNote.value.trim()) {
    message.warning('请输入简短跟进内容');
    return;
  }
  submittingFollow.value = true;
  try {
    const nextMoment = resolveNextFollowTime();
    await quickCreateFollowUp({
      customerId: detail.value.id,
      content: followNote.value.trim(),
      nextTime: nextMoment.toDate(),
    });
    followNote.value = '';
    followDrafts.delete(detail.value.id);
    detail.value.contactNextTime = nextMoment.toISOString();
    detail.value.contactLastTime = new Date().toISOString();
    message.success(`跟进已保存，下次提醒：${nextMoment.format('MM-DD')}`);
    await loadTimeline(detail.value.id);
    emit('changed');
  } finally {
    submittingFollow.value = false;
  }
}

async function handleDeleteFollowUp(fuId?: number) {
  if (!fuId || !detail.value) return;
  const target = followUpItems.value.find((f) => f.id === fuId);
  await deleteFollowUpRecord(fuId);
  if (
    target &&
    String(detail.value.contactLastContent || '').trim() ===
      String(target.content || '').trim()
  ) {
    detail.value.contactLastContent = '';
  }
  message.success('已删除跟进记录');
  await loadTimeline(detail.value.id);
}

async function handleTriggerResearch() {
  if (!detail.value) return;
  researchRunning.value = true;
  try {
    const rid = await createResearch({
      customerId: detail.value.id,
      companyName: detail.value.companyName || detail.value.name,
      website: detail.value.website || undefined,
      force: Boolean(latestResearch.value),
    });
    message.success('已启动 AI 背调，预计 15~30 秒完成');
    if (rid) startResearchPoll(rid);
  } catch {
    researchRunning.value = false;
  }
}

async function handleApplyResearch() {
  if (!latestResearch.value?.id || !detail.value) return;
  const updated = await applyResearch(latestResearch.value.id);
  message.success(
    updated?.length ? `已补全字段：${updated.join('、')}` : '资料已是最新信息',
  );
  await loadCustomerAll(detail.value.id);
  emit('changed');
}

async function handleSaveProfile() {
  if (!detail.value) return;
  profileErrors.name = '';
  profileErrors.email = '';
  profileErrors.whatsapp = '';
  if (!profileForm.name.trim()) {
    profileErrors.name = '请填写客户姓名或称呼';
    message.warning('客户名称不能为空');
    return;
  }
  if (!isValidEmail(profileForm.email)) {
    profileErrors.email = '邮箱格式不正确，例如 buyer@company.com';
    message.warning('电子邮箱格式不正确，请检查后再保存');
    return;
  }
  if (!isValidPhone(profileForm.whatsapp)) {
    profileErrors.whatsapp = '请填写含国家/地区码的号码（支持 +、空格、-）';
    message.warning('WhatsApp / 电话格式不正确，请填写含国家/地区码的号码');
    return;
  }
  profileSaving.value = true;
  try {
    const prevIds: number[] = Array.isArray(detail.value.demandProductIds)
      ? detail.value.demandProductIds
      : [];
    const dpIds = [...profileForm.demandProductIds];
    const displayNames =
      dpIds.length > 0
        ? resolveDemandProductNames(dpIds).join('、')
        : prevIds.length > 0
          ? ''
          : detail.value.demandProduct || board.value.productQty || '';
    const nextRemark = serializeDealBoard(
      {
        ...board.value,
        note: profileForm.note,
        productQty: displayNames,
      },
      board.value.collisionHint,
    );
    const payload = buildSafeCustomerPayload(detail.value, {
      name: profileForm.name.trim(),
      companyName: profileForm.companyName.trim(),
      countryCode: profileForm.countryCode || '',
      email: profileForm.email.trim(),
      whatsapp: profileForm.whatsapp.trim(),
      website: profileForm.website.trim(),
      level: profileForm.level,
      source: profileForm.source,
      demandProductIds: dpIds,
      demandProduct: displayNames,
      formSource: profileForm.formSource.trim(),
      tagIds: profileForm.tagIds,
      natureId: profileForm.natureId ?? null,
      remark: nextRemark,
    });
    await updateCustomer(payload as any);
    await updateCustomerTags(
      detail.value.id,
      profileForm.tagIds,
      detail.value.groupId,
    ).catch(() => undefined);

    const fresh: any = await getCustomer(detail.value.id);
    if (fresh) {
      detail.value = fresh;
      syncFormsFromDetail(fresh);
    }
    message.success('客户资料已保存');
    emit('changed');
  } finally {
    profileSaving.value = false;
  }
}

/** 客户资料页新建/选择标签或客户性质后自动保存并同步列表 */
async function autoSaveTagsOrNature(kind: 'nature' | 'tag') {
  if (!detail.value?.id) return;
  try {
    if (kind === 'tag') {
      await updateCustomerTags(
        detail.value.id,
        profileForm.tagIds,
        detail.value.groupId,
      );
      detail.value.tagIds = [...profileForm.tagIds];
    } else {
      const payload = buildSafeCustomerPayload(detail.value, {
        natureId: profileForm.natureId ?? null,
      });
      await updateCustomer(payload as any);
      detail.value.natureId = profileForm.natureId ?? null;
    }
    emit('changed');
  } catch {
    // 失败提示由全局拦截器处理
  }
}

function jumpToIm() {
  const cid = detail.value?.id ? String(detail.value.id) : undefined;
  if (latestImConvId.value) {
    router.push({
      path: '/v3/conversation',
      query: { channel: 'whatsapp', ref: String(latestImConvId.value), customerId: cid },
    });
  } else {
    router.push({
      path: '/v3/conversation',
      query: { channel: 'whatsapp', customerId: cid },
    });
  }
}

function jumpToMail() {
  const cid = detail.value?.id ? String(detail.value.id) : undefined;
  const composeTo = detail.value?.email ? String(detail.value.email) : undefined;
  if (latestMailId.value) {
    router.push({
      path: '/v3/conversation',
      query: { channel: 'mail', ref: String(latestMailId.value), customerId: cid },
    });
  } else {
    router.push({
      path: '/v3/conversation',
      query: { channel: 'mail', customerId: cid, composeTo },
    });
  }
}

function jumpToMessageItem(item: {
  channel?: 'im' | 'mail';
  conversationId?: number;
  mailId?: number;
}) {
  if (item.channel === 'im' && item.conversationId) {
    router.push({
      path: '/v3/conversation',
      query: { channel: 'whatsapp', ref: String(item.conversationId) },
    });
  } else if (item.mailId) {
    router.push({
      path: '/v3/conversation',
      query: { channel: 'mail', ref: String(item.mailId) },
    });
  }
}

function handlePutPool() {
  if (!detail.value) return;
  const id = detail.value.id;
  const name = detail.value.name;
  Modal.confirm({
    title: `将「${name}」退回公海池？`,
    content:
      '退回后该客户会从你的跟进管道移除，其他成员可以在公海池领取；客户资料和跟进记录会保留。',
    okText: '退回公海',
    cancelText: '取消',
    onOk: async () => {
      await putCustomerPool(id);
      followDrafts.delete(id);
      message.success(`已将「${name}」放回公海池`);
      emit('update:open', false);
      emit('changed');
    },
  });
}

function handleDeleteCustomer() {
  if (!detail.value) return;
  const id = detail.value.id;
  const name = detail.value.name;
  Modal.confirm({
    title: `删除客户「${name}」？`,
    content:
      '删除后该客户及其跟进记录将不再显示，且不可恢复。如果只是暂时不跟进，建议用「标记为已暂缓客户」或「退回客户公海池」。',
    okText: '删除',
    okType: 'danger',
    cancelText: '取消',
    onOk: async () => {
      await deleteCustomer(id);
      followDrafts.delete(id);
      message.success('客户已删除');
      emit('update:open', false);
      emit('changed');
    },
  });
}

async function openTransferModal() {
  if (!simpleUsers.value.length) {
    simpleUsers.value = ((await getSimpleUserList().catch(() => [])) as any[]) || [];
  }
  transferTargetId.value = undefined;
  transferModalOpen.value = true;
}

async function handleConfirmTransfer() {
  if (!detail.value || !transferTargetId.value) {
    message.warning('请选择接收负责人');
    return;
  }
  transferring.value = true;
  try {
    await transferCustomer({
      id: detail.value.id,
      newOwnerUserId: transferTargetId.value,
    } as any);
    message.success('客户已成功转交');
    transferModalOpen.value = false;
    await loadCustomerAll(detail.value.id);
    emit('changed');
  } finally {
    transferring.value = false;
  }
}

function fmtStreamTime(ts: number) {
  if (!ts) return '—';
  const d = dayjs(ts);
  return d.year() === dayjs().year()
    ? d.format('MM-DD HH:mm')
    : d.format('YYYY-MM-DD HH:mm');
}

/** 抽屉里可能同时开着下拉/浮层，Esc 只关浮层，不要把整个客户抽屉一起关掉 */
function hasOpenOverlay() {
  const selectors = [
    '.ant-popover',
    '.ant-dropdown',
    '.ant-select-dropdown',
    '.ant-picker-dropdown',
    '.ant-modal-wrap',
  ];
  return selectors.some((sel) =>
    [...document.querySelectorAll<HTMLElement>(sel)].some((el) => {
      const style = getComputedStyle(el);
      return (
        style.display !== 'none' &&
        style.visibility !== 'hidden' &&
        el.getClientRects().length > 0
      );
    }),
  );
}

function onKeydown(e: KeyboardEvent) {
  if (!props.open) return;
  if (e.key === 'Escape') {
    // 项目里自管的浮层先关浮层（Ant Design Popover/Dropdown 默认不响应 Esc）
    if (headerRemindOpen.value) {
      headerRemindOpen.value = false;
      return;
    }
    if (pitchOpen.value) {
      pitchOpen.value = false;
      return;
    }
    if (moreOpen.value) {
      moreOpen.value = false;
      return;
    }
    // 其他浮层（Select / DatePicker / Modal）交给组件自己关闭
    if (hasOpenOverlay()) return;
    emit('update:open', false);
    return;
  }
  // 下拉/日期/模态打开时，方向键属于浮层，不再用来切换上一位/下一位客户
  if (hasOpenOverlay()) return;
  const tag = (e.target as HTMLElement | null)?.tagName;
  if (tag === 'INPUT' || tag === 'TEXTAREA') return;
  if (e.key === 'ArrowUp' && props.hasPrev) {
    e.preventDefault();
    emit('prev');
  } else if (e.key === 'ArrowDown' && props.hasNext) {
    e.preventDefault();
    emit('next');
  }
}

/** 记录当前抽屉展示的客户，用于区分「同客户重开」和「切到另一个客户」 */
let lastCustomerId: number | undefined;
watch(
  () => [props.open, props.customerId] as const,
  ([isOpen, cid]) => {
    if (isOpen && cid) {
      // 切客户时先存下上一位的草稿，再恢复当前客户的草稿
      if (cid !== lastCustomerId) {
        if (lastCustomerId) followDrafts.set(lastCustomerId, followNote.value);
        followNote.value = followDrafts.get(cid) ?? '';
        followQuickKey.value = '3d';
        followCustomDate.value = dayjs().add(3, 'day').format('YYYY-MM-DD');
        streamFilter.value = 'all';
        lastCustomerId = cid;
      }
      boardEditing.value = false;
      contactAddOpen.value = false;
      pitchResult.value = null;
      pitchOpen.value = false;
      void loadCustomerAll(cid);
    } else if (!isOpen) {
      stopResearchPoll();
    }
  },
  { immediate: true },
);

// capture 阶段先判断浮层，避免 Ant Design Drawer 的 Esc 监听把抽屉也关掉
onMounted(() => window.addEventListener('keydown', onKeydown, true));
onBeforeUnmount(() => {
  window.removeEventListener('keydown', onKeydown, true);
  stopResearchPoll();
});

const pendingOpenPitch = ref(false);

const canSuggestResearch = computed(() => {
  if (!detail.value || researchRunning.value) return false;
  if (latestResearch.value?.status === 'done') return false;
  return Boolean(detail.value.website || corpDomain.value || detail.value.companyName);
});

const nextStepGuide = computed(() => {
  if (!detail.value) return null;
  if (board.value.archived) {
    return {
      tone: 'neutral',
      title: '当前客户已暂缓跟进',
      desc: '若买家重新恢复联系或有新品推介，可点击上方阶段条随时激活重新跟进。',
    };
  }
  const h = health.value;
  if (h && h.overdueDays > 0) {
    return {
      tone: 'urgent',
      title: `已逾期 ${h.overdueDays} 天未跟进 · 建议今天联系`,
      desc: '可先用 AI 生成针对当前阶段的破冰/催单话术，再一键发消息或邮件跟进。',
    };
  }
  if (h?.dueToday) {
    return {
      tone: 'urgent',
      title: '今天到期需跟进',
      desc: '趁买家当地工作时间联系更容易拿到回复，跟进后记得更新下次提醒日期。',
    };
  }
  switch (stageMeta.value.value) {
    case 1:
      return {
        tone: 'blue',
        title: '① 新询盘 · 尽快首轮回复并摸清需求',
        desc: '建议发产品目录、确认目标型号与起订量，并在下方「核心交易备忘」记下预估金额。',
      };
    case 7:
      return {
        tone: 'blue',
        title: '② 明确需求 · 核对品名、数量、规格与目的港',
        desc: '已确认客户明确采购意向，尽快核对具体型号、采购数量与认证要求，准备正式报价单。',
      };
    case 2:
      return {
        tone: 'amber',
        title: '③ 已报价 · 跟进报价反馈并推动寄样',
        desc: '报价后 2~3 天是黄金跟进期，可让 AI 帮你写一封礼貌跟进信，了解买家对价格或交期的顾虑。',
      };
    case 3:
      return {
        tone: 'purple',
        title: '④ 寄样测款 · 跟踪签收与测试结果',
        desc: '确认样品是否签收、测试是否满意，及时解答技术问题并引导进入升单跟进。',
      };
    case 4:
      return {
        tone: 'purple',
        title: '⑤ 升单跟进 · 敲定交期、付款方式与定金',
        desc: '双方意向明确，确认 PI 与定金后可直接点击「登记订单」入账。',
      };
    default:
      return {
        tone: 'green',
        title: `${stageMeta.value.label} · 维护客情并推动复购返单`,
        desc: '同步发货交期、收集使用反馈，或定期推介新品与季末促销方案。',
      };
  }
});

watch(loading, (isLoading) => {
  if (!isLoading && pendingOpenPitch.value && detail.value) {
    pendingOpenPitch.value = false;
    if (aiHealth.value.configured) {
      openPitchPopover(true);
    } else {
      message.info('当前尚未配置租户大模型，可在「AI 助手 → 选岗位定人设 → 引擎配置」配置后一键生成跟进话术');
    }
  }
});

defineExpose({
  /** 列表点「跟进小记」时，把抽屉切到只看跟进记录 */
  focusFollowUp: () => {
    streamFilter.value = 'followup';
  },
  reloadOrders: () => {
    if (detail.value?.id) void loadOrders(detail.value.id);
    if (detail.value?.id) void loadCustomerAll(detail.value.id);
  },
  openAiPitchSoon: () => {
    if (!loading.value && detail.value) {
      if (aiHealth.value.configured) {
        openPitchPopover(true);
      } else {
        message.info('当前尚未配置租户大模型，可在「AI 助手 → 选岗位定人设 → 引擎配置」配置后一键生成跟进话术');
      }
      return;
    }
    pendingOpenPitch.value = true;
  },
});
</script>

<template>
  <Drawer
    :open="open"
    width="min(880px, 100vw)"
    placement="right"
    :closable="false"
    :keyboard="false"
    root-class-name="crm-360-drawer"
    @close="emit('update:open', false)"
  >
    <Spin :spinning="loading" wrapper-class-name="cd-spin-root">
      <div v-if="detail" class="cd-shell cd-shell--split">
        <!-- ==================== 左栏：名片 + 核心交易备忘 + 客户管理开关（零隐藏） ==================== -->
        <aside class="cd-aside">
          <!-- 1. 名片头 -->
          <div class="cd-aside-head">
            <div class="flex items-start gap-2.5">
              <span
                class="cd-avatar"
                :style="{ background: crmAvatarBg(detail.name || detail.id) }"
              >
                {{ crmInitial(detail.name) }}
              </span>
              <div class="min-w-0 flex-1">
                <div class="flex items-center gap-1.5">
                  <h2 class="m-0 truncate text-[16px] font-bold tracking-tight text-[#1D1D1F]">
                    {{ detail.name }}
                  </h2>
                  <span
                    v-if="detail.level"
                    class="shrink-0 rounded-full bg-[#FFF4E0] px-1.5 py-0.5 text-[10.5px] font-semibold leading-none text-[#B25E00]"
                  >
                    {{ levelLabel(detail.level) }}
                  </span>
                  <button
                    type="button"
                    class="cd-star-btn"
                    :class="{ on: detail.starred }"
                    :title="detail.starred ? '取消星标重点' : '设为星标重点客户'"
                    @click="handleToggleStar"
                  >
                    <IconifyIcon icon="lucide:star" class="size-4" />
                  </button>
                </div>
                <div class="mt-0.5 truncate text-[12px] font-medium text-[#3A3A3C]">
                  {{ detail.companyName || '未填写公司名称' }}
                </div>
                <div
                  v-if="detail.countryCode"
                  class="mt-1.5"
                >
                  <span
                    class="cd-clock-chip"
                    :class="{ 'is-day': localClock?.period === 'day' }"
                  >
                    <span>{{ countryFlag(detail.countryCode) }}</span>
                    <span>{{ countryName(detail.countryCode) }}</span>
                    <template v-if="localClock">
                      <span class="opacity-40">·</span>
                      <span>{{ localClock.icon }} {{ localClock.time }}</span>
                    </template>
                  </span>
                </div>
              </div>
            </div>

            <!-- 客户分类一键标记（与会话页 A/B/C/D 实时同步） -->
            <div class="mt-2.5 flex items-center justify-between gap-2 rounded-lg bg-[#F5F5F7] px-2.5 py-1.5">
              <span class="text-[11.5px] font-medium text-[#6E6E73]">客户分类</span>
              <div class="inline-flex items-center gap-1" role="group" aria-label="标记客户分类">
                <button
                  v-for="lv in CUSTOMER_LEVELS"
                  :key="lv.value"
                  type="button"
                  class="cd-level-pill"
                  :class="{ on: detail.level === lv.value }"
                  :disabled="levelSaving"
                  :title="detail.level === lv.value ? `点击取消 ${lv.full}` : `标记为 ${lv.full}`"
                  @click="handleSetLevel(lv.value)"
                >
                  {{ lv.label }}
                </button>
              </div>
            </div>

            <!-- 联系方式一键复制 + 跟进提醒快捷设置（F1） -->
            <div class="mt-2.5 flex flex-col gap-1.5">
              <button
                v-if="detail.email"
                type="button"
                class="cd-copy-pill w-full justify-between"
                title="点击复制邮箱"
                @click="copyText(detail.email, '邮箱')"
              >
                <span class="truncate">{{ detail.email }}</span>
                <IconifyIcon icon="lucide:copy" class="size-3 shrink-0 opacity-60" />
              </button>
              <button
                v-if="detail.whatsapp || detail.mobile"
                type="button"
                class="cd-copy-pill w-full justify-between"
                title="点击复制号码"
                @click="copyText(detail.whatsapp || detail.mobile, '号码')"
              >
                <span class="truncate">{{ detail.whatsapp || detail.mobile }}</span>
                <IconifyIcon icon="lucide:copy" class="size-3 shrink-0 opacity-60" />
              </button>

              <Popover
                v-model:open="headerRemindOpen"
                trigger="click"
                placement="bottomLeft"
              >
                <template #content>
                  <div class="w-60 p-1">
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
                        class="cd-quick-day"
                        :disabled="headerRemindSaving"
                        @click="
                          handleSaveHeaderRemind(
                            dayjs().add(d.v, 'day').format('YYYY-MM-DD'),
                          )
                        "
                      >
                        {{ d.l }}
                      </button>
                    </div>
                    <div class="mt-2 flex gap-1.5">
                      <DatePicker
                        v-model:value="headerRemindDate"
                        size="small"
                        value-format="YYYY-MM-DD"
                        format="YYYY-MM-DD"
                        :allow-clear="false"
                        class="flex-1"
                      />
                      <button
                        type="button"
                        class="cd-act cd-act--primary !h-7"
                        :disabled="headerRemindSaving"
                        @click="handleSaveHeaderRemind(headerRemindDate)"
                      >
                        确定
                      </button>
                    </div>
                    <div v-if="health?.nextLabel && !board.archived" class="mt-1.5 text-right">
                      <button
                        type="button"
                        class="cursor-pointer border-none bg-transparent p-0 text-[11px] text-[#636366] hover:text-[#D70015]"
                        @click="handleSaveHeaderRemind(null)"
                      >
                        清除提醒
                      </button>
                    </div>
                  </div>
                </template>
                <button
                  type="button"
                  class="cd-remind-pill w-full"
                  :class="
                    health?.nextLabel && !board.archived
                      ? `cd-remind-pill--${health.nextTone}`
                      : undefined
                  "
                  aria-label="设置下次跟进提醒"
                >
                  <IconifyIcon icon="lucide:calendar-clock" class="size-3.5 shrink-0" />
                  <span class="truncate">
                    {{
                      health?.nextLabel && !board.archived
                        ? `提醒：${health.nextLabel}`
                        : '设下次跟进提醒'
                    }}
                  </span>
                </button>
              </Popover>
            </div>

            <div v-if="board.collisionHint" class="cd-collision-alert !mt-2.5">
              <IconifyIcon icon="lucide:shield-alert" class="size-3.5 shrink-0" />
              <span>同企提醒：{{ board.collisionHint }}</span>
            </div>
          </div>

          <!-- 2. 核心交易备忘（左栏紧凑竖排，随时一眼可见） -->
          <section class="cd-aside-card">
            <div class="mb-2 flex items-center justify-between gap-1">
              <span class="text-[12px] font-bold text-[#1D1D1F]">核心交易备忘</span>
              <div class="flex items-center gap-1">
                <button
                  v-if="!boardEditing && aiHealth.configured && channelItems.length > 0"
                  type="button"
                  class="cd-mini-btn !text-[#7C3AED]"
                  :disabled="boardAiExtracting"
                  @click="handleAiExtractBoard"
                >
                  {{ boardAiExtracting ? '提炼中…' : '✦ AI提炼' }}
                </button>
                <button
                  v-if="!boardEditing"
                  type="button"
                  class="cd-mini-btn"
                  @click="boardEditing = true"
                >
                  修改
                </button>
                <template v-else>
                  <button
                    type="button"
                    class="cd-mini-btn"
                    @click="boardEditing = false"
                  >
                    取消
                  </button>
                  <button
                    type="button"
                    class="cd-mini-btn cd-mini-btn--primary"
                    :disabled="boardSaving"
                    @click="handleSaveBoard"
                  >
                    保存
                  </button>
                </template>
              </div>
            </div>

            <div
              v-if="!boardEditing"
              role="button"
              tabindex="0"
              class="flex cursor-pointer flex-col gap-2 rounded-lg focus-visible:outline focus-visible:outline-2 focus-visible:outline-[#0071E3]"
              @click="boardEditing = true"
              @keydown.enter.prevent="boardEditing = true"
              @keydown.space.prevent="boardEditing = true"
            >
              <div class="cd-aside-kv">
                <span class="cd-aside-k">需求产品</span>
                <span class="cd-aside-v">{{ detail.demandProduct || board.productQty || '点击填写需求产品…' }}</span>
              </div>
              <div class="cd-aside-kv">
                <span class="cd-aside-k">报价 / 寄样进度</span>
                <span class="cd-aside-v">
                  {{
                    [board.quoteTerms, board.sampleInfo].filter(Boolean).join(' · ') ||
                    '点击填写报价或单号…'
                  }}
                </span>
              </div>
              <div class="cd-aside-kv">
                <span class="cd-aside-k">预估订单金额</span>
                <span
                  class="cd-aside-v"
                  :class="{ 'font-bold text-[#0071E3]': board.amount }"
                >
                  {{ board.amount ? formatDealMoney(board.amount, board.currency) : '点击填写金额…' }}
                </span>
              </div>
            </div>

            <div v-else class="flex flex-col gap-2 pt-0.5">
              <div>
                <div class="mb-1 text-[11px] font-medium text-[#6E6E73]">需求产品</div>
                <DemandProductSelect
                  v-model="boardForm.demandProductIds"
                  size="small"
                  placeholder="搜索或选择需求产品"
                />
              </div>
              <div>
                <div class="mb-1 text-[11px] font-medium text-[#6E6E73]">预估订单金额</div>
                <div class="flex gap-1.5">
                  <Select
                    v-model:value="boardForm.currency"
                    size="small"
                    class="w-20"
                    :options="CURRENCIES.map((c) => ({ label: c.code, value: c.code }))"
                  />
                  <InputNumber
                    v-model:value="boardForm.amount"
                    size="small"
                    :min="0"
                    placeholder="金额"
                    class="flex-1"
                  />
                </div>
              </div>
              <div>
                <div class="mb-1 text-[11px] font-medium text-[#6E6E73]">最新报价条款</div>
                <Input
                  v-model:value="boardForm.quoteTerms"
                  size="small"
                  placeholder="如：FOB $18.5 · 30%定金"
                />
              </div>
              <div>
                <div class="mb-1 text-[11px] font-medium text-[#6E6E73]">寄样进度 / 快递单号</div>
                <Input
                  v-model:value="boardForm.sampleInfo"
                  size="small"
                  placeholder="如：DHL 5829103812 已寄出"
                />
              </div>
            </div>
          </section>

          <!-- 2.5 7 轮智能触达进度与明细（与管理客户、会话右侧完全一致） -->
          <OutreachDetailPanel
            :customer-id="detail?.id"
            @updated="emit('changed')"
          />

          <!-- 3. 客户管理与直白开关（原“更多”菜单全面归位，不再藏在下拉里） -->
          <section class="cd-aside-card">
            <div class="mb-2 text-[12px] font-bold text-[#1D1D1F]">客户管理与开关</div>
            <div class="flex flex-col gap-2.5 text-[12px]">
              <div class="flex items-center justify-between gap-2">
                <span class="text-[#6E6E73]">负责人</span>
                <button
                  type="button"
                  class="cursor-pointer border-none bg-transparent p-0 text-[12px] font-semibold text-[#0071E3] hover:underline"
                  @click="openTransferModal"
                >
                  {{ detail.ownerUserName || '未分配' }} · 转交
                </button>
              </div>
              <div class="flex items-center justify-between gap-2">
                <span class="text-[#1D1D1F]">AI 自动接待</span>
                <Switch
                  size="small"
                  :checked="Boolean(detail.aiHosted)"
                  :loading="switchBusy.ai"
                  aria-label="切换 AI 自动接待"
                  @change="handleToggleAiHosted"
                />
              </div>
              <div class="flex items-center justify-between gap-2">
                <span class="text-[#1D1D1F]">免掉公海锁定</span>
                <Switch
                  size="small"
                  :checked="Boolean(detail.lockStatus)"
                  :loading="switchBusy.lock"
                  aria-label="切换免掉公海锁定"
                  @change="handleToggleLock"
                />
              </div>
              <div class="flex items-center justify-between gap-2">
                <span class="text-[#1D1D1F]">暂缓跟进</span>
                <Switch
                  size="small"
                  :checked="Boolean(board.archived)"
                  :loading="switchBusy.archive"
                  aria-label="切换暂缓跟进"
                  @change="handleToggleArchive"
                />
              </div>
            </div>
          </section>

          <!-- 4. 低频危险操作沉底 -->
          <div class="cd-aside-foot">
            <button
              type="button"
              class="cd-danger-link"
              @click="handlePutPool"
            >
              退回公海
            </button>
            <button
              v-if="canDeleteCustomer"
              type="button"
              class="cd-danger-link cd-danger-link--red"
              @click="handleDeleteCustomer"
            >
              删除客户
            </button>
          </div>
        </aside>

        <!-- ==================== 右栏：3个唯一主动作 + 阶段条 + 大面积沟通与背调 ==================== -->
        <div class="cd-main">
          <header class="cd-header cd-header--right">
            <div class="flex items-center justify-between gap-2">
              <!-- 仅保留 3 个不重复的核心动作 -->
              <div class="flex flex-wrap items-center gap-2">
                <Dropdown trigger="click" placement="bottomLeft">
                  <button type="button" class="cd-act cd-act--primary">
                    <IconifyIcon icon="lucide:message-circle" class="size-3.5" />
                    <span>联系客户</span>
                    <IconifyIcon icon="lucide:chevron-down" class="size-3 opacity-80" />
                  </button>
                  <template #overlay>
                    <Menu>
                      <MenuItem key="im" @click="jumpToIm">
                        <span class="inline-flex items-center gap-2">
                          <IconifyIcon icon="lucide:message-circle" class="size-3.5 text-[#0071E3]" />
                          发消息（WhatsApp / 社媒会话）
                        </span>
                      </MenuItem>
                      <MenuItem key="mail" @click="jumpToMail">
                        <span class="inline-flex items-center gap-2">
                          <IconifyIcon icon="lucide:mail" class="size-3.5 text-[#5856D6]" />
                          发邮件（{{ detail.email || '未填邮箱' }}）
                        </span>
                      </MenuItem>
                    </Menu>
                  </template>
                </Dropdown>

                <!-- 2.0 租户 AI 帮跟进（合并「AI 追单话术」与「去 AI 客户唤醒发信」） -->
                <Popover
                  v-if="aiHealth.configured"
                  :open="pitchOpen"
                  trigger="click"
                  placement="bottomLeft"
                  @open-change="openPitchPopover"
                >
                  <template #content>
                    <div class="w-80 p-1">
                      <div class="mb-1.5 flex items-center justify-between">
                        <span class="inline-flex items-center gap-1 text-[12px] font-bold text-[#7C3AED]">
                          <IconifyIcon icon="lucide:sparkles" class="size-3.5" />
                          AI 针对性追单话术（{{ stageMeta.label }}）
                        </span>
                        <button
                          type="button"
                          class="cursor-pointer border-0 bg-transparent p-0 text-[11px] font-medium text-[#0071E3] hover:underline"
                          :disabled="pitchLoading"
                          @click="handleGeneratePitch()"
                        >
                          {{ pitchLoading ? '生成中…' : '换一版' }}
                        </button>
                      </div>
                      <div v-if="pitchLoading && !pitchResult" class="py-6 text-center text-xs text-[#86868B]">
                        <Spin size="small" />
                        <div class="mt-1.5">正在结合客户背调与本厂赢单经验撰写…</div>
                      </div>
                      <template v-else-if="pitchResult">
                        <div
                          v-if="pitchResult.strategyNote"
                          class="mb-1.5 rounded-lg bg-[#FAF8FF] px-2.5 py-1.5 text-[11.5px] text-[#5B21B6]"
                        >
                          策略：{{ pitchResult.strategyNote }}
                        </div>
                        <div class="max-h-44 overflow-auto whitespace-pre-wrap rounded-xl border border-solid border-black/[0.06] bg-[#F9F9FB] p-2.5 text-[12.5px] leading-relaxed text-[#1D1D1F]">
                          {{ pitchResult.message }}
                        </div>
                        <div class="mt-2.5 flex items-center justify-between gap-1.5">
                          <button
                            type="button"
                            class="cd-mini-btn"
                            @click="copyText(pitchResult.message, '追单话术')"
                          >
                            复制话术
                          </button>
                          <div class="flex items-center gap-1.5">
                            <button
                              type="button"
                              class="cd-mini-btn"
                              @click="sendPitchViaMail"
                            >
                              带入邮件 ›
                            </button>
                            <button
                              type="button"
                              class="cd-mini-btn cd-mini-btn--primary"
                              @click="sendPitchViaIm"
                            >
                              带入会话 ›
                            </button>
                          </div>
                        </div>
                      </template>
                      <div class="mt-2.5 border-t border-black/[0.06] pt-2 text-right">
                        <button
                          type="button"
                          class="cursor-pointer border-0 bg-transparent p-0 text-[11.5px] font-medium text-[#7C3AED] hover:underline"
                          @click="
                            pitchOpen = false;
                            router.push({ path: '/v3/crm', query: { tab: 'salesmind', sub: 'wake' } });
                          "
                        >
                          去 AI 客户唤醒批量发信 ›
                        </button>
                      </div>
                    </div>
                  </template>
                  <button
                    type="button"
                    class="cd-act !border-[#8B5CF6]/25 !bg-[#FAF5FF] !text-[#7C3AED]"
                  >
                    <IconifyIcon icon="lucide:sparkles" class="size-3.5" />
                    <span>AI 帮跟进</span>
                  </button>
                </Popover>

                <button
                  type="button"
                  class="cd-act cd-act--green"
                  @click="emit('open-order-modal', detail)"
                >
                  <IconifyIcon icon="lucide:receipt" class="size-3.5" />
                  <span>登记订单</span>
                </button>
              </div>

              <div class="flex shrink-0 items-center gap-1">
                <span
                  v-if="positionLabel"
                  class="mr-1 text-[11.5px] font-medium tabular-nums text-[#636366]"
                >
                  {{ positionLabel }}
                </span>
                <Tooltip title="上一位客户 (↑)">
                  <button
                    type="button"
                    class="cd-icon-btn"
                    :disabled="!hasPrev"
                    aria-label="上一位客户"
                    @click="emit('prev')"
                  >
                    <IconifyIcon icon="lucide:chevron-up" class="size-4" />
                  </button>
                </Tooltip>
                <Tooltip title="下一位客户 (↓)">
                  <button
                    type="button"
                    class="cd-icon-btn"
                    :disabled="!hasNext"
                    aria-label="下一位客户"
                    @click="emit('next')"
                  >
                    <IconifyIcon icon="lucide:chevron-down" class="size-4" />
                  </button>
                </Tooltip>
                <button
                  type="button"
                  class="cd-icon-btn"
                  title="关闭"
                  aria-label="关闭客户详情抽屉"
                  @click="emit('update:open', false)"
                >
                  <IconifyIcon icon="lucide:x" class="size-4" />
                </button>
              </div>
            </div>

            <!-- 7 步可点击阶段进度条 -->
            <div class="cd-stage-track">
              <button
                v-for="(st, idx) in PIPELINE_STAGES"
                :key="st.value"
                type="button"
                class="cd-stage-step"
                :class="{
                  current: !board.archived && stageMeta.value === st.value,
                  passed: !board.archived && getStageOrder(stageMeta.value) > idx,
                }"
                :style="
                  !board.archived && stageMeta.value === st.value
                    ? { background: st.color, color: '#fff', borderColor: st.color }
                    : undefined
                "
                @click="handleStageSelect(st.value)"
              >
                <span class="cd-stage-idx">{{ idx + 1 }}</span>
                <span>{{ st.label }}</span>
              </button>
            </div>

            <!-- 轻量阶段建议条（支持最多 2 行折行 + 悬浮完整提示，不截断关键建议） -->
            <Tooltip
              v-if="nextStepGuide"
              :title="`${nextStepGuide.title} — ${nextStepGuide.desc}`"
            >
              <div
                class="cd-stage-tip"
                :class="`cd-stage-tip--${nextStepGuide.tone}`"
              >
                <IconifyIcon icon="lucide:lightbulb" class="mt-0.5 size-3.5 shrink-0 opacity-85" />
                <span class="line-clamp-2 min-w-0 flex-1 leading-snug">
                  <b>{{ nextStepGuide.title }}</b>：{{ nextStepGuide.desc }}
                </span>
                <button
                  v-if="canSuggestResearch"
                  type="button"
                  class="shrink-0 cursor-pointer border-0 bg-transparent p-0 text-[11.5px] font-semibold text-[#0071E3] hover:underline"
                  @click="handleTriggerResearch"
                >
                  一键 AI 背调 ›
                </button>
              </div>
            </Tooltip>
          </header>

          <!-- ==================== 右栏滚动主体区（直接进入 Tab 与聊天/背调） ==================== -->
          <div class="cd-scroll">

          <!-- 子页签切换器 -->
          <nav class="cd-subnav">
            <button
              type="button"
              class="cd-subtab"
              :class="{ on: subTab === 'timeline' }"
              @click="subTab = 'timeline'"
            >
              <span>跟进与聊天</span>
              <span class="cd-subcount">{{ unifiedStream.length }}</span>
            </button>
            <button
              type="button"
              class="cd-subtab"
              :class="{ on: subTab === 'research' }"
              @click="subTab = 'research'"
            >
              <span>AI 背调</span>
              <span
                v-if="latestResearch?.status === 'done'"
                class="size-1.5 rounded-full bg-[#34C759]"
              />
            </button>
            <button
              type="button"
              class="cd-subtab"
              :class="{ on: subTab === 'profile' }"
              @click="subTab = 'profile'"
            >
              <span>客户资料</span>
            </button>
            <button
              type="button"
              class="cd-subtab"
              :class="{ on: subTab === 'orders' }"
              @click="subTab = 'orders'"
            >
              <span>成交订单</span>
              <span v-if="customerOrders.length" class="cd-subcount">
                {{ customerOrders.length }}
              </span>
            </button>
          </nav>

          <!-- ========== Tab 1: 跟进与聊天 ========== -->
          <div v-if="subTab === 'timeline'" class="cd-tab-pane flex flex-col gap-3">
            <div class="cd-composer">
              <Input.TextArea
                v-model:value="followNote"
                :rows="2"
                placeholder="记一句本次沟通要点（如：已发报价单，客户反馈下周确认样品）…"
              />
              <div class="mt-2.5 flex flex-wrap items-center justify-between gap-2">
                <div class="flex flex-wrap items-center gap-1 text-[11.5px] text-[#6E6E73]">
                  <span>下次跟进提醒：</span>
                  <button
                    v-for="opt in [
                      { k: 'tmr', l: '明天' },
                      { k: '3d', l: '3天后' },
                      { k: 'mon', l: '下周一' },
                      { k: '2w', l: '两周后' },
                      { k: 'custom', l: '选日期' },
                    ]"
                    :key="opt.k"
                    type="button"
                    class="cd-date-pill"
                    :class="{ on: followQuickKey === opt.k }"
                    @click="followQuickKey = opt.k as any"
                  >
                    {{ opt.l }}
                  </button>
                  <DatePicker
                    v-if="followQuickKey === 'custom'"
                    v-model:value="followCustomDate"
                    size="small"
                    value-format="YYYY-MM-DD"
                    format="MM-DD"
                    :allow-clear="false"
                    class="w-28"
                  />
                </div>
                <button
                  type="button"
                  class="cd-act cd-act--primary"
                  :disabled="submittingFollow"
                  @click="handleAddFollowUp"
                >
                  <span>保存跟进</span>
                </button>
              </div>
            </div>

            <div class="flex items-center justify-between gap-2">
              <div class="flex flex-wrap gap-1">
                <button
                  v-for="f in [
                    { k: 'all', l: '全部记录' },
                    { k: 'message', l: `聊天与邮件 (${channelItems.length})` },
                    { k: 'followup', l: `跟进小记 (${followNoteCount})` },
                    { k: 'stage', l: `阶段变更 (${stageLogCount})` },
                  ]"
                  :key="f.k"
                  type="button"
                  class="cd-filter-chip"
                  :class="{ on: streamFilter === f.k }"
                  @click="streamFilter = f.k as any"
                >
                  {{ f.l }}
                </button>
              </div>
              <button
                type="button"
                class="cd-mini-btn"
                @click="loadTimeline(detail.id)"
              >
                刷新
              </button>
            </div>

            <Spin :spinning="timelineLoading">
              <Empty
                v-if="!timelineLoading && unifiedStream.length === 0"
                :image="Empty.PRESENTED_IMAGE_SIMPLE"
                :description="streamEmptyText"
              />
              <div v-else class="cd-stream">
                <div
                  v-for="item in unifiedStream"
                  :key="item.id"
                  class="cd-stream-item"
                >
                  <span
                    class="cd-stream-dot"
                    :class="
                      item.kind === 'followup'
                        ? 'bg-[#FF9500]'
                        : item.direction === 1
                          ? 'bg-[#34C759]'
                          : 'bg-[#0071E3]'
                    "
                  />
                  <div class="cd-stream-card">
                    <div class="flex flex-wrap items-center gap-1.5 text-[11.5px]">
                      <span
                        class="cd-stream-badge"
                        :class="
                          item.kind === 'followup'
                            ? item.stageLog
                              ? 'cd-stream-badge--blue'
                              : 'cd-stream-badge--amber'
                            : item.channel === 'mail'
                              ? 'cd-stream-badge--purple'
                              : 'cd-stream-badge--green'
                        "
                      >
                        {{ item.platformLabel }}
                      </span>
                      <span v-if="item.kind === 'message'" class="font-medium text-[#3A3A3C]">
                        {{ item.direction === 1 ? '客户发来' : item.ai ? 'AI 回复' : '我方发出' }}
                      </span>
                      <span v-else class="font-medium text-[#3A3A3C]">
                        {{ item.creator }}
                      </span>
                      <span class="tabular-nums text-[#86868B]">{{ fmtStreamTime(item.ts) }}</span>

                      <button
                        v-if="item.kind === 'message' && (item.conversationId || item.mailId)"
                        type="button"
                        class="ml-auto cursor-pointer border-none bg-transparent p-0 text-[11.5px] font-medium text-[#0071E3] hover:underline"
                        @click="jumpToMessageItem(item)"
                      >
                        {{ item.channel === 'mail' ? '查看邮件 ›' : '进入会话 ›' }}
                      </button>
                      <Popconfirm
                        v-else-if="item.kind === 'followup' && item.followupId"
                        :title="
                          item.stageLog
                            ? '删除这条阶段变更记录？'
                            : '确定删除这条跟进记录吗？'
                        "
                        ok-text="删除"
                        cancel-text="取消"
                        @confirm="handleDeleteFollowUp(item.followupId)"
                      >
                        <button
                          type="button"
                          class="ml-auto cursor-pointer border-none bg-transparent p-0 text-[11px] text-[#86868B] hover:text-[#FF3B30]"
                        >
                          删除
                        </button>
                      </Popconfirm>
                    </div>

                    <div v-if="item.subject" class="mt-1 text-[12.5px] font-semibold text-[#1D1D1F]">
                      主题：{{ cleanStreamText(item.subject) }}
                    </div>
                    <div
                      class="mt-1 whitespace-pre-wrap break-words text-[13px] leading-relaxed text-[#2C2C2E]"
                      :class="{
                        'line-clamp-4':
                          isLongStreamText(item.content) && !expandedStreamKeys[item.id],
                      }"
                    >
                      {{ cleanStreamText(item.content) }}
                    </div>
                    <button
                      v-if="isLongStreamText(item.content)"
                      type="button"
                      class="mt-1 cursor-pointer border-none bg-transparent p-0 text-[11.5px] font-semibold text-[#0071E3] hover:underline"
                      @click="toggleStreamExpand(item.id)"
                    >
                      {{ expandedStreamKeys[item.id] ? '收起内容 ▴' : '展开全文 ▾' }}
                    </button>
                    <div
                      v-if="item.nextTime && dayjs(item.nextTime).isValid()"
                      class="mt-1.5 text-[11px] text-[#0071E3]"
                    >
                      📅 预约下次跟进：{{ dayjs(item.nextTime).format('YYYY-MM-DD') }}
                    </div>
                  </div>
                </div>
              </div>
            </Spin>
          </div>

          <!-- ========== Tab 2: AI 背调 ========== -->
          <div v-else-if="subTab === 'research'" class="cd-tab-pane cd-card-box">
            <Spin :spinning="researchLoading">
              <div class="mb-3 flex items-center justify-between">
                <div>
                  <h4 class="m-0 text-[14px] font-bold text-[#1D1D1F]">
                    AI 买家背景调查
                  </h4>
                  <p class="m-0 text-[12px] text-[#86868B]">
                    分析官网与公开商业信息，识别终端品牌/贸易商身份与主营品类
                  </p>
                </div>
                <div class="flex gap-2">
                  <button
                    v-if="latestResearch?.status === 'done'"
                    type="button"
                    class="cd-act"
                    @click="handleApplyResearch"
                  >
                    <span>同步到资料</span>
                  </button>
                  <button
                    type="button"
                    class="cd-act cd-act--primary"
                    :disabled="researchRunning"
                    @click="handleTriggerResearch"
                  >
                    <IconifyIcon icon="lucide:sparkles" class="size-3.5" />
                    <span>
                      {{ researchRunning ? '分析中…' : latestResearch ? '重新背调' : '一键 AI 背调' }}
                    </span>
                  </button>
                </div>
              </div>

              <div v-if="researchRunning" class="rounded-xl bg-[#F0F7FF] p-4 text-[13px] text-[#0071E3]">
                正在检索客户官网与公开商业信息，预计 15~30 秒自动呈现结果…
              </div>

              <div
                v-else-if="latestResearch?.status === 'done' && latestResearch.report"
                class="flex flex-col gap-3"
              >
                <div class="rounded-xl bg-[#F8F8FA] p-3.5">
                  <div class="mb-1.5 flex flex-wrap items-center gap-2">
                    <span class="rounded-md bg-[#E8F2FF] px-2 py-0.5 text-[11.5px] font-semibold text-[#0071E3]">
                      {{ researchTypeLabel(latestResearch.report) }}
                    </span>
                    <span
                      v-if="latestResearch.report.scale"
                      class="rounded-md bg-[#F2F2F7] px-2 py-0.5 text-[11.5px] text-[#3A3A3C]"
                    >
                      规模：{{ latestResearch.report.scale }}
                    </span>
                  </div>
                  <p class="m-0 text-[13px] leading-relaxed text-[#2C2C2E]">
                    {{ latestResearch.report.summary || '已完成企业背调分析。' }}
                  </p>
                </div>

                <div class="grid grid-cols-2 gap-2.5">
                  <div
                    v-if="latestResearch.report.quoteAdvice"
                    class="rounded-xl border border-[#E5E5EA] p-3"
                  >
                    <div class="mb-1 text-[11.5px] font-bold text-[#0071E3]">💡 报价建议</div>
                    <div class="text-[12.5px] text-[#3A3A3C]">
                      {{ latestResearch.report.quoteAdvice }}
                    </div>
                  </div>
                  <div
                    v-if="latestResearch.report.paymentAdvice"
                    class="rounded-xl border border-[#E5E5EA] p-3"
                  >
                    <div class="mb-1 text-[11.5px] font-bold text-[#248A3D]">🛡️ 付款建议</div>
                    <div class="text-[12.5px] text-[#3A3A3C]">
                      {{ latestResearch.report.paymentAdvice }}
                    </div>
                  </div>
                </div>

                <div
                  v-if="latestResearch.report.talkingPoints?.length"
                  class="rounded-xl border border-[#E5E5EA] p-3"
                >
                  <div class="mb-1.5 text-[12px] font-bold text-[#1D1D1F]">🎯 沟通切入点</div>
                  <ul class="m-0 list-disc space-y-1 pl-4 text-[12.5px] text-[#3A3A3C]">
                    <li v-for="(tp, idx) in latestResearch.report.talkingPoints" :key="idx">
                      {{ tp }}
                    </li>
                  </ul>
                </div>
              </div>

              <Empty
                v-else
                :image="Empty.PRESENTED_IMAGE_SIMPLE"
                :description="
                  latestResearch?.status === 'failed'
                    ? `上次背调未完成：${latestResearch.reasonDetail || '请补充公司名或官网后重试'}`
                    : '点击右上角「一键 AI 背调」即可调查该买家背景'
                "
              />
            </Spin>
          </div>

          <!-- ========== Tab 3: 客户资料（主表单置顶清晰，备用联系人按需折叠） ========== -->
          <div v-else-if="subTab === 'profile'" class="cd-tab-pane flex flex-col gap-3">
            <div class="cd-card-box">
              <div class="grid grid-cols-2 gap-3">
                <div>
                  <label class="cd-lbl">客户姓名 / 称呼 *</label>
                  <Input
                    v-model:value="profileForm.name"
                    :status="profileErrors.name ? 'error' : undefined"
                    placeholder="客户姓名或称呼"
                    @input="profileErrors.name = ''"
                  />
                  <div v-if="profileErrors.name" class="mt-1 text-[11.5px] text-[#D70015]">
                    {{ profileErrors.name }}
                  </div>
                </div>
                <div>
                  <label class="cd-lbl">公司名称</label>
                  <Input v-model:value="profileForm.companyName" placeholder="海外公司名称" />
                </div>
                <div>
                  <label class="cd-lbl">国家 / 地区</label>
                  <Select
                    v-model:value="profileForm.countryCode"
                    show-search
                    allow-clear
                    option-filter-prop="label"
                    :options="COUNTRY_OPTIONS"
                    placeholder="选择国家/地区"
                    class="w-full"
                  />
                </div>
                <div>
                  <label class="cd-lbl">WhatsApp / 电话</label>
                  <Input
                    v-model:value="profileForm.whatsapp"
                    :status="profileErrors.whatsapp ? 'error' : undefined"
                    placeholder="+1 415 555 0199"
                    @input="profileErrors.whatsapp = ''"
                  />
                  <div v-if="profileErrors.whatsapp" class="mt-1 text-[11.5px] text-[#D70015]">
                    {{ profileErrors.whatsapp }}
                  </div>
                </div>
                <div>
                  <label class="cd-lbl">电子邮箱</label>
                  <Input
                    v-model:value="profileForm.email"
                    :status="profileErrors.email ? 'error' : undefined"
                    placeholder="buyer@company.com"
                    @input="profileErrors.email = ''"
                  />
                  <div v-if="profileErrors.email" class="mt-1 text-[11.5px] text-[#D70015]">
                    {{ profileErrors.email }}
                  </div>
                </div>
                <div>
                  <label class="cd-lbl">公司官网</label>
                  <Input v-model:value="profileForm.website" placeholder="https://www.example.com" />
                </div>
                <div>
                  <label class="cd-lbl">客户等级</label>
                  <Select
                    v-model:value="profileForm.level"
                    allow-clear
                    :options="levelOptions"
                    placeholder="选择等级"
                    class="w-full"
                  />
                </div>
                <div>
                  <label class="cd-lbl">线索来源</label>
                  <Select
                    v-model:value="profileForm.source"
                    allow-clear
                    :options="sourceOptions"
                    placeholder="选择线索来源"
                    class="w-full"
                  />
                </div>
                <div>
                  <label class="cd-lbl">需求产品</label>
                  <DemandProductSelect
                    v-model="profileForm.demandProductIds"
                    placeholder="搜索或选择需求产品"
                  />
                </div>
                <div>
                  <label class="cd-lbl">表单来源</label>
                  <Input
                    v-model:value="profileForm.formSource"
                    :maxlength="128"
                    placeholder="如：官网询盘表单 / 广交会"
                  />
                </div>
                <div>
                  <label class="cd-lbl">客户标签（多选）</label>
                  <TagOrNatureSelect
                    v-model="profileForm.tagIds"
                    kind="tag"
                    :options="tags"
                    placeholder="选择或创建客户标签"
                    @created="(item) => emit('tags-changed', item)"
                    @change="autoSaveTagsOrNature('tag')"
                  />
                </div>
                <div>
                  <label class="cd-lbl">客户性质（单选）</label>
                  <TagOrNatureSelect
                    v-model="profileForm.natureId"
                    kind="nature"
                    :options="natures"
                    placeholder="选择或创建客户性质"
                    @created="(item) => emit('natures-changed', item)"
                    @change="autoSaveTagsOrNature('nature')"
                  />
                </div>
                <div class="col-span-2">
                  <label class="cd-lbl">客户备注</label>
                  <Input.TextArea
                    v-model:value="profileForm.note"
                    :rows="3"
                    placeholder="记录客户采购偏好、账期习惯等备注…"
                  />
                </div>
              </div>

              <div class="mt-4 flex items-center justify-between border-t border-[#F2F2F7] pt-3">
                <span class="text-[11.5px] text-[#86868B]">
                  建档：{{ detail.createTime ? dayjs(detail.createTime).format('YYYY-MM-DD') : '—' }}
                  · 等级：{{ levelLabel(detail.level) }} · 来源：{{ sourceLabel(detail.source) }}
                </span>
                <button
                  type="button"
                  class="cd-act cd-act--primary"
                  :disabled="profileSaving"
                  @click="handleSaveProfile"
                >
                  <span>保存资料</span>
                </button>
              </div>
            </div>

            <!-- 同公司其他联系人（默认轻量化，不喧宾夺主） -->
            <div class="cd-card-box">
              <div class="flex items-center justify-between">
                <span class="text-[13px] font-bold text-[#1D1D1F]">
                  同公司其他联系人 {{ contacts.length ? `(${contacts.length})` : '' }}
                </span>
                <button
                  type="button"
                  class="cd-mini-btn"
                  @click="contactAddOpen = !contactAddOpen"
                >
                  {{ contactAddOpen ? '取消' : '+ 添加联系人' }}
                </button>
              </div>

              <div
                v-if="contactAddOpen"
                class="mt-2.5 rounded-xl bg-[#F5F5F7] p-3"
              >
                <div class="grid grid-cols-2 gap-2">
                  <Input
                    v-model:value="contactForm.name"
                    size="small"
                    placeholder="姓名 *"
                  />
                  <Input
                    v-model:value="contactForm.post"
                    size="small"
                    placeholder="职位（如采购、财务）"
                  />
                  <Input
                    v-model:value="contactForm.email"
                    size="small"
                    placeholder="邮箱"
                  />
                  <Input
                    v-model:value="contactForm.whatsapp"
                    size="small"
                    placeholder="WhatsApp / 电话"
                  />
                </div>
                <div class="mt-2 flex items-center justify-between">
                  <Checkbox v-model:checked="contactForm.master">
                    <span class="text-[12px] text-[#3A3A3C]">关键决策人</span>
                  </Checkbox>
                  <button
                    type="button"
                    class="cd-act cd-act--primary !h-7"
                    :disabled="contactSaving"
                    @click="handleCreateContact"
                  >
                    添加
                  </button>
                </div>
              </div>

              <div v-if="contacts.length" class="mt-2.5 grid grid-cols-2 gap-2">
                <div
                  v-for="ct in contacts"
                  :key="ct.id"
                  class="flex items-start justify-between rounded-xl border border-[#E5E5EA] p-2.5"
                >
                  <div class="min-w-0">
                    <div class="flex items-center gap-1.5">
                      <span class="truncate text-[13px] font-semibold text-[#1D1D1F]">
                        {{ ct.name }}
                      </span>
                      <span
                        v-if="ct.master"
                        class="rounded bg-[#FFF4E0] px-1.5 py-0.5 text-[10px] font-bold text-[#9A4400]"
                      >
                        决策人
                      </span>
                    </div>
                    <div v-if="ct.post" class="text-[11px] text-[#6E6E73]">
                      {{ ct.post }}
                    </div>
                    <div class="mt-1 flex flex-wrap gap-1.5 text-[11px] text-[#0071E3]">
                      <span
                        v-if="ct.email"
                        class="cursor-pointer truncate hover:underline"
                        @click="copyText(ct.email, '邮箱')"
                      >
                        {{ ct.email }}
                      </span>
                      <span
                        v-if="ct.wechat || ct.mobile"
                        class="cursor-pointer hover:underline"
                        @click="copyText(ct.wechat || ct.mobile, '号码')"
                      >
                        {{ ct.wechat || ct.mobile }}
                      </span>
                    </div>
                  </div>
                  <Popconfirm
                    title="确定移除该联系人？"
                    ok-text="移除"
                    cancel-text="取消"
                    @confirm="handleDeleteContact(ct.id)"
                  >
                    <button
                      type="button"
                      aria-label="移除该联系人"
                      title="移除该联系人"
                      class="cursor-pointer border-none bg-transparent p-1 text-[#636366] hover:text-[#D70015]"
                    >
                      <IconifyIcon icon="lucide:x" class="size-3.5" />
                    </button>
                  </Popconfirm>
                </div>
              </div>
            </div>
          </div>

          <!-- ========== Tab 4: 成交订单 ========== -->
          <div v-else class="cd-tab-pane cd-card-box">
            <div class="mb-3 flex items-center justify-between">
              <div>
                <div class="text-[14px] font-bold text-[#1D1D1F]">
                  成交订单（{{ customerOrders.length }} 笔）
                </div>
                <div v-if="customerOrders.length" class="text-[12px] font-semibold text-[#1E7E34]">
                  {{ totalOrderSummary }}
                </div>
              </div>
              <button
                type="button"
                class="cd-act cd-act--green"
                @click="emit('open-order-modal', detail)"
              >
                <IconifyIcon icon="lucide:plus" class="size-3.5" />
                <span>登记订单</span>
              </button>
            </div>

            <Spin :spinning="ordersLoading">
              <Empty
                v-if="!ordersLoading && customerOrders.length === 0"
                :image="Empty.PRESENTED_IMAGE_SIMPLE"
                description="暂未登记成交订单"
              />
              <div v-else class="flex flex-col gap-2">
                <div
                  v-for="ord in customerOrders"
                  :key="ord.id"
                  class="flex items-center justify-between gap-3 rounded-xl border border-[#E5E5EA] p-3 transition hover:border-[#0071E3]/40"
                >
                  <div class="min-w-0 flex-1">
                    <div class="truncate text-[13.5px] font-semibold text-[#1D1D1F]">
                      {{ ord.name || ord.no }}
                    </div>
                    <div class="mt-0.5 text-[11.5px] tabular-nums text-[#6E6E73]">
                      单号：{{ ord.no || '—' }} · 日期：{{
                        ord.orderDate ? dayjs(ord.orderDate).format('YYYY-MM-DD') : '—'
                      }}
                    </div>
                    <div v-if="ord.remark" class="mt-0.5 truncate text-[11.5px] text-[#86868B]">
                      {{ ord.remark.replace(/\[币种:[A-Z]{3}\]\s*\|?\s*/, '') }}
                    </div>
                  </div>
                  <div class="flex shrink-0 items-center gap-2.5">
                    <span class="text-[15px] font-bold tabular-nums text-[#1E7E34]">
                      {{
                        formatDealMoney(
                          ord.totalPrice,
                          ord.remark?.match(/\[币种:([A-Z]{3})\]/)?.[1] || board.currency,
                        )
                      }}
                    </span>
                    <button
                      type="button"
                      class="cd-mini-btn"
                      @click="emit('edit-order-modal', ord, detail)"
                    >
                      编辑
                    </button>
                    <Popconfirm
                      title="确定删除该笔订单？"
                      ok-text="删除"
                      cancel-text="取消"
                      @confirm="handleDeleteOrder(ord.id)"
                    >
                      <button
                        type="button"
                        class="cd-mini-btn !text-[#86868B] hover:!text-[#D70015]"
                      >
                        删除
                      </button>
                    </Popconfirm>
                  </div>
                </div>
              </div>
            </Spin>
          </div>
        </div>
        </div>
      </div>
    </Spin>

    <!-- 转交客户弹窗 -->
    <Modal
      v-model:open="transferModalOpen"
      title="转交客户负责人"
      :width="420"
      centered
      :confirm-loading="transferring"
      ok-text="确认转交"
      cancel-text="取消"
      wrap-class-name="ap-modal-sheet"
      @ok="handleConfirmTransfer"
    >
      <div class="py-2">
        <p class="mb-2 text-[12.5px] text-[#6E6E73]">
          将「{{ detail?.name }}」移交给其他业务同事跟进：
        </p>
        <Select
          v-model:value="transferTargetId"
          show-search
          option-filter-prop="label"
          placeholder="选择新的负责人"
          :options="simpleUsers.map((u) => ({ label: u.nickname, value: u.id }))"
          class="w-full"
        />
      </div>
    </Modal>
  </Drawer>
</template>

<style scoped>
.cd-spin-root {
  height: 100%;
}

.cd-shell {
  display: flex;
  flex-direction: column;
  height: calc(100vh - 0px);
  margin: -24px;
  background: #f5f5f7;
}

.cd-shell--split {
  flex-direction: row;
  overflow: hidden;
}

.cd-aside {
  display: flex;
  flex-direction: column;
  gap: 12px;
  width: 276px;
  flex-shrink: 0;
  padding: 16px 14px;
  overflow-y: auto;
  background: #fbfbfd;
  border-right: 0.5px solid rgb(60 60 67 / 12%);
}

.cd-aside-head {
  padding-bottom: 12px;
  border-bottom: 0.5px solid rgb(60 60 67 / 10%);
}

.cd-aside-card {
  padding: 12px;
  background: #fff;
  border: 0.5px solid rgb(60 60 67 / 10%);
  border-radius: 12px;
}

.cd-aside-kv {
  display: flex;
  flex-direction: column;
  gap: 2px;
  padding-bottom: 7px;
  border-bottom: 0.5px solid #f2f2f7;
}

.cd-aside-kv:last-child {
  padding-bottom: 0;
  border-bottom: none;
}

.cd-aside-k {
  font-size: 11px;
  color: #636366;
}

.cd-aside-v {
  font-size: 12px;
  line-height: 1.45;
  color: #1d1d1f;
  word-break: break-word;
}

.cd-aside-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding-top: 10px;
  margin-top: auto;
  border-top: 0.5px solid rgb(60 60 67 / 10%);
}

.cd-danger-link {
  padding: 0;
  font-size: 12px;
  font-weight: 500;
  color: #636366;
  cursor: pointer;
  background: transparent;
  border: none;
}

.cd-danger-link:hover {
  color: #d70015;
}

.cd-danger-link--red {
  color: #d70015;
}

.cd-danger-link--red:hover {
  text-decoration: underline;
}

.cd-main {
  display: flex;
  flex: 1;
  flex-direction: column;
  min-width: 0;
  height: 100%;
  background: #f5f5f7;
}

.cd-header {
  flex-shrink: 0;
  padding: 14px 18px 12px;
  background: rgb(255 255 255 / 94%);
  backdrop-filter: blur(22px);
  border-bottom: 0.5px solid rgb(60 60 67 / 12%);
}

.cd-stage-tip {
  display: flex;
  gap: 8px;
  align-items: center;
  padding: 6px 10px;
  margin-top: 9px;
  font-size: 11.5px;
  color: #48484a;
  background: #f2f7ff;
  border-radius: 8px;
}

.cd-stage-tip--urgent {
  color: #b42318;
  background: #fff3f2;
}

.cd-stage-tip--amber {
  color: #9a5b00;
  background: #fff8e6;
}

.cd-stage-tip--purple {
  color: #5b21b6;
  background: #f5f1ff;
}

.cd-stage-tip--green {
  color: #1f7a34;
  background: #eefaf1;
}

@media (max-width: 820px) {
  .cd-shell--split {
    flex-direction: column;
    overflow-y: auto;
  }

  .cd-aside {
    width: 100%;
    border-right: none;
    border-bottom: 0.5px solid rgb(60 60 67 / 12%);
  }
}

.cd-remind-pill {
  display: inline-flex;
  gap: 6px;
  align-items: center;
  height: 30px;
  padding: 0 10px;
  font-size: 12px;
  font-weight: 600;
  color: #3a3a3c;
  cursor: pointer;
  background: #f2f2f7;
  border: 0.5px solid rgb(60 60 67 / 10%);
  border-radius: 8px;
  transition: all 0.28s cubic-bezier(0.32, 0.72, 0, 1);
}

.cd-remind-pill:hover {
  color: #0071e3;
  background: #e8f2ff;
  border-color: rgb(0 113 227 / 28%);
}

.cd-remind-pill--red {
  color: #d70015;
  background: #ffeceb;
  border-color: rgb(215 0 21 / 20%);
}

.cd-remind-pill--amber {
  color: #9a4400;
  background: #fff4e0;
  border-color: rgb(255 149 0 / 28%);
}

.cd-remind-pill--blue {
  color: #0071e3;
  background: #e8f2ff;
  border-color: rgb(0 113 227 / 22%);
}

.cd-shell button:focus-visible {
  outline: 2px solid #0071e3;
  outline-offset: 2px;
}

.cd-avatar {
  display: inline-flex;
  flex-shrink: 0;
  align-items: center;
  justify-content: center;
  width: 42px;
  height: 42px;
  font-size: 17px;
  font-weight: 700;
  color: #fff;
  border-radius: 12px;
  box-shadow: 0 4px 12px rgb(0 0 0 / 10%);
}

.cd-star-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 24px;
  height: 24px;
  color: #c7c7cc;
  cursor: pointer;
  background: transparent;
  border: none;
  border-radius: 6px;
  transition: all 0.15s ease;
}

.cd-star-btn.on,
.cd-star-btn:hover {
  color: #ff9500;
}

.cd-level-pill {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 24px;
  height: 22px;
  padding: 0 7px;
  font-size: 11.5px;
  font-weight: 600;
  color: #6e6e73;
  cursor: pointer;
  background: #fff;
  border: 1px solid rgb(0 0 0 / 8%);
  border-radius: 999px;
  transition: all 0.14s ease;
}

.cd-level-pill:hover {
  color: #b25e00;
  border-color: rgb(178 94 0 / 35%);
}

.cd-level-pill.on {
  color: #b25e00;
  background: #fff4e0;
  border-color: #f5b942;
}

.cd-clock-chip {
  display: inline-flex;
  gap: 4px;
  align-items: center;
  padding: 1px 8px;
  font-size: 11.5px;
  color: #3a3a3c;
  background: #f2f2f7;
  border-radius: 999px;
}

.cd-clock-chip.is-day {
  color: #1e7e34;
  background: #eaf9ee;
}

.cd-copy-pill {
  display: inline-flex;
  gap: 4px;
  align-items: center;
  padding: 1px 7px;
  font-size: 11px;
  color: #48484a;
  cursor: pointer;
  background: #f2f2f7;
  border: none;
  border-radius: 999px;
  transition: all 0.14s ease;
}

.cd-copy-pill:hover {
  color: #0071e3;
  background: #e8f2ff;
}

.cd-icon-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 28px;
  height: 28px;
  color: #6e6e73;
  cursor: pointer;
  background: rgb(118 118 128 / 10%);
  border: none;
  border-radius: 8px;
  transition: all 0.15s ease;
}

.cd-icon-btn:hover:not(:disabled) {
  color: #1d1d1f;
  background: rgb(118 118 128 / 18%);
}

.cd-icon-btn:disabled {
  cursor: not-allowed;
  opacity: 0.35;
}

.cd-collision-alert {
  display: flex;
  gap: 8px;
  align-items: center;
  padding: 7px 11px;
  margin-top: 10px;
  font-size: 12px;
  font-weight: 500;
  color: #c93400;
  background: #fff2ed;
  border: 0.5px solid rgb(255 59 48 / 22%);
  border-radius: 9px;
}

.cd-act {
  display: inline-flex;
  gap: 5px;
  align-items: center;
  height: 30px;
  padding: 0 11px;
  font-size: 12px;
  font-weight: 600;
  color: #3a3a3c;
  cursor: pointer;
  background: #f2f2f7;
  border: none;
  border-radius: 8px;
  transition: all 0.15s ease;
}

.cd-act:hover {
  background: #e5e5ea;
}

.cd-act--primary {
  color: #fff;
  background: #0071e3;
}

.cd-act--primary:hover {
  background: #0077ed;
}

.cd-act--green {
  color: #1e7e34;
  background: #eaf9ee;
}

.cd-act--green:hover {
  background: #d6f5df;
}

.cd-quick-day {
  height: 26px;
  font-size: 11.5px;
  font-weight: 600;
  color: #3a3a3c;
  cursor: pointer;
  background: #f2f2f7;
  border: none;
  border-radius: 6px;
}

.cd-quick-day:hover:not(:disabled) {
  color: #0071e3;
  background: #e8f2ff;
}

.cd-stage-track {
  display: grid;
  grid-template-columns: repeat(6, minmax(0, 1fr));
  gap: 5px;
  margin-top: 12px;
}

.cd-stage-step {
  display: inline-flex;
  gap: 4px;
  align-items: center;
  justify-content: center;
  height: 30px;
  padding: 0 6px;
  font-size: 11.5px;
  font-weight: 600;
  color: #636366;
  cursor: pointer;
  background: #f2f2f7;
  border: 1px solid transparent;
  border-radius: 8px;
  transition:
    color 0.22s cubic-bezier(0.16, 1, 0.3, 1),
    background-color 0.22s cubic-bezier(0.16, 1, 0.3, 1),
    border-color 0.22s cubic-bezier(0.16, 1, 0.3, 1),
    transform 0.14s cubic-bezier(0.16, 1, 0.3, 1);
}

.cd-stage-step:hover {
  color: #1d1d1f;
  background: #e5e5ea;
}

.cd-stage-step.passed {
  color: #0071e3;
  background: #eef5ff;
}

.cd-stage-idx {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 15px;
  height: 15px;
  font-size: 10px;
  background: rgb(0 0 0 / 8%);
  border-radius: 999px;
}

.cd-stage-step.current .cd-stage-idx {
  background: rgb(255 255 255 / 26%);
}

.cd-scroll {
  display: flex;
  flex: 1;
  flex-direction: column;
  gap: 12px;
  min-height: 0;
  padding: 14px 22px 28px;
  overflow-y: auto;
}

.cd-mini-btn {
  padding: 3px 9px;
  font-size: 11.5px;
  font-weight: 600;
  color: #3a3a3c;
  cursor: pointer;
  background: #f2f2f7;
  border: none;
  border-radius: 6px;
  transition:
    background-color 0.14s ease,
    transform 0.12s cubic-bezier(0.16, 1, 0.3, 1);
}

.cd-mini-btn--primary {
  color: #fff;
  background: #0071e3;
}

.cd-subnav {
  display: inline-flex;
  gap: 4px;
  align-self: flex-start;
  padding: 3.5px;
  background: rgb(118 118 128 / 10%);
  border-radius: 11px;
}

.cd-subtab {
  display: inline-flex;
  gap: 5px;
  align-items: center;
  height: 30px;
  padding: 0 12px;
  font-size: 12px;
  font-weight: 600;
  color: #6e6e73;
  cursor: pointer;
  background: transparent;
  border: none;
  border-radius: 8px;
  transition: all 0.15s ease;
}

.cd-subtab.on {
  color: #1d1d1f;
  background: #fff;
  box-shadow: 0 1px 3px rgb(0 0 0 / 8%);
}

.cd-subcount {
  padding: 0 5px;
  font-size: 10.5px;
  color: #6e6e73;
  background: #f2f2f7;
  border-radius: 999px;
}

.cd-composer {
  padding: 12px;
  background: #fff;
  border: 0.5px solid rgb(60 60 67 / 10%);
  border-radius: 14px;
}

.cd-date-pill {
  padding: 2px 8px;
  font-size: 11px;
  font-weight: 500;
  color: #6e6e73;
  cursor: pointer;
  background: #f2f2f7;
  border: none;
  border-radius: 6px;
}

.cd-date-pill.on {
  font-weight: 600;
  color: #0071e3;
  background: #e8f2ff;
}

.cd-filter-chip {
  padding: 3px 10px;
  font-size: 11.5px;
  font-weight: 600;
  color: #6e6e73;
  cursor: pointer;
  background: transparent;
  border: none;
  border-radius: 999px;
}

.cd-filter-chip.on {
  color: #0071e3;
  background: #e8f2ff;
}

.cd-stream {
  position: relative;
  display: flex;
  flex-direction: column;
  gap: 9px;
  padding-left: 16px;
}

.cd-stream::before {
  position: absolute;
  top: 8px;
  bottom: 8px;
  left: 5px;
  width: 1.5px;
  content: '';
  background: rgb(60 60 67 / 10%);
}

.cd-stream-item {
  position: relative;
}

.cd-stream-dot {
  position: absolute;
  top: 13px;
  left: -14.5px;
  width: 8px;
  height: 8px;
  border: 2px solid #f5f5f7;
  border-radius: 999px;
}

.cd-stream-card {
  padding: 10px 13px;
  background: #fff;
  border: 0.5px solid rgb(60 60 67 / 9%);
  border-radius: 12px;
}

.cd-stream-badge {
  padding: 1px 7px;
  font-size: 10.5px;
  font-weight: 600;
  border-radius: 5px;
}

.cd-stream-badge--green {
  color: #1e7e34;
  background: #eaf9ee;
}

.cd-stream-badge--purple {
  color: #5856d6;
  background: #ededfc;
}

.cd-stream-badge--amber {
  color: #b25000;
  background: #fff4e0;
}

.cd-stream-badge--blue {
  color: #0055b3;
  background: #e8f2ff;
}

.cd-card-box {
  padding: 16px;
  background: #fff;
  border: 0.5px solid rgb(60 60 67 / 10%);
  border-radius: 14px;
}

.cd-lbl {
  display: block;
  margin-bottom: 4px;
  font-size: 11.5px;
  font-weight: 600;
  color: #636366;
}

.cd-subtab,
.cd-subcount,
.cd-date-pill,
.cd-filter-chip,
.cd-icon-btn {
  color: #636366;
}

.cd-shell ::selection {
  color: #1d1d1f;
  background: rgb(0 113 227 / 16%);
}

.cd-aside::-webkit-scrollbar,
.cd-scroll::-webkit-scrollbar {
  width: 6px;
}

.cd-aside::-webkit-scrollbar-track,
.cd-scroll::-webkit-scrollbar-track {
  background: transparent;
}

.cd-aside::-webkit-scrollbar-thumb,
.cd-scroll::-webkit-scrollbar-thumb {
  background: rgb(60 60 67 / 18%);
  border-radius: 999px;
}

.cd-aside::-webkit-scrollbar-thumb:hover,
.cd-scroll::-webkit-scrollbar-thumb:hover {
  background: rgb(60 60 67 / 32%);
}

.cd-tab-pane {
  animation: cdTabIn 0.2s cubic-bezier(0.16, 1, 0.3, 1);
}

.cd-act:active,
.cd-stage-step:active,
.cd-remind-pill:active,
.cd-icon-btn:active:not(:disabled),
.cd-subtab:active,
.cd-mini-btn:active {
  transform: scale(0.97);
}

@keyframes cdTabIn {
  from {
    opacity: 0;
    transform: translateY(4px);
  }
  to {
    opacity: 1;
    transform: translateY(0);
  }
}

@media (prefers-reduced-motion: reduce) {
  .cd-tab-pane {
    animation: none;
  }

  .cd-act:active,
  .cd-stage-step:active,
  .cd-remind-pill:active,
  .cd-icon-btn:active:not(:disabled),
  .cd-subtab:active,
  .cd-mini-btn:active {
    transform: none;
  }
}
</style>
