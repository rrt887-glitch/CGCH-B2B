<script lang="ts" setup>
/**
 * 经营分析：询盘量、回复率、AI 处理量、线索/客户/订单转化；按平台、国家与业务员多维拆解。
 */
import type { EChartsOption, EchartsUIType } from '@vben/plugins/echarts';

import type { ChannelDashboardApi } from '#/api/channel/dashboard';

import { computed, nextTick, onMounted, ref, watch } from 'vue';

import { IconifyIcon } from '@vben/icons';
import { EchartsUI, useEcharts } from '@vben/plugins/echarts';
import { usePreferences } from '@vben/preferences';

import { Col, Empty, Modal, Row, Select, Spin, Table, Tooltip } from 'ant-design-vue';

import {
  getDashboardMetricDetails,
  getDashboardOverview,
} from '#/api/channel/dashboard';
import { getSimpleUserList } from '#/api/system/user';
import { countryName } from '#/views/cgch/crm/shared/countries';
import { formatRate } from './rate-format';
import { crmAvatarBg, crmInitial, fmtMoney } from '#/views/cgch/v3/crm/components/shared';
import { formatDelta } from './delta';
import {
  memberName,
  missingMemberIds,
} from './member-name';
import DealCaseShare from './deal-case-share.vue';
import OutreachAnalytics from './outreach-analytics.vue';

defineOptions({ name: 'CgchBoardOverview' });

const { isDark } = usePreferences();

const palette = computed(() =>
  isDark.value
    ? { s1: '#0a84ff', s2: '#bf5af2', grid: 'rgba(255,255,255,0.08)', axis: '#8e8e93', text: '#d1d1d6', surface: '#1c1c1e' }
    : { s1: '#007aff', s2: '#af52de', grid: 'rgba(60,60,67,0.08)', axis: '#86868b', text: '#6e6e73', surface: '#ffffff' },
);

const PERIODS = [
  { label: '近 7 天', value: 7 },
  { label: '近 30 天', value: 30 },
  { label: '近 90 天', value: 90 },
];
const days = ref(30);
const userId = ref<number>();
const loading = ref(false);
const data = ref<ChannelDashboardApi.Overview>();
/** 加载失败提示：失败时不能一直显示"正在同步经营统计…" */
const loadError = ref('');
const users = ref<{ id: number; nickname: string }[]>([]);
/** 成员列表是否已加载完成（未完成时先显示「成员 #id」，不要误标成已删除） */
const usersLoaded = ref(false);
const userName = (id: number) =>
  memberName(users.value, id, usersLoaded.value);
/** 报表里查不到昵称的成员（已删除 / 停用）：表格下方给脚注说明 */
const missingMembers = computed(() =>
  missingMemberIds(data.value?.users ?? [], users.value),
);

const cur = computed(() => data.value?.current);
const userOptions = computed(() => {
  const s = data.value?.scope;
  if (!s) return [];
  const list = s.all ? users.value : users.value.filter((u) => s.userIds.includes(u.id));
  return list.map((u) => ({ value: u.id, label: u.nickname }));
});
const scopeLabel = computed(() => {
  const s = data.value?.scope;
  if (!s) return '';
  if (userId.value) return `仅 ${userName(userId.value)}`;
  if (s.all) return '全部业务员';
  return s.userIds.length > 1 ? `本部门 ${s.userIds.length} 人` : '仅本人';
});
const prev = computed(() => data.value?.previous);

// 无数据（分母 0）统一显示「—」，和今天看板的环形指标保持一致
const pct = (v?: number, denominator?: number) => formatRate(v, denominator);
function delta(key: keyof ChannelDashboardApi.Totals, rate = false) {
  return formatDelta(
    Number(cur.value?.[key] ?? 0),
    Number(prev.value?.[key] ?? 0),
    rate,
  );
}

