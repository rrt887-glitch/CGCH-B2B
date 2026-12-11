<script lang="ts" setup>
/**
 * 📥 灵动待甄别来信抽屉（完整呈现 AI 初筛 / 背调 / 来信全文，零半截字裁切）：
 * - 修复 CSS padding 与 -webkit-line-clamp 同元素导致的“第三行文字被削半截”问题
 * - 将「最新来信原文」、「AI 识别采购需求」与「AI 初筛/背调及档案备注」分开独立展示，绝不互相遮盖
 * - 支持单卡片「展开全文 ▾ / 收起 ▴」（展开时同步自动拉取关联 AI 深度背调报告）以及顶部「一键展开全部内容」
 * - 支持管理员「立项进新询盘」与「立项并指派成员 ▾」一步到位
 */
import type { ChannelResearchApi } from '#/api/channel/research';

import {
  computed,
  onBeforeUnmount,
  onMounted,
  reactive,
  ref,
  watch,
} from 'vue';

import { IconifyIcon } from '@vben/icons';
import { useUserStore } from '@vben/stores';

import {
  Drawer,
  Empty,
  Input,
  message,
  Modal,
  Popconfirm,
  Popover,
  Select,
  Spin,
} from 'ant-design-vue';
import dayjs from 'dayjs';

import { assistRescreenClues } from '#/api/channel/ai';
import { getResearch, getResearchPage } from '#/api/channel/research';
import { deleteClue, getClue, getCluePage, transformClue } from '#/api/crm/clue';
import { transferCustomer, updateCustomerStage } from '#/api/crm/customer';
import { getSimpleUserList } from '#/api/system/user';
import { getWaAccountList } from '#/api/channel/whatsapp';

import { digitsOf, isOwnNumber } from './triage-own-number';
import {
  countryName,
  crmAvatarBg,
  crmInitial,
  sourceLabel,
} from '#/views/cgch/v3/crm/components/shared';

import {
  countryFlag,
  getBuyerLocalClock,
  parseDealBoard,
} from './deal-meta';
import {
  cleanTriagePreview,
  clueActivityTime,
  distinctClueNote,
} from './triage-note';

const props = defineProps<{
  open: boolean;
}>();

const emit = defineEmits<{
  'count-change': [count: number];
  promoted: [customerId?: number];
  'update:open': [val: boolean];
}>();

const userStore = useUserStore();
const myUserId = computed(() => userStore.userInfo?.id);

const loading = ref(false);
const loadError = ref(false);
/** 服务端未转化来信总数（列表最多只拉 100 条，角标不能只按列表长度算） */
const totalCount = ref(0);
const actingId = ref<null | number>(null);
/** '' 空闲；'promote' 批量立项中；'ignore' 批量忽略中；'rescreen' AI 清洗复筛中 */
const batchActing = ref<'' | 'ignore' | 'promote' | 'rescreen'>('');
/** 意向筛选标签 */
const intentFilter = ref<'all' | 'inquiry' | 'spam' | 'uncertain'>('all');
/** 批量立项进度：立项要逐条走 AI/建客户，可能比较久，按钮上显示 n/m */
const batchDone = ref(0);
const batchTotal = ref(0);
const keyword = ref('');
const rawList = ref<any[]>([]);

// 全文展开控制：支持全局一键全展开 + 单条独立展开，以及关联 AI 背调报告按需加载
const expandAll = ref(false);
const expandedIds = reactive<Record<number, boolean>>({});
const clueResearchMap = reactive<
  Record<number, ChannelResearchApi.Research | null>
>({});
const clueResearchLoading = reactive<Record<number, boolean>>({});

// 团队成员列表 & 顶部默认指派负责人
const users = ref<{ id: number; nickname: string }[]>([]);
const defaultAssigneeId = ref<number | undefined>(undefined);
const assignPopId = ref<null | number>(null);

const userOptions = computed(() => [
  { label: '默认归属自己（不转派）', value: 0 },
  ...users.value.map((u) => ({
    label: `指派给：${u.nickname}`,
    value: u.id,
  })),
]);

/**
 * 本公司已接入的 WhatsApp 号码（含国家码），用于过滤「同事之间互发消息」被误建的待甄别线索。
 * 后端已经拦截新的内部对话，这里兜底历史遗留数据（LEAD-01）。
 */
const ownNumberDigits = ref<Set<string>>(new Set());

const untransformed = computed(() =>
  rawList.value.filter(
    (item) =>
      !item.transformStatus &&
      !isOwnNumber(
        [item.whatsapp, item.mobile, item.telephone],
        ownNumberDigits.value,
      ),
  ),
);

const intentCounts = computed(() => {
  let inquiry = 0;
  let uncertain = 0;
  let spam = 0;
  for (const item of untransformed.value) {
    const tag = screenTag(item);
    if (tag === 'inquiry') inquiry++;
    else if (tag === 'spam') spam++;
    else uncertain++;
  }
  return { all: untransformed.value.length, inquiry, uncertain, spam };
});

const filteredList = computed(() => {
  const q = keyword.value.trim().toLowerCase();
  return untransformed.value.filter((item) => {
    if (intentFilter.value !== 'all') {
      const tag = screenTag(item);
      if (intentFilter.value === 'inquiry' && tag !== 'inquiry') return false;
      if (intentFilter.value === 'spam' && tag !== 'spam') return false;
      if (
        intentFilter.value === 'uncertain' &&
        tag === 'inquiry'
      ) {
        return false;
      }
      if (
        intentFilter.value === 'uncertain' &&
        tag === 'spam'
      ) {
        return false;
      }
    }
    if (!q) return true;
    return [
      item.name,
      item.companyName,
      item.email,
      item.whatsapp,
      item.mobile,
      item.telephone,
      item.ownerUserName,
      item.contactLastContent,
      item.remark,
    ]
      .filter(Boolean)
      .some((v) => String(v).toLowerCase().includes(q));
  });
});

/** 当前筛选结果里 AI 已判定为推销/系统通知的条数，批量立项前要提醒 */
const spamCount = computed(
  () => filteredList.value.filter((x) => screenTag(x) === 'spam').length,
);