const tiles = computed(() => {
  const c = cur.value;
  if (!c) return [];
  return [
    {
      label: '新询盘',
      value: c.inquiries.toLocaleString(),
      sub: `邮件 ${c.mailIn} · WhatsApp ${c.waConversations}`,
      d: delta('inquiries'),
      tip: '收到的邮件数 + 有客户来信的 WhatsApp 会话数',
      icon: 'lucide:inbox',
      tint: 'is-blue',
    },
    {
      label: '总回复率',
      value: pct(c.replyRate, c.inquiries),
      sub: `已回 ${c.mailReplied + c.waRepliedConversations} / ${c.inquiries}`,
      d: delta('replyRate', true),
      tip: '已回复的邮件和会话占新询盘的比例（点击查看明细）',
      icon: 'lucide:reply',
      tint: 'is-green',
      metric: 'reply' as const,
    },
    {
      label: '挖需求占比',
      value: pct(c.demandRate, c.signalInquiries),
      sub: `已挖需 ${c.demandCaptured ?? 0} / ${c.signalInquiries ?? 0}`,
      d: delta('demandRate', true),
      tip: '识别客户聊天/来信中明确表达采购数量（排除价格、日期、型号）的询盘占比（点击查看依据）',
      icon: 'lucide:clipboard-check',
      tint: 'is-blue',
      metric: 'demand' as const,
    },
    {
      label: '报价率',
      value: pct(c.quoteRate, c.signalInquiries),
      sub: `已报价 ${c.quotedCount ?? 0} / ${c.signalInquiries ?? 0}`,
      d: delta('quoteRate', true),
      tip: '识别业务员实际发送含价格/条款的报价内容或报价单附件的询盘占比（点击查看依据）',
      icon: 'lucide:file-spreadsheet',
      tint: 'is-amber',
      metric: 'quote' as const,
    },
    {
      label: 'AI 发送占比',
      value: pct(c.aiShare, c.mailOut + c.waOut),
      sub: `AI ${c.mailAiOut + c.waAiOut} / 总计 ${c.mailOut + c.waOut}`,
      d: delta('aiShare', true),
      tip: '发出的邮件和 WhatsApp 消息中，由 AI 自动回复或 AI 起草后发出的比例',
      icon: 'lucide:sparkles',
      tint: 'is-purple',
    },
    {
      label: '新增客户',
      value: c.customersCreated.toLocaleString(),
      sub: `新建线索 ${c.cluesCreated} · 转化 ${c.cluesConverted}`,
      d: delta('customersCreated'),
      tip: '本期新建的正式客户数（含进线自动建档与线索立项）',
      icon: 'lucide:building-2',
      tint: 'is-amber',
    },
    {
      label: '成交订单',
      value: (data.value?.orders ?? 0).toLocaleString(),
      sub: `${fmtMoney(data.value?.orderAmount)}`,
      d: { text: '下单口径', up: true, flat: true },
      tip: '本期登记的成交订单数和金额',
      icon: 'lucide:receipt',
      tint: 'is-green',
      neutral: true,
    },
  ];
});

const userColumns = [
  { title: '业务员', key: 'name', width: 150 },
  { title: '收到邮件', dataIndex: 'mailIn', key: 'mailIn', align: 'right' as const },
  { title: '即时消息来信', dataIndex: 'waIn', key: 'waIn', align: 'right' as const },
  { title: '发出消息', dataIndex: 'out', key: 'out', align: 'right' as const },
  { title: '其中 AI', key: 'ai', align: 'right' as const },
  { title: '回复率', key: 'replyRate', align: 'right' as const },
  { title: '挖需求占比', key: 'demandRate', align: 'right' as const },
  { title: '报价率', key: 'quoteRate', align: 'right' as const },
  { title: '新线索', dataIndex: 'clues', key: 'clues', align: 'right' as const },
  { title: '新客户', dataIndex: 'customers', key: 'customers', align: 'right' as const },
  { title: '写跟进', dataIndex: 'followUps', key: 'followUps', align: 'right' as const },
  { title: '订单', dataIndex: 'orders', key: 'orders', align: 'right' as const },
  { title: '订单金额', key: 'orderAmount', align: 'right' as const },
];

// ===== 指标钻取弹窗（点击总回复率 / 挖需求占比 / 报价率查看客户明细及识别依据） =====
const detailOpen = ref(false);
const detailLoading = ref(false);
const detailTitle = ref('');
const detailList = ref<ChannelDashboardApi.MetricDetailItem[]>([]);

const METRIC_LABELS: Record<'demand' | 'quote' | 'reply', string> = {
  reply: '已回复询盘明细',
  demand: '挖需求（明确采购数量）识别明细',
  quote: '已报价（报价内容/报价单）识别明细',
};

async function openMetricDetail(
  metric: 'demand' | 'quote' | 'reply',
  targetUserId?: number,
) {
  const uid = targetUserId ?? userId.value;
  detailTitle.value = uid
    ? `${METRIC_LABELS[metric]} · ${userName(uid)}`
    : `${METRIC_LABELS[metric]} · ${scopeLabel.value || '全部'}`;
  detailOpen.value = true;
  detailLoading.value = true;
  try {
    detailList.value =
      (await getDashboardMetricDetails(days.value, metric, uid)) ?? [];
  } finally {
    detailLoading.value = false;
  }
}

const PLATFORM_META: Record<string, { color: string; label: string }> = {
  whatsapp: { label: 'WhatsApp', color: '#25D366' },
  messenger: { label: 'Facebook', color: '#007AFF' },
  instagram: { label: 'Instagram', color: '#E1306C' },
  linkedin: { label: 'LinkedIn', color: '#0A66C2' },
  telegram: { label: 'Telegram', color: '#26A5E4' },
  web: { label: '官网客服', color: '#5856D6' },
  youtube: { label: 'YouTube 评论', color: '#FF3B30' },
  tiktok: { label: 'TikTok 评论', color: '#1D1D1F' },
  mail: { label: '企业邮件', color: '#7C3AED' },
};
const platformRows = computed(() => {
  const m = data.value?.platforms ?? {};
  const total = Object.values(m).reduce((a, n) => a + n, 0);
  return Object.entries(m)
    .filter(([, n]) => n > 0)
    .sort((a, b) => b[1] - a[1])
    .map(([k, n]) => ({
      label: PLATFORM_META[k]?.label ?? k,
      color: PLATFORM_META[k]?.color ?? '#007AFF',
      n,
      w: total ? (n / total) * 100 : 0,
    }));
});
const countryColumns = [
  { title: '国家 / 地区', key: 'country' },
  { title: '新线索', dataIndex: 'clues', key: 'clues', align: 'right' as const },
  { title: '新客户', dataIndex: 'customers', key: 'customers', align: 'right' as const },
  { title: '已成交', dataIndex: 'deals', key: 'deals', align: 'right' as const },
];
const countryLabel = (c?: string) => (c ? countryName(c) || c : '未识别');

function exportUsers() {
  const rows = data.value?.users ?? [];
  const head = [
    '业务员',
    '收到邮件',
    '即时消息来信',
    '发出消息',
    '其中AI',
    '回复率',
    '挖需求占比',
    '报价率',
    '新线索',
    '新客户',
    '写跟进',
    '订单',
    '订单金额',
  ];
  const lines = rows.map((r) =>
    [
      userName(r.userId),
      r.mailIn,
      r.waIn,
      r.out,
      r.aiOut,
      pct(r.replyRate, r.inquiries),
      pct(r.demandRate, r.signalInquiries),
      pct(r.quoteRate, r.signalInquiries),
      r.clues,
      r.customers,
      r.followUps,
      r.orders,
      Number(r.orderAmount || 0).toFixed(2),
    ]
      .map((v) => `"${String(v).replaceAll('"', '""')}"`)
      .join(','),
  );
  const blob = new Blob([`\ufeff${[head.join(','), ...lines].join('\n')}`], { type: 'text/csv;charset=utf-8' });
  const a = document.createElement('a');
  a.href = URL.createObjectURL(blob);
  a.download = `经营分析-按业务员-${data.value?.startDate ?? ''}.csv`;
  a.click();
  URL.revokeObjectURL(a.href);
}