/** 批量立项确认框的补充说明：垃圾信提醒 + 条数多时提前告知会慢 */
const bulkPromoteDescription = computed(() => {
  const parts: string[] = [];
  if (spamCount.value) {
    parts.push(
      `其中 ${spamCount.value} 条被 AI 判为疑似推销/系统通知，建议先忽略这些再立项。`,
    );
  }
  if (filteredList.value.length > 10) {
    parts.push(
      `将逐条处理 ${filteredList.value.length} 条，可能需要一点时间，请保持页面打开。`,
    );
  }
  return parts.join(' ') || undefined;
});

/** 计数文案：超过 100 条时明确说清「总数」和「当前只加载了最近多少条」 */
const countText = computed(() => {
  const loaded = untransformed.value.length;
  const total = totalCount.value;
  const truncated = total > loaded;
  if (keyword.value.trim()) {
    return `共筛选出 ${filteredList.value.length} 条待确认来信${
      truncated ? `（当前仅加载最近 ${loaded} 条，共 ${total} 条）` : ''
    }`;
  }
  if (truncated) {
    return `共 ${total} 条待确认来信，当前显示最近 ${loaded} 条`;
  }
  return `共 ${filteredList.value.length} 条待确认来信`;
});

/** 批量处理完当前搜索结果后，如果已经一条不剩，就自动清空搜索看剩余队列 */
function clearSearchIfEmpty() {
  if (keyword.value.trim() && filteredList.value.length === 0) {
    keyword.value = '';
  }
}

function isCardExpanded(idOrItem: any): boolean {
  const id = typeof idOrItem === 'object' ? idOrItem?.id : idOrItem;
  return expandAll.value || Boolean(expandedIds[id]);
}

async function fetchClueResearchIfNeeded(clueId: number) {
  if (clueId in clueResearchMap || clueResearchLoading[clueId]) return;
  clueResearchLoading[clueId] = true;
  try {
    const pageRes = await getResearchPage({
      pageNo: 1,
      pageSize: 1,
      clueId,
    } as any).catch(() => ({ list: [] as ChannelResearchApi.Research[] }));
    const first = pageRes?.list?.[0];
    if (first?.id) {
      clueResearchMap[clueId] = await getResearch(first.id).catch(() => first);
    } else {
      clueResearchMap[clueId] = null;
    }
  } finally {
    clueResearchLoading[clueId] = false;
  }
}

function toggleCardExpand(item: any) {
  if (expandAll.value) {
    // 若全局处于展开态，点击收起时退回到单条控制
    expandAll.value = false;
    for (const row of filteredList.value) {
      expandedIds[row.id] = row.id !== item.id;
    }
    return;
  }
  const next = !expandedIds[item.id];
  expandedIds[item.id] = next;
  if (next) {
    void fetchClueResearchIfNeeded(item.id);
  }
}

function toggleExpandAll() {
  expandAll.value = !expandAll.value;
  if (expandAll.value) {
    for (const row of filteredList.value.slice(0, 15)) {
      void fetchClueResearchIfNeeded(row.id);
    }
  }
}

/** 判断某条来信可见的文本是否较长（需要显示「展开全文」按钮） */
function hasLongContent(item: any): boolean {
  const note = distinctClueNote(item);
  const msg = String(item.contactLastContent || '').trim();
  const combinedLen = note.length + msg.length;
  const lineCount =
    (note ? note.split(/\r?\n/).length : 0) +
    (msg ? msg.split(/\r?\n/).length : 0);
  return combinedLen > 85 || lineCount > 3;
}

/** AI 初筛标签：inquiry / spam / uncertain / 未标注 */
function screenTag(item: any) {
  return parseDealBoard(item.remark).screeningTag;
}

/** AI 初筛结构化报告（结论 + 分类 + 依据 + 跟进建议） */
function screeningReport(item: any) {
  return parseDealBoard(item.remark).screeningReport;
}

/** 清理后的来信原文预览 */
function cleanPreview(item: any): string {
  return cleanTriagePreview(item.contactLastContent);
}

async function ensureUsers() {
  if (users.value.length) return;
  users.value = ((await getSimpleUserList().catch(() => [])) as any[]) || [];
}

async function loadTriage() {
  loading.value = true;
  loadError.value = false;
  try {
    const res: any = await getCluePage({
      pageNo: 1,
      pageSize: 100,
      transformStatus: false,
    } as any);
    const list = (res?.list ?? []).filter((r: any) => !r.transformStatus);
    // 有新来信的旧线索要浮到最上面，不能一直按建档时间排在后面
    rawList.value = [...list].sort(
      (a: any, b: any) => clueActivityTime(b) - clueActivityTime(a),
    );
    totalCount.value = Number(res?.total) || list.length;
    emit('count-change', totalCount.value);
  } catch {
    rawList.value = [];
    totalCount.value = 0;
    loadError.value = true;
    emit('count-change', 0);
  } finally {
    loading.value = false;
  }
}

async function promoteSingleClue(
  clue: any,
  targetOwnerId?: number,
): Promise<number | undefined> {
  await transformClue(clue.id);
  const freshClue = await getClue(clue.id).catch(() => null);
  const customerId = freshClue?.customerId;
  if (customerId) {
    await updateCustomerStage(customerId, 1).catch(() => undefined);
    if (
      targetOwnerId &&
      targetOwnerId > 0 &&
      targetOwnerId !== myUserId.value
    ) {
      try {
        await transferCustomer({
          id: customerId,
          newOwnerUserId: targetOwnerId,
        } as any);
      } catch {
        message.warning('客户已立项创建，但自动转交负责人失败（当前仍归属您名下），请稍后手动转交');
      }
    }
  }
  return customerId;
}

/**
 * 立项是「创建正式客户 + 出池」的不可逆操作，误点代价高：
 * 浮窗里选人后也用 Modal 二次确认，和「全部立项」保持一致（TRIAGE-01）。
 */