const inqRef = ref<EchartsUIType>();
const outRef = ref<EchartsUIType>();
const { renderEcharts: renderInq } = useEcharts(inqRef);
const { renderEcharts: renderOut } = useEcharts(outRef);

const label = (d: string) => d.slice(5);

function barOption(series: { color: string; name: string; values: number[] }[], showLegend: boolean): EChartsOption {
  const p = palette.value;
  const x = (data.value?.daily ?? []).map((d) => label(d.date));
  const last = series.length - 1;
  return {
    backgroundColor: 'transparent',
    grid: { left: 6, right: 8, top: showLegend ? 36 : 12, bottom: 4, containLabel: true },
    legend: showLegend
      ? { top: 0, right: 0, icon: 'circle', itemWidth: 8, itemHeight: 8, textStyle: { color: p.text, fontSize: 12 } }
      : undefined,
    tooltip: {
      trigger: 'axis',
      backgroundColor: 'rgba(255,255,255,0.95)',
      borderColor: 'rgba(0,0,0,0.06)',
      borderRadius: 10,
      textStyle: { color: '#1d1d1f', fontSize: 12 },
      axisPointer: { type: 'shadow', shadowStyle: { color: 'rgba(0,122,255,0.04)' } },
    },
    xAxis: {
      type: 'category',
      data: x,
      axisLine: { show: false },
      axisTick: { show: false },
      axisLabel: { color: p.axis, fontSize: 11, hideOverlap: true },
    },
    yAxis: {
      type: 'value',
      minInterval: 1,
      splitLine: { lineStyle: { color: p.grid, type: 'dashed' } },
      axisLabel: { color: p.axis, fontSize: 11 },
    },
    series: series.map((s, i) => ({
      name: s.name,
      type: 'bar',
      stack: series.length > 1 ? 'total' : undefined,
      data: s.values,
      barMaxWidth: 16,
      itemStyle: {
        color: s.color,
        borderColor: p.surface,
        borderWidth: series.length > 1 ? 1 : 0,
        borderRadius: i === last ? [6, 6, 0, 0] : 0,
      },
      emphasis: { focus: 'series' },
    })),
  };
}

async function renderCharts() {
  const d = data.value?.daily ?? [];
  await nextTick();
  renderInq(barOption([
    { name: '企业邮件', color: '#5856D6', values: d.map((x) => x.mailIn) },
    { name: 'WhatsApp / IM', color: '#34C759', values: d.map((x) => x.waIn) },
  ], true));
  renderOut(barOption([
    { name: 'AI 发出', color: '#AF52DE', values: d.map((x) => x.aiOut) },
    { name: '人工发出', color: '#007AFF', values: d.map((x) => x.humanOut) },
  ], true));
}

async function load() {
  loading.value = true;
  loadError.value = '';
  try {
    data.value = await getDashboardOverview(days.value, userId.value);
  } catch (error: any) {
    loadError.value = error?.message || '经营统计加载失败，请检查网络后重试';
  } finally {
    loading.value = false;
  }
  if (data.value) {
    await renderCharts();
  }
}

watch([days, userId], load);
watch(isDark, renderCharts);
onMounted(async () => {
  users.value = (await getSimpleUserList().catch(() => [])) as any;
  usersLoaded.value = true;
  await load();
});
</script>

<template>
  <div class="bo-page">
    <div class="bo-bar">
      <div>
        <h2 class="bo-title">经营分析</h2>
        <div class="bo-sub">
          <template v-if="loadError">
            经营统计加载失败：{{ loadError }}
            <button
              type="button"
              class="cursor-pointer border-0 bg-transparent font-semibold text-[#8A5200] underline"
              @click="load"
            >
              重试
            </button>
          </template>
          <template v-else>
            {{ data ? `${data.startDate} 至今 · 环比前 ${data.days} 天 · ${scopeLabel}` : '正在同步经营统计…' }}
          </template>
        </div>
      </div>

      <div class="flex flex-wrap items-center gap-2.5">
        <div v-if="userOptions.length > 1" class="bo-user-pill">
          <IconifyIcon icon="lucide:user-round" class="size-3.5 text-[#8E8E93]" />
          <Select
            v-model:value="userId"
            :bordered="false"
            allow-clear
            show-search
            size="small"
            option-filter-prop="label"
            :options="userOptions"
            :placeholder="data?.scope.all ? '全部业务员' : '本部门全部'"
            class="w-36"
          />
        </div>

        <div class="bo-period-seg" role="group" aria-label="统计周期">
          <button
            v-for="p in PERIODS"
            :key="p.value"
            type="button"
            :class="{ on: days === p.value }"
            @click="days = p.value"
          >
            {{ p.label }}
          </button>
        </div>
      </div>
    </div>

    <Spin :spinning="loading">
      <!-- 7 项核心经营指标 -->
      <div class="mb-4 grid grid-cols-2 gap-3 md:grid-cols-4 xl:grid-cols-7">
        <div
          v-for="(t, i) in tiles"
          :key="t.label"
          class="bo-kpi ap-lift ap-rise"
          :class="{ 'cursor-pointer': Boolean((t as any).metric) }"
          :style="{ animationDelay: `${i * 40}ms` }"
          @click="(t as any).metric && openMetricDetail((t as any).metric)"
        >
          <div class="flex items-center justify-between gap-2">
            <Tooltip :title="t.tip">
              <span class="cursor-help text-[12.5px] font-semibold text-[#6E6E73]">{{ t.label }}</span>
            </Tooltip>
            <span class="bo-kpi__icon" :class="t.tint">
              <IconifyIcon :icon="t.icon" class="size-3.5" />
            </span>
          </div>
          <div class="my-2 text-[27px] font-bold leading-none tracking-tight text-[#1D1D1F] tabular-nums">
            {{ t.value }}
          </div>
          <div class="truncate text-xs text-[#86868B]">{{ t.sub }}</div>
          <div class="mt-2">
            <span
              class="bo-delta tabular-nums"
              :class="
                t.d.flat || t.neutral
                  ? 'is-flat'
                  : t.d.up
                    ? 'is-up'
                    : 'is-down'
              "
            >
              {{ t.d.flat || t.neutral ? '' : t.d.up ? '▲ ' : '▼ ' }}环比 {{ t.d.text }}
            </span>
          </div>
        </div>
      </div>

      <!-- 每日询盘与每日发出消息柱状图 -->
      <Row :gutter="[14, 14]" class="mb-4">
        <Col :xs="24" :lg="12">
          <section class="bo-card">
            <div class="bo-card__head">
              <h3>每日新询盘</h3>
              <span>邮件 + 即时消息进线</span>
            </div>
            <EchartsUI ref="inqRef" height="256px" />
          </section>
        </Col>
        <Col :xs="24" :lg="12">
          <section class="bo-card">
            <div class="bo-card__head">
              <h3>每日发出消息</h3>
              <span>AI 自动/辅助 vs 人工发出</span>
            </div>
            <EchartsUI ref="outRef" height="256px" />
          </section>
        </Col>
      </Row>

      <!-- 渠道来源与国家分布 -->
      <Row :gutter="[14, 14]" class="mb-4">
        <Col :xs="24" :lg="10">
          <section class="bo-card h-full">
            <div class="bo-card__head">
              <h3>询盘渠道来源</h3>
              <span>按客户来信会话及邮件统计</span>
            </div>
            <div v-if="platformRows.length === 0" class="py-12 text-center text-[13px] text-[#86868B]">
              所选周期暂无询盘记录
            </div>
            <div v-else class="space-y-3">
              <div v-for="r in platformRows" :key="r.label">
                <div class="mb-1 flex items-center justify-between text-[13px]">
                  <span class="flex items-center gap-2 font-medium text-[#1D1D1F]">
                    <span class="size-2.5 rounded-full" :style="{ background: r.color }"></span>
                    {{ r.label }}
                  </span>
                  <span class="font-semibold text-[#1D1D1F] tabular-nums">{{ r.n }}</span>
                </div>
                <div class="h-2 overflow-hidden rounded-full bg-[#F2F2F7]">
                  <div class="h-full rounded-full transition-all duration-500" :style="{ width: `${r.w}%`, background: r.color }" />
                </div>
              </div>
            </div>
          </section>
        </Col>
        <Col :xs="24" :lg="14">
          <section class="bo-card h-full">
            <div class="bo-card__head">
              <h3>国家 / 地区分布</h3>
              <span>新线索、新客户与成交转化</span>
            </div>
            <Table
              :columns="countryColumns"
              :data-source="data?.countries ?? []"
              row-key="countryCode"
              size="small"
              :pagination="{ pageSize: 6, size: 'small' }"
            >
              <template #bodyCell="{ column, record }">
                <span v-if="column.key === 'country'" class="font-medium text-[#1D1D1F]">
                  {{ countryLabel(record.countryCode) }}
                </span>
                <span v-else-if="column.key === 'deals' && record.deals > 0" class="ap-crm-pill ap-crm-pill--green tabular-nums">
                  {{ record.deals }}
                </span>
              </template>
              <template #emptyText>
                <div class="py-8 text-center text-xs text-[#86868B]">本期暂无新增国家分布数据</div>
              </template>
            </Table>
          </section>
        </Col>
      </Row>

      <!-- 按业务员明细 -->
      <section class="bo-card">
        <div class="bo-card__head">
          <div>
            <h3>团队成员接待与业绩</h3>
            <span>按业务员汇总进线、AI 协同与成交产出</span>
          </div>
          <button
            type="button"
            class="bo-export-btn"
            :disabled="!data?.users?.length"
            @click="exportUsers"
          >
            <IconifyIcon icon="lucide:download" class="size-3.5" />
            <span>导出 CSV</span>
          </button>
        </div>

        <Table
          :columns="userColumns"
          :data-source="data?.users ?? []"
          row-key="userId"
          size="middle"
          :pagination="false"
          :scroll="{ x: 1180 }"
        >
          <template #bodyCell="{ column, record }">
            <div v-if="column.key === 'name'" class="flex items-center gap-2">
              <span
                class="ap-crm-avatar"
                :style="{ background: crmAvatarBg(userName(record.userId)) }"
              >
                {{ crmInitial(userName(record.userId)) }}
              </span>
              <span class="font-semibold text-[#1D1D1F]">{{ userName(record.userId) }}</span>
            </div>
            <template v-else-if="column.key === 'ai'">
              <span class="font-semibold text-[#7C3AED] tabular-nums">{{ record.aiOut }}</span>
              <span class="ml-1 text-xs text-[#86868B] tabular-nums">
                ({{ record.out ? Math.round((record.aiOut / record.out) * 100) : 0 }}%)
              </span>
            </template>
            <button
              v-else-if="column.key === 'replyRate'"
              type="button"
              class="cursor-pointer border-0 bg-transparent p-0 font-semibold text-[#0071E3] tabular-nums hover:underline"
              :title="`已回 ${record.replied ?? 0} / 有效询盘 ${record.inquiries ?? 0}（点击查看明细）`"
              @click="openMetricDetail('reply', record.userId)"
            >
              {{ pct(record.replyRate, record.inquiries) }}
            </button>
            <button
              v-else-if="column.key === 'demandRate'"
              type="button"
              class="cursor-pointer border-0 bg-transparent p-0 font-semibold text-[#0284C7] tabular-nums hover:underline"
              :title="`已挖需 ${record.demandCaptured ?? 0} / 询盘机会 ${record.signalInquiries ?? 0}（点击查看识别依据）`"
              @click="openMetricDetail('demand', record.userId)"
            >
              {{ pct(record.demandRate, record.signalInquiries) }}
            </button>
            <button
              v-else-if="column.key === 'quoteRate'"
              type="button"
              class="cursor-pointer border-0 bg-transparent p-0 font-semibold text-[#D97706] tabular-nums hover:underline"
              :title="`已报价 ${record.quotedCount ?? 0} / 询盘机会 ${record.signalInquiries ?? 0}（点击查看识别依据）`"
              @click="openMetricDetail('quote', record.userId)"
            >
              {{ pct(record.quoteRate, record.signalInquiries) }}
            </button>
            <span v-else-if="column.key === 'orderAmount'" class="font-semibold text-[#1D1D1F] tabular-nums">
              {{ fmtMoney(record.orderAmount) }}
            </span>
          </template>
          <template #emptyText>
            <div class="py-10 text-center text-[13px] text-[#86868B]">
              本期暂无成员接待记录；可在「渠道」接入邮箱或 WhatsApp 后自动统计
            </div>
          </template>
        </Table>
        <div
          v-if="missingMembers.length"
          class="mt-2 px-1 text-[11.5px] text-[#86868B]"
        >
          另有 {{ missingMembers.length }}
          位成员的数据无法显示昵称（已删除、停用或不在当前可见范围），名称显示为「未知成员」；
          导出 CSV 同样如此。
        </div>
      </section>

      <!-- 智能触达效果分析板块（独立于全体询盘指标） -->
      <OutreachAnalytics :days="days" :user-id="userId" />

      <!-- 成交案例分享板块 -->
      <DealCaseShare />
    </Spin>

    <!-- 指标钻取明细弹窗 -->
    <Modal
      v-model:open="detailOpen"
      :title="detailTitle"
      :width="760"
      :footer="null"
      centered
      wrap-class-name="ap-modal-sheet"
    >
      <Spin :spinning="detailLoading">
        <Empty
          v-if="!detailLoading && detailList.length === 0"
          :image="Empty.PRESENTED_IMAGE_SIMPLE"
          description="所选周期内暂无命中记录"
        />
        <div v-else class="flex max-h-[60vh] flex-col gap-2.5 overflow-y-auto pr-1">
          <div
            v-for="(item, idx) in detailList"
            :key="`${item.channel}-${item.contact}-${idx}`"
            class="rounded-xl border border-solid border-black/[0.06] bg-[#F8F8FA] p-3"
          >
            <div class="mb-1 flex flex-wrap items-center justify-between gap-2">
              <div class="flex items-center gap-2">
                <span class="rounded-full bg-white px-2 py-0.5 text-[11px] font-semibold text-[#3A3A3C] shadow-xs">
                  {{ PLATFORM_META[item.channel]?.label ?? item.channel }}
                </span>
                <span class="text-[13px] font-semibold text-[#1D1D1F]">
                  {{ item.customerName || item.contact || '未知客户' }}
                </span>
                <span
                  v-if="item.matchedTag"
                  class="rounded-full bg-[#E8F2FF] px-2 py-0.5 text-[11px] font-semibold text-[#0071E3]"
                >
                  {{ item.matchedTag }}
                </span>
              </div>
              <div class="text-[11.5px] text-[#86868B] tabular-nums">
                <span v-if="item.ownerUserId">{{ userName(item.ownerUserId) }} · </span>
                <span>{{ (item.time || '').replace('T', ' ').slice(0, 16) }}</span>
              </div>
            </div>
            <div class="text-[12.5px] leading-relaxed text-[#515154]">
              {{ item.excerpt || '—' }}
            </div>
          </div>
        </div>
      </Spin>
    </Modal>
  </div>