function confirmPromote(item: any, userId?: number, nickname?: string) {
  // 先收起「立项并指派」浮窗，取消确认框时不会留下一个开着的指派菜单
  assignPopId.value = null;
  const spam = screenTag(item) === 'spam';
  Modal.confirm({
    title: spam
      ? `AI 判为疑似推销，仍要立项并派给「${nickname}」？`
      : nickname
        ? `立项并派给「${nickname}」？`
        : '立项进「新询盘」？',
    content: spam
      ? '如确认是真实采购再继续；否则建议点「忽略」。'
      : '会创建正式客户并把它移出待甄别池。',
    okText: spam ? '仍要立项' : '立项',
    cancelText: '取消',
    onOk: () => handlePromote(item, userId),
  });
}

async function handlePromote(clue: any, explicitOwnerId?: number) {
  if (actingId.value || batchActing.value) return;
  actingId.value = clue.id;
  assignPopId.value = null;
  const targetOwner =
    explicitOwnerId ?? (defaultAssigneeId.value || undefined);
  try {
    const customerId = await promoteSingleClue(clue, targetOwner);
    rawList.value = rawList.value.filter((c) => c.id !== clue.id);
    totalCount.value = Math.max(0, totalCount.value - 1);
    emit('count-change', totalCount.value);
    const targetName = targetOwner
      ? users.value.find((u) => u.id === targetOwner)?.nickname
      : undefined;
    message.success(
      targetName
        ? `已将「${clue.name}」立项并指派给 ${targetName}`
        : `已将「${clue.name}」立项至 ① 新询盘`,
    );
    emit(
      'promoted',
      targetOwner && targetOwner !== myUserId.value ? undefined : customerId,
    );
  } finally {
    actingId.value = null;
  }
}

async function handleIgnore(clue: any) {
  if (actingId.value || batchActing.value) return;
  actingId.value = clue.id;
  try {
    await deleteClue(clue.id);
    rawList.value = rawList.value.filter((c) => c.id !== clue.id);
    totalCount.value = Math.max(0, totalCount.value - 1);
    emit('count-change', totalCount.value);
    message.success('已忽略并移除该条来信');
  } finally {
    actingId.value = null;
  }
}

async function handlePromoteAll() {
  if (batchActing.value || actingId.value) return;
  const targets = [...filteredList.value];
  if (!targets.length) return;
  batchActing.value = 'promote';
  batchDone.value = 0;
  batchTotal.value = targets.length;
  const targetOwner = defaultAssigneeId.value || undefined;
  let ok = 0;
  let failed = 0;
  try {
    for (const c of targets) {
      try {
        await promoteSingleClue(c, targetOwner);
        ok++;
      } catch {
        failed++;
      } finally {
        batchDone.value++;
      }
    }
    const targetName = targetOwner
      ? users.value.find((u) => u.id === targetOwner)?.nickname
      : undefined;
    message.success(
      `${targetName ? `已批量立项 ${ok} 条并统一指派给 ${targetName}` : `已批量立项 ${ok} 条记录进入「新询盘」`}${
        failed ? `；${failed} 条失败，已保留在列表中` : ''
      }`,
    );
    await loadTriage();
    clearSearchIfEmpty();
    emit('promoted');
  } finally {
    batchActing.value = '';
    batchDone.value = 0;
    batchTotal.value = 0;
  }
}

/** AI 一键复筛并自动清理营销/通知/垃圾信，为保留线索补全结构化初筛报告与跟进建议 */
async function handleRescreenClues() {
  if (batchActing.value || actingId.value) return;
  batchActing.value = 'rescreen';
  try {
    const res = await assistRescreenClues(true);
    const filtered = res?.filteredCount ?? 0;
    const updated = res?.updatedCount ?? 0;
    const scanned = res?.totalScanned ?? 0;
    const aiNote = res?.aiConfigured
      ? `（AI 复筛 ${res.aiCalls} 条）`
      : '（规则引擎复筛，配置租户大模型后效果更佳）';
    if (filtered > 0 || updated > 0) {
      message.success(
        `已完成 ${scanned} 条复筛${aiNote}：自动清理 ${filtered} 条营销/通知垃圾信，更新 ${updated} 条初筛报告与建议`,
        6,
      );
    } else {
      message.info(`已扫描 ${scanned} 条来信，未发现需要清理的营销/通知记录`);
    }
    intentFilter.value = 'all';
    await loadTriage();
    clearSearchIfEmpty();
  } catch {
    message.error('AI 复筛执行失败，请稍后重试');
  } finally {
    batchActing.value = '';
  }
}

/** 批量忽略：把当前筛选结果里的来信一次性删除，适合清理营销/系统通知 */
async function handleIgnoreAll() {
  if (batchActing.value || actingId.value) return;
  const targets = [...filteredList.value];
  if (!targets.length) return;
  batchActing.value = 'ignore';
  try {
    // 忽略只是逐条删除，按 8 条一批并发，既快又不至于一次打爆后端
    const results: PromiseSettledResult<unknown>[] = [];
    for (let i = 0; i < targets.length; i += 8) {
      results.push(
        ...(await Promise.allSettled(
          targets.slice(i, i + 8).map((c) => deleteClue(c.id)),
        )),
      );
    }
    const ok = results.filter((r) => r.status === 'fulfilled').length;
    const failed = results.length - ok;
    message.success(
      `已忽略 ${ok} 条来信${failed ? `；${failed} 条失败，已保留在列表中` : ''}`,
    );
    await loadTriage();
    clearSearchIfEmpty();
  } finally {
    batchActing.value = '';
  }
}

function fmtRelative(v?: number | string) {
  if (!v) return '';
  const d = dayjs(v);
  if (!d.isValid()) return '';
  const hours = dayjs().diff(d, 'hour');
  if (hours < 1) return '刚刚';
  if (hours < 24) return `${hours} 小时前`;
  const days = dayjs().diff(d, 'day');
  if (days < 30) return `${days} 天前`;
  return d.format('MM-DD');
}

watch(
  () => props.open,
  (isOpen) => {
    if (isOpen) {
      void ensureUsers();
      void loadTriage();
    }
  },
);