</template>

<style scoped>
.bo-page {
  padding-top: 6px;
}

.bo-bar {
  display: flex;
  flex-wrap: wrap;
  gap: 12px;
  align-items: flex-end;
  justify-content: space-between;
  padding-bottom: 16px;
}

.bo-title {
  margin: 0;
  font-size: 23px;
  font-weight: 700;
  color: #1d1d1f;
  letter-spacing: -0.02em;
}

.bo-sub {
  margin-top: 3px;
  font-size: 12.5px;
  color: #6e6e73;
}

.bo-user-pill {
  display: inline-flex;
  gap: 4px;
  align-items: center;
  height: 34px;
  padding: 0 4px 0 12px;
  background: rgb(255 255 255 / 86%);
  border-radius: 999px;
  box-shadow:
    0 1px 2px rgb(0 0 0 / 4%),
    inset 0 0 0 0.5px rgb(0 0 0 / 8%);
}

.bo-period-seg {
  display: inline-flex;
  gap: 2px;
  padding: 3px;
  background: rgb(255 255 255 / 80%);
  border-radius: 999px;
  box-shadow:
    0 1px 2px rgb(0 0 0 / 4%),
    inset 0 0 0 0.5px rgb(0 0 0 / 8%);
}

.bo-period-seg button {
  height: 28px;
  padding: 0 13px;
  font-size: 12.5px;
  font-weight: 500;
  color: #6e6e73;
  cursor: pointer;
  background: transparent;
  border: 0;
  border-radius: 999px;
  transition: all var(--ap-dur-fast);
}

.bo-period-seg button.on {
  font-weight: 600;
  color: #fff;
  background: #1d1d1f;
}

.bo-kpi {
  display: flex;
  flex-direction: column;
  padding: 16px 18px;
  background: var(--ap-surface);
  border-radius: 18px;
  box-shadow: var(--ap-shadow-rest);
}

.bo-kpi__icon {
  display: grid;
  flex: none;
  place-items: center;
  width: 28px;
  height: 28px;
  border-radius: 9px;
}

.bo-kpi__icon.is-blue {
  color: #007aff;
  background: #e8f2ff;
}

.bo-kpi__icon.is-green {
  color: #1e8e3e;
  background: #eaf9ee;
}

.bo-kpi__icon.is-purple {
  color: #7c3aed;
  background: #f3eeff;
}

.bo-kpi__icon.is-amber {
  color: #b25e00;
  background: #fff4e0;
}

.bo-delta {
  display: inline-flex;
  align-items: center;
  height: 20px;
  padding: 0 7px;
  font-size: 11px;
  font-weight: 600;
  border-radius: 999px;
}

.bo-delta.is-up {
  color: #1e8e3e;
  background: #eaf9ee;
}

.bo-delta.is-down {
  color: #d70015;
  background: #ffeceb;
}

.bo-delta.is-flat {
  color: #6e6e73;
  background: #f2f2f7;
}

.bo-card {
  padding: 18px 20px;
  background: var(--ap-surface);
  border-radius: 20px;
  box-shadow: var(--ap-shadow-rest);
}

.bo-card__head {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  align-items: baseline;
  justify-content: space-between;
  margin-bottom: 14px;
}

.bo-card__head h3 {
  display: inline;
  margin: 0;
  font-size: 16px;
  font-weight: 700;
  color: #1d1d1f;
  letter-spacing: -0.015em;
}

.bo-card__head span {
  margin-left: 6px;
  font-size: 12px;
  color: #86868b;
}

.bo-export-btn {
  display: inline-flex;
  gap: 5px;
  align-items: center;
  height: 30px;
  padding: 0 12px;
  font-size: 12px;
  font-weight: 600;
  color: #007aff;
  cursor: pointer;
  background: #e8f2ff;
  border: 0;
  border-radius: 999px;
}

.bo-export-btn:disabled {
  cursor: not-allowed;
  opacity: 0.45;
}
</style>