/** 抽屉里可能同时开着 Popconfirm/Popover/Select/Modal，Esc 只关浮层 */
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
  if (!props.open || e.key !== 'Escape') return;
  // 指派浮窗默认不响应 Esc，先收起它，不要连带关掉整个抽屉
  if (assignPopId.value) {
    assignPopId.value = null;
    return;
  }
  // 其他浮层交给组件自己关闭
  if (hasOpenOverlay()) return;
  emit('update:open', false);
}

async function ensureOwnNumbers() {
  if (ownNumberDigits.value.size > 0) return;
  const accounts = await getWaAccountList({}).catch(() => [] as any[]);
  const set = new Set<string>();
  for (const a of accounts || []) {
    for (const v of [a.displayPhone, a.phoneNumberId, (a as any).phone]) {
      const d = digitsOf(v);
      if (d.length >= 8) set.add(d);
    }
  }
  ownNumberDigits.value = set;
}

onMounted(() => {
  void ensureOwnNumbers();
  if (props.open) void ensureUsers();
  window.addEventListener('keydown', onKeydown, true);
});
onBeforeUnmount(() => {
  window.removeEventListener('keydown', onKeydown, true);
});

defineExpose({ reload: loadTriage });
</script>

<template>
  <Drawer
    :open="open"
    :width="620"
    placement="right"
    :closable="false"
    :keyboard="false"
    root-class-name="triage-drawer-root"
    @close="emit('update:open', false)"
  >
    <div class="td-wrap">
      <!-- 顶部栏 -->
      <header class="td-head">
        <div class="flex items-center gap-2.5">
          <span class="td-icon-badge">
            <IconifyIcon icon="lucide:inbox" class="size-4" />
          </span>
          <div>
            <div class="flex items-center gap-2">
              <h3 class="m-0 text-[16px] font-bold tracking-tight text-[#1D1D1F]">
                待甄别来信与快捷派单
              </h3>
              <span class="td-count-pill">{{ loading ? "…" : totalCount }}</span>
            </div>
            <p class="m-0 text-[12px] text-[#86868B]">
              支持展开查看完整 AI 初筛、背调研判与来信原文，确认有意向一键立项或指派成员
            </p>
          </div>
        </div>
        <button
          type="button"
          class="td-close-btn"
          title="关闭"
          @click="emit('update:open', false)"
        >
          <IconifyIcon icon="lucide:x" class="size-4" />
        </button>
      </header>

      <!-- 搜索 + 默认指派人 + 一键全展开 + 批量立项 -->
      <div class="td-toolbar">
        <div class="flex gap-2">
          <Input
            v-model:value="keyword"
            allow-clear
            aria-label="搜索待甄别来信"
            placeholder="搜索发件人、邮箱、WhatsApp 或内容…"
            class="flex-1"
          >
            <template #prefix>
              <IconifyIcon icon="lucide:search" class="size-3.5 text-[#86868B]" />
            </template>
          </Input>
          <Select
            v-if="users.length > 1"
            :value="defaultAssigneeId ?? 0"
            aria-label="默认指派负责人"
            show-search
            option-filter-prop="label"
            :options="userOptions"
            class="w-48"
            @change="(v: any) => (defaultAssigneeId = v ? Number(v) : undefined)"
          />
        </div>

        <!-- 意向筛选胶囊 -->
        <div
          v-if="untransformed.length > 0"
          class="mt-2 flex flex-wrap items-center gap-1.5"
        >
          <button
            type="button"
            class="td-filter-pill"
            :class="{ 'is-active': intentFilter === 'all' }"
            @click="intentFilter = 'all'"
          >
            全部 ({{ intentCounts.all }})
          </button>
          <button
            v-if="intentCounts.inquiry > 0"
            type="button"
            class="td-filter-pill td-filter-pill--green"
            :class="{ 'is-active': intentFilter === 'inquiry' }"
            @click="intentFilter = 'inquiry'"
          >
            有采购意向 ({{ intentCounts.inquiry }})
          </button>
          <button
            type="button"
            class="td-filter-pill"
            :class="{ 'is-active': intentFilter === 'uncertain' }"
            @click="intentFilter = 'uncertain'"
          >
            待人工确认 ({{ intentCounts.uncertain }})
          </button>
          <button
            v-if="intentCounts.spam > 0"
            type="button"
            class="td-filter-pill td-filter-pill--warn"
            :class="{ 'is-active': intentFilter === 'spam' }"
            @click="intentFilter = 'spam'"
          >
            疑似推销 ({{ intentCounts.spam }})
          </button>
        </div>

        <div
          v-if="untransformed.length > 0"
          class="flex flex-wrap items-center justify-between gap-2 pt-2"
        >
          <div class="flex items-center gap-2">
            <span class="text-[11.5px] text-[#86868B]">
              {{ countText }}
            </span>
            <button
              v-if="filteredList.length > 0"
              type="button"
              class="td-expand-all-btn"
              @click="toggleExpandAll"
            >
              <IconifyIcon
                :icon="expandAll ? 'lucide:chevrons-down-up' : 'lucide:chevrons-up-down'"
                class="size-3.5"
              />
              <span>{{ expandAll ? '收起全部全文' : '展开全部全文' }}</span>
            </button>
          </div>

          <div class="flex flex-wrap items-center justify-end gap-1.5">
            <Popconfirm
              title="立即运行 AI 智能清洗与复筛？"
              description="将自动识别并清理验证码、系统通知、广告营销、伪装乱码等垃圾来信，同时为保留的真实线索生成 AI 初筛报告与跟进建议。"
              ok-text="开始清洗与复筛"
              cancel-text="取消"
              @confirm="handleRescreenClues"
            >
              <button
                type="button"
                class="td-batch-btn td-batch-btn--ai"
                :disabled="Boolean(batchActing) || Boolean(actingId)"
              >
                <IconifyIcon icon="lucide:sparkles" class="size-3.5" />
                <span>
                  {{
                    batchActing === 'rescreen'
                      ? 'AI 清洗复筛中…'
                      : 'AI 清理营销/重筛'
                  }}
                </span>
              </button>
            </Popconfirm>

            <Popconfirm
              v-if="filteredList.length > 1"
              :title="`确定忽略并删除当前 ${filteredList.length} 条来信吗？`"
              description="删除后不可恢复；确认都是营销/系统通知或无效来信时再使用。"
              ok-text="全部忽略"
              cancel-text="取消"
              @confirm="handleIgnoreAll"
            >
              <button
                type="button"
                class="td-batch-btn td-batch-btn--danger"
                :disabled="Boolean(batchActing) || Boolean(actingId)"
              >
                <IconifyIcon icon="lucide:trash-2" class="size-3.5" />
                <span>
                  {{
                    batchActing === 'ignore'
                      ? '忽略中…'
                      : `全部忽略 (${filteredList.length})`
                  }}
                </span>
              </button>
            </Popconfirm>

            <Popconfirm
              v-if="filteredList.length > 1"
              :title="`确定将当前 ${filteredList.length} 条来信全部立项${
                defaultAssigneeId
                  ? `并指派给「${users.find((u) => u.id === defaultAssigneeId)?.nickname || ''}」`
                  : '进新询盘'
              }吗？`"
              :description="bulkPromoteDescription"
              ok-text="确认全部立项"
              cancel-text="取消"
              @confirm="handlePromoteAll"
            >
              <button
                type="button"
                class="td-batch-btn"
                :disabled="Boolean(batchActing) || Boolean(actingId)"
              >
                <IconifyIcon icon="lucide:check-check" class="size-3.5" />
                <span>
                  {{
                    batchActing === 'promote'
                      ? batchTotal
                        ? `立项中 ${batchDone}/${batchTotal}…`
                        : '立项中…'
                      : defaultAssigneeId
                        ? `全部立项派给 ${users.find((u) => u.id === defaultAssigneeId)?.nickname}`
                        : `全部立项 (${filteredList.length})`
                  }}
                </span>
              </button>
            </Popconfirm>
          </div>
        </div>
      </div>

      <!-- 列表主体 -->
      <Spin :spinning="loading" wrapper-class-name="td-spin">
        <div v-if="!loading && loadError" class="td-empty">
          <Empty
            :image="Empty.PRESENTED_IMAGE_SIMPLE"
            description="待甄别来信加载失败"
          >
            <p class="m-0 text-[12px] text-[#86868B]">
              网络或服务暂时不可用，稍后重试不会影响已处理的来信。
            </p>
            <button
              type="button"
              class="td-batch-btn mt-2"
              @click="loadTriage"
            >
              重新加载
            </button>
          </Empty>
        </div>
        <div
          v-else-if="!loading && filteredList.length === 0"
          class="td-empty"
        >
          <!-- 搜索 / 分类筛选没结果 ≠ 池子空了，不能都说「太棒了」误导用户 -->
          <Empty
            :image="Empty.PRESENTED_IMAGE_SIMPLE"
            :description="
              keyword.trim()
                ? `没有找到与“${keyword.trim()}”匹配的待甄别来信`
                : intentFilter !== 'all'
                  ? '当前意向分类下暂无待甄别来信'
                  : '太棒了，当前没有待甄别来信'
            "
          >
            <p v-if="keyword.trim()" class="m-0 text-[12px] text-[#636366]">
              换个发件人、邮箱或内容关键词试试，也可以清空搜索看全部
            </p>
            <div v-else-if="intentFilter !== 'all'" class="flex flex-col items-center gap-2">
              <p class="m-0 text-[12px] text-[#636366]">
                其余分类仍有 {{ untransformed.length }} 条待确认来信
              </p>
              <button
                type="button"
                class="td-batch-btn"
                @click="intentFilter = 'all'"
              >
                查看全部 ({{ untransformed.length }})
              </button>
            </div>
            <p v-else class="m-0 text-[12px] text-[#636366]">
              来自邮件、WhatsApp 与社媒的明确采购询盘会自动进入「1. 新询盘」管道
            </p>
          </Empty>
        </div>

        <div v-else class="td-list">
          <div
            v-for="item in filteredList"
            :key="item.id"
            class="td-card"
          >
            <div class="flex items-start gap-3">
              <span
                class="td-avatar"
                :style="{ background: crmAvatarBg(item.name || item.id) }"
              >
                {{ crmInitial(item.name) }}
              </span>

              <div class="min-w-0 flex-1">
                <!-- 名片头 -->
                <div class="flex flex-wrap items-center gap-1.5">
                  <span class="truncate text-[14px] font-bold text-[#1D1D1F]">
                    {{ item.name || '未知来信人' }}
                  </span>
                  <span
                    v-if="item.countryCode"
                    class="td-meta-chip"
                    :title="countryName(item.countryCode)"
                  >
                    {{ countryFlag(item.countryCode) }} {{ countryName(item.countryCode) }}
                    <template v-if="getBuyerLocalClock(item.countryCode)">
                      · {{ getBuyerLocalClock(item.countryCode)?.icon }}
                      {{ getBuyerLocalClock(item.countryCode)?.time }}
                    </template>
                  </span>
                  <span v-if="item.source" class="td-source-chip">
                    {{ sourceLabel(item.source) }}
                  </span>
                  <span class="ml-auto text-[11px] text-[#86868B]">
                    {{ fmtRelative(clueActivityTime(item)) }}
                  </span>
                </div>

                <!-- 公司与联系方式 -->
                <div class="mt-0.5 flex flex-wrap items-center gap-2 text-[12px] text-[#6E6E73]">
                  <span v-if="item.companyName" class="font-medium text-[#3A3A3C]">
                    {{ item.companyName }}
                  </span>
                  <span v-if="item.email" class="truncate">{{ item.email }}</span>
                  <span v-if="item.whatsapp || item.mobile">
                    {{ item.whatsapp || item.mobile }}
                  </span>
                  <span v-if="item.ownerUserName" class="text-[11px] text-[#86868B]">
                    · 当前归属：{{ item.ownerUserName }}
                  </span>
                </div>

                <!-- AI 初筛状态标签 + 提取出的产品数量 + 同企防撞单提示 -->
                <div class="mt-2 flex flex-wrap items-center gap-1.5">
                  <span
                    v-if="screenTag(item) === 'inquiry'"
                    class="td-ai-tag td-ai-tag--green"
                  >
                    <IconifyIcon icon="lucide:badge-check" class="size-3" />
                    AI 初筛：{{ screeningReport(item)?.category || '有明确采购意向' }}
                  </span>
                  <span
                    v-else-if="screenTag(item) === 'spam'"
                    class="td-ai-tag td-ai-tag--warn"
                  >
                    <IconifyIcon icon="lucide:shield-alert" class="size-3" />
                    AI 初筛：{{ screeningReport(item)?.category || '疑似推销 / 系统通知' }}
                  </span>
                  <span
                    v-else-if="screenTag(item) === 'uncertain'"
                    class="td-ai-tag td-ai-tag--info"
                  >
                    <IconifyIcon icon="lucide:sparkles" class="size-3" />
                    AI 初筛：{{ screeningReport(item)?.category || '待人工确认采购意向' }}
                  </span>
                  <span v-else class="td-ai-tag td-ai-tag--gray">
                    <IconifyIcon icon="lucide:help-circle" class="size-3" />
                    意向未标注，可点顶部「AI 清理营销/重筛」
                  </span>

                  <span
                    v-if="(item as any).demandProduct || parseDealBoard(item.remark).productQty"
                    class="td-ai-tag td-ai-tag--blue"
                  >
                    📦 识别产品：{{ (item as any).demandProduct || parseDealBoard(item.remark).productQty }}
                  </span>

                  <span
                    v-if="parseDealBoard(item.remark).collisionHint"
                    class="td-ai-tag td-ai-tag--collision"
                  >
                    <IconifyIcon icon="lucide:users-round" class="size-3" />
                    {{ parseDealBoard(item.remark).collisionHint }}
                  </span>
                </div>

                <!-- AI 初筛报告与跟进建议卡 -->
                <div
                  v-if="screeningReport(item)?.reason || screeningReport(item)?.suggestion"
                  class="td-report-card"
                  :class="{
                    'td-report-card--green': screenTag(item) === 'inquiry',
                    'td-report-card--warn': screenTag(item) === 'spam',
                  }"
                >
                  <div v-if="screeningReport(item)?.reason" class="td-report-row">
                    <span class="td-report-label">判断依据</span>
                    <span class="td-report-val">{{ screeningReport(item)?.reason }}</span>
                  </div>
                  <div v-if="screeningReport(item)?.suggestion" class="td-report-row">
                    <span class="td-report-label td-report-label--suggest">跟进建议</span>
                    <span class="td-report-val td-report-val--suggest">
                      {{ screeningReport(item)?.suggestion }}
                    </span>
                  </div>
                </div>

                <!-- 内容详情盒（外层带内边距，内层独立控制展开/折叠，彻底杜绝文字露半截） -->
                <div
                  v-if="cleanPreview(item) || distinctClueNote(item)"
                  class="td-content-box"
                  :class="{ 'is-clickable': hasLongContent(item) }"
                  @click="hasLongContent(item) && toggleCardExpand(item)"
                >
                  <!-- 1. 最新来信原文 -->
                  <div v-if="cleanPreview(item)" class="td-block">
                    <div
                      v-if="distinctClueNote(item)"
                      class="mb-0.5 text-[11px] font-semibold text-[#6E6E73]"
                    >
                      💬 最新来信内容：
                    </div>
                    <div
                      class="td-text"
                      :class="{ 'is-clamped': !isCardExpanded(item) }"
                    >
                      {{ cleanPreview(item) }}
                    </div>
                  </div>

                  <!-- 2. AI 初筛研判 / 背调结论 / 历史跟进备注（之前被 || 遮挡或截断的部分，现完整展示） -->
                  <div
                    v-if="distinctClueNote(item)"
                    class="td-block"
                    :class="{ 'mt-2 border-t border-[#ECECEE] pt-2': item.contactLastContent }"
                  >
                    <div
                      v-if="item.contactLastContent"
                      class="mb-0.5 text-[11px] font-semibold text-[#5856D6]"
                    >
                      ✦ AI 初筛 / 背调与备注详情：
                    </div>
                    <div
                      class="td-text"
                      :class="{ 'is-clamped': !isCardExpanded(item) }"
                    >
                      {{ distinctClueNote(item) }}
                    </div>
                  </div>

                  <!-- 3. 若展开且存在关联的独立 AI 深度背调报告，一并呈现 -->
                  <div
                    v-if="isCardExpanded(item) && clueResearchMap[item.id]?.report?.summary"
                    class="mt-2 rounded-lg bg-[#F0F7FF] p-2.5 text-[12px] leading-relaxed text-[#2C2C2E]"
                  >
                    <div class="mb-0.5 font-semibold text-[#0071E3]">
                      🌐 关联 AI 深度背调报告：
                    </div>
                    <div>{{ clueResearchMap[item.id]?.report?.summary }}</div>
                    <div
                      v-if="clueResearchMap[item.id]?.report?.quoteAdvice"
                      class="mt-1 text-[11.5px] text-[#3A3A3C]"
                    >
                      💡 建议：{{ clueResearchMap[item.id]?.report?.quoteAdvice }}
                    </div>
                  </div>

                  <!-- 展开 / 收起切换条 -->
                  <div v-if="hasLongContent(item)" class="mt-1.5 flex justify-end">
                    <button
                      type="button"
                      class="td-toggle-link"
                      @click.stop="toggleCardExpand(item)"
                    >
                      <span>{{ isCardExpanded(item) ? '收起内容' : '展开查看全部内容' }}</span>
                      <IconifyIcon
                        :icon="isCardExpanded(item) ? 'lucide:chevron-up' : 'lucide:chevron-down'"
                        class="size-3.5"
                      />
                    </button>
                  </div>
                </div>

                <!-- 操作栏 -->
                <div class="mt-2.5 flex flex-wrap items-center justify-end gap-1.5">
                  <Popconfirm
                    title="确定忽略并删除这条来信吗？"
                    ok-text="删除"
                    cancel-text="取消"
                    @confirm="handleIgnore(item)"
                  >
                    <button
                      type="button"
                      :class="[
                        'td-btn',
                        screenTag(item) === 'spam'
                          ? 'td-btn--danger'
                          : 'td-btn--ghost',
                      ]"
                      :disabled="Boolean(actingId) || Boolean(batchActing)"
                    >
                      <IconifyIcon icon="lucide:x" class="size-3.5" />
                      <span>
                        {{ actingId === item.id ? '处理中…' : '忽略' }}
                      </span>
                    </button>
                  </Popconfirm>

                  <!-- 管理员一键选人指派立项浮窗 -->
                  <Popover
                    v-if="users.length > 1"
                    :open="assignPopId === item.id"
                    trigger="click"
                    placement="bottomRight"
                    @open-change="(v) => (assignPopId = v ? item.id : null)"
                  >
                    <template #content>
                      <div class="w-48 p-1">
                        <div class="mb-1.5 px-1.5 text-[11.5px] font-bold text-[#1D1D1F]">
                          {{
                            screenTag(item) === 'spam'
                              ? '仍要立项进「新询盘」并派给：'
                              : '立项进「新询盘」并派给：'
                          }}
                        </div>
                        <div class="flex max-h-56 flex-col gap-0.5 overflow-y-auto">
                          <button
                            v-for="u in users"
                            :key="u.id"
                            type="button"
                            class="flex cursor-pointer items-center justify-between rounded-lg border-none bg-transparent px-2.5 py-1.5 text-left text-[12.5px] text-[#1D1D1F] hover:bg-[#E8F2FF] hover:text-[#0071E3]"
                            @click="confirmPromote(item, u.id, u.nickname)"
                          >
                            <span>{{ u.nickname }}</span>
                            <IconifyIcon icon="lucide:send" class="size-3 opacity-60" />
                          </button>
                        </div>
                      </div>
                    </template>
                    <button
                      type="button"
                      class="td-btn td-btn--blue-soft"
                      :disabled="Boolean(actingId) || Boolean(batchActing)"
                    >
                      <IconifyIcon icon="lucide:user-check" class="size-3.5" />
                      <span>
                        {{
                          actingId === item.id
                            ? '处理中…'
                            : screenTag(item) === 'spam'
                              ? '仍要指派 ▾'
                              : '立项并指派 ▾'
                        }}
                      </span>
                    </button>
                  </Popover>

                  <Popconfirm
                    :title="
                      screenTag(item) === 'spam'
                        ? 'AI 判为疑似推销/系统通知，仍要立项？'
                        : defaultAssigneeId
                          ? `立项并派给「${users.find((u) => u.id === defaultAssigneeId)?.nickname || ''}」？`
                          : '立项进「新询盘」？'
                    "
                    :description="
                      screenTag(item) === 'spam'
                        ? '如确认是真实采购再继续；否则建议点「忽略」。'
                        : '会创建正式客户并把它移出待甄别池。'
                    "
                    ok-text="立项"
                    cancel-text="取消"
                    @confirm="handlePromote(item)"
                  >
                    <button
                      type="button"
                      :class="[
                        'td-btn',
                        screenTag(item) === 'spam'
                          ? 'td-btn--ghost'
                          : 'td-btn--primary',
                      ]"
                      :disabled="Boolean(actingId) || Boolean(batchActing)"
                    >
                      <IconifyIcon icon="lucide:arrow-up-right" class="size-3.5" />
                      <span>
                        {{
                          actingId === item.id
                            ? '处理中…'
                            : screenTag(item) === 'spam'
                              ? '仍要立项'
                              : defaultAssigneeId
                                ? `立项派给 ${users.find((u) => u.id === defaultAssigneeId)?.nickname}`
                                : '立项进「新询盘」'
                        }}
                      </span>
                    </button>
                  </Popconfirm>
                </div>
              </div>
            </div>
          </div>
        </div>
      </Spin>
    </div>
  </Drawer>
</template>

<style scoped>
.td-wrap {
  display: flex;
  flex-direction: column;
  height: 100%;
  margin: -24px;
  background: #f5f5f7;
}

.td-head {
  display: flex;
  gap: 12px;
  align-items: flex-start;
  justify-content: space-between;
  padding: 18px 20px 14px;
  background: rgb(255 255 255 / 90%);
  backdrop-filter: blur(20px);
  border-bottom: 0.5px solid rgb(60 60 67 / 12%);
}

.td-icon-badge {
  display: inline-flex;
  flex-shrink: 0;
  align-items: center;
  justify-content: center;
  width: 34px;
  height: 34px;
  color: #fff;
  background: linear-gradient(180deg, #ffab2e 0%, #ff9500 100%);
  border-radius: 10px;
  box-shadow: 0 4px 10px rgb(255 149 0 / 24%);
}

.td-count-pill {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 22px;
  height: 20px;
  padding: 0 7px;
  font-size: 11px;
  font-weight: 700;
  color: #b25000;
  background: #fff3e0;
  border-radius: 999px;
}

.td-close-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 28px;
  height: 28px;
  color: #6e6e73;
  cursor: pointer;
  background: rgb(118 118 128 / 10%);
  border: none;
  border-radius: 999px;
  transition: all 0.16s ease;
}

.td-close-btn:hover {
  color: #1d1d1f;
  background: rgb(118 118 128 / 18%);
}

.td-toolbar {
  padding: 12px 20px;
  background: rgb(255 255 255 / 76%);
  border-bottom: 0.5px solid rgb(60 60 67 / 8%);
}

.td-expand-all-btn {
  display: inline-flex;
  gap: 3px;
  align-items: center;
  padding: 2px 8px;
  font-size: 11.5px;
  font-weight: 600;
  color: #0071e3;
  cursor: pointer;
  background: #eef5ff;
  border: none;
  border-radius: 6px;
  transition: background 0.15s ease;
}

.td-expand-all-btn:hover {
  background: #dcebff;
}

.td-batch-btn {
  display: inline-flex;
  flex-shrink: 0;
  gap: 5px;
  align-items: center;
  height: 28px;
  padding: 0 11px;
  font-size: 11.5px;
  font-weight: 600;
  color: #0071e3;
  cursor: pointer;
  background: #e8f2ff;
  border: none;
  border-radius: 8px;
  transition: all 0.16s ease;
}

.td-batch-btn:hover {
  background: #d6e8ff;
}

.td-batch-btn:disabled {
  cursor: not-allowed;
  opacity: 0.55;
}

.td-batch-btn--danger {
  color: #c93400;
  background: #ffece6;
}

.td-batch-btn--danger:hover {
  background: #ffded4;
}

.td-batch-btn--ai {
  color: #5856d6;
  background: #ededfc;
}

.td-batch-btn--ai:hover {
  background: #e0dffa;
}

.td-filter-pill {
  display: inline-flex;
  align-items: center;
  height: 24px;
  padding: 0 9px;
  font-size: 11.5px;
  font-weight: 500;
  color: #6e6e73;
  cursor: pointer;
  background: #f2f2f7;
  border: none;
  border-radius: 999px;
  transition: all 0.15s ease;
}

.td-filter-pill:hover {
  color: #1d1d1f;
  background: #e5e5ea;
}

.td-filter-pill.is-active {
  color: #fff;
  background: #1d1d1f;
}

.td-filter-pill--green.is-active {
  background: #248a3d;
}

.td-filter-pill--warn.is-active {
  background: #c93400;
}

.td-spin {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
}

.td-empty {
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 64px 24px;
}

.td-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding: 14px 20px 24px;
}

.td-card {
  padding: 14px 15px;
  background: #fff;
  border: 0.5px solid rgb(60 60 67 / 10%);
  border-radius: 14px;
  box-shadow: 0 1px 3px rgb(0 0 0 / 4%);
  transition: box-shadow 0.18s ease;
}

.td-card:hover {
  box-shadow: 0 6px 18px rgb(0 0 0 / 6%);
}

.td-avatar {
  display: inline-flex;
  flex-shrink: 0;
  align-items: center;
  justify-content: center;
  width: 36px;
  height: 36px;
  font-size: 14px;
  font-weight: 700;
  color: #fff;
  border-radius: 10px;
}

.td-meta-chip {
  display: inline-flex;
  gap: 3px;
  align-items: center;
  padding: 1px 7px;
  font-size: 11px;
  color: #3a3a3c;
  background: #f2f2f7;
  border-radius: 6px;
}

.td-source-chip {
  padding: 1px 7px;
  font-size: 11px;
  font-weight: 500;
  color: #0071e3;
  background: #e8f2ff;
  border-radius: 6px;
}

.td-ai-tag {
  display: inline-flex;
  gap: 4px;
  align-items: center;
  padding: 2px 8px;
  font-size: 11px;
  font-weight: 500;
  border-radius: 6px;
}

.td-ai-tag--info {
  color: #5856d6;
  background: #ededfc;
}

.td-ai-tag--green {
  color: #1f7a34;
  background: #e6f7eb;
}

.td-ai-tag--blue {
  color: #0071e3;
  background: #e8f2ff;
}

.td-report-card {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 8px 10px;
  margin-top: 7px;
  font-size: 12px;
  line-height: 1.5;
  background: #f5f5ff;
  border: 0.5px solid rgb(88 86 214 / 16%);
  border-radius: 9px;
}

.td-report-card--green {
  background: #f1fbf4;
  border-color: rgb(36 138 61 / 18%);
}

.td-report-card--warn {
  background: #fff8ee;
  border-color: rgb(201 52 0 / 18%);
}

.td-report-row {
  display: flex;
  gap: 6px;
  align-items: flex-start;
}

.td-report-label {
  flex-shrink: 0;
  padding: 0 5px;
  margin-top: 1px;
  font-size: 10.5px;
  font-weight: 600;
  color: #5856d6;
  background: rgb(88 86 214 / 10%);
  border-radius: 4px;
}

.td-report-label--suggest {
  color: #0071e3;
  background: rgb(0 113 227 / 10%);
}

.td-report-val {
  color: #3a3a3c;
  word-break: break-word;
}

.td-report-val--suggest {
  font-weight: 500;
  color: #1d1d1f;
}

.td-ai-tag--warn {
  color: #b25000;
  background: #fff4e0;
}

.td-ai-tag--gray {
  color: #6e6e73;
  background: #f2f2f7;
}

.td-ai-tag--collision {
  color: #c93400;
  background: #ffece6;
}

/* 外层盒子承载 padding 与圆角，内层纯文本块执行 line-clamp，彻底避免半截字露头 */
.td-content-box {
  padding: 9px 11px;
  margin-top: 8px;
  background: #f7f7fa;
  border: 0.5px solid rgb(60 60 67 / 7%);
  border-radius: 10px;
  transition: background 0.15s ease;
}

.td-content-box.is-clickable {
  cursor: pointer;
}

.td-content-box.is-clickable:hover {
  background: #f2f4fa;
}

.td-text {
  font-size: 12.5px;
  line-height: 1.58;
  color: #2c2c2e;
  word-break: break-word;
  white-space: pre-wrap;
}

.td-text.is-clamped {
  display: -webkit-box;
  padding: 0;
  overflow: hidden;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 4;
}

.td-toggle-link {
  display: inline-flex;
  gap: 2px;
  align-items: center;
  padding: 1px 4px;
  font-size: 11.5px;
  font-weight: 600;
  color: #0071e3;
  cursor: pointer;
  background: transparent;
  border: none;
}

.td-toggle-link:hover {
  text-decoration: underline;
}

.td-btn {
  display: inline-flex;
  gap: 4px;
  align-items: center;
  height: 28px;
  padding: 0 11px;
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
  border: none;
  border-radius: 8px;
  transition: all 0.16s ease;
}

.td-btn--ghost {
  color: #6e6e73;
  background: #f2f2f7;
}

.td-btn--ghost:hover {
  color: #d70015;
  background: #ffeceb;
}

.td-btn--danger {
  color: #c93400;
  background: #ffece6;
}

.td-btn--danger:hover {
  background: #ffded4;
}

.td-btn--blue-soft {
  color: #0071e3;
  background: #e8f2ff;
}

.td-btn--blue-soft:hover {
  background: #d6e8ff;
}

.td-btn--primary {
  color: #fff;
  background: #0071e3;
  box-shadow: 0 2px 6px rgb(0 113 227 / 24%);
}

.td-btn--primary:hover {
  background: #0077ed;
}
</style>
