<script lang="ts" setup>
import type { OutreachAnalyticsResp } from '#/api/channel/outreach';

import { computed, ref, watch } from 'vue';

import { Button, message, Spin, Table, Tag } from 'ant-design-vue';

import { getOutreachAnalytics } from '#/api/channel/outreach';

const props = withDefaults(
  defineProps<{
    days?: number;
    userId?: number;
  }>(),
  {
    days: 30,
    userId: undefined,
  },
);

const loading = ref(false);
const data = ref<OutreachAnalyticsResp | null>(null);

const pct = (v?: number) => `${Math.round((v || 0) * 1000) / 10}%`;

const steps = computed(() =>
  (data.value?.steps || []).map((s) => ({
    ...s,
    replyRate: s.sent > 0 ? Math.round((s.activated / s.sent) * 1000) / 10 : 0,
  })),
);

const columns = [
  { title: '触达轮次', dataIndex: 'stepNo', key: 'stepNo' },
  { title: '应触达任务', dataIndex: 'due', key: 'due', align: 'right' as const },
  { title: '已发送', dataIndex: 'sent', key: 'sent', align: 'right' as const },
  { title: '已逾期', dataIndex: 'overdue', key: 'overdue', align: 'right' as const },
  { title: '触达后回复', dataIndex: 'activated', key: 'activated', align: 'right' as const },
  { title: '单轮回复率', dataIndex: 'replyRate', key: 'replyRate', align: 'right' as const },
];

async function load() {
  loading.value = true;
  try {
    data.value = await getOutreachAnalytics({
      days: props.days,
      userId: props.userId,
    });
  } catch {
    data.value = null;
  } finally {
    loading.value = false;
  }
}

watch(
  () => [props.days, props.userId],
  () => {
    void load();
  },
  { immediate: true },
);

function exportCsv() {
  if (!steps.value.length) {
    message.info('暂无可导出的智能触达数据');
    return;
  }
  const header = ['轮次', '应触达任务', '已发送', '已逾期', '触达后回复', '单轮回复率(%)'];
  const rows = steps.value.map((s) => [
    `第${s.stepNo}轮`,
    s.due,
    s.sent,
    s.overdue,
    s.activated,
    s.replyRate,
  ]);
  const csv = [header, ...rows].map((r) => r.join(',')).join('\n');
  const blob = new Blob([`\uFEFF${csv}`], { type: 'text/csv;charset=utf-8;' });
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = `smart-outreach-analytics-${props.days}d.csv`;
  a.click();
  URL.revokeObjectURL(url);
}
</script>

<template>
  <section class="rounded-2xl border border-[#e5e7eb] bg-white p-5">
    <div class="flex flex-wrap items-start justify-between gap-3">
      <div>
        <div class="flex items-center gap-2">
          <h3 class="m-0 text-[16px] font-bold text-[#1d1d1f]">
            智能触达效果分析（7 轮新询盘触达）
          </h3>
          <Tag color="blue">近 {{ days }} 天</Tag>
          <Tag color="green">独立归因分母</Tag>
        </div>
        <p class="m-0 mt-1 text-[12px] text-[#64748b]">
          本区指标分母均为「实际触达客户数」（7 天回复归因、30 天成交归因），与上方「全体询盘回复率 / 报价率」相互独立。
        </p>
      </div>
      <Button size="small" @click="exportCsv">导出报表 CSV</Button>
    </div>

    <Spin :spinning="loading">
      <div class="mt-4 grid grid-cols-2 gap-3 sm:grid-cols-3 lg:grid-cols-6">
        <div class="rounded-xl bg-[#f8fafc] p-3">
          <div class="text-[11.5px] text-[#64748b]">已触达 / 应触达客户</div>
          <div class="mt-1 text-[18px] font-bold text-[#0f172a]">
            {{ data?.sentCustomers ?? 0 }}
            <span class="text-[12px] font-normal text-[#94a3b8]">
              / {{ data?.dueCustomers ?? 0 }}
            </span>
          </div>
          <div class="mt-0.5 text-[11px] text-[#64748b]">
            任务执行率 {{ pct(data?.execRate) }}
          </div>
        </div>

        <div class="rounded-xl bg-[#f8fafc] p-3">
          <div class="text-[11.5px] text-[#64748b]">已逾期任务</div>
          <div
            class="mt-1 text-[18px] font-bold"
            :class="(data?.overdueTasks ?? 0) > 0 ? 'text-[#dc2626]' : 'text-[#0f172a]'"
          >
            {{ data?.overdueTasks ?? 0 }}
          </div>
          <div class="mt-0.5 text-[11px] text-[#64748b]">超 24h 宽限未发</div>
        </div>

        <div class="rounded-xl bg-[#f0fdf4] p-3">
          <div class="text-[11.5px] text-[#15803d]">客户激活率（7 天）</div>
          <div class="mt-1 text-[18px] font-bold text-[#16a34a]">
            {{ pct(data?.activationRate) }}
          </div>
          <div class="mt-0.5 text-[11px] text-[#15803d]">
            回复 {{ data?.activatedCustomers ?? 0 }} 人
          </div>
        </div>

        <div class="rounded-xl bg-[#f8fafc] p-3">
          <div class="text-[11.5px] text-[#64748b]">挖需求占比</div>
          <div class="mt-1 text-[18px] font-bold text-[#0f172a]">
            {{ pct(data?.demandRate) }}
          </div>
          <div class="mt-0.5 text-[11px] text-[#64748b]">
            {{ data?.demandCustomers ?? 0 }} 人明确需求
          </div>
        </div>

        <div class="rounded-xl bg-[#f8fafc] p-3">
          <div class="text-[11.5px] text-[#64748b]">触达后报价率</div>
          <div class="mt-1 text-[18px] font-bold text-[#0f172a]">
            {{ pct(data?.quoteRate) }}
          </div>
          <div class="mt-0.5 text-[11px] text-[#64748b]">
            {{ data?.quoteCustomers ?? 0 }} 人已报价
          </div>
        </div>

        <div class="rounded-xl bg-[#eff6ff] p-3">
          <div class="text-[11.5px] text-[#1d4ed8]">触达成交率（30 天）</div>
          <div class="mt-1 text-[18px] font-bold text-[#2563eb]">
            {{ pct(data?.winRate) }}
          </div>
          <div class="mt-0.5 text-[11px] text-[#1d4ed8]">
            {{ data?.wonCustomers ?? 0 }} 单 · ${{ Number(data?.dealAmount || 0).toLocaleString() }}
          </div>
        </div>
      </div>

      <div class="mt-4">
        <Table
          :columns="columns"
          :data-source="steps"
          :pagination="false"
          row-key="stepNo"
          size="small"
        >
          <template #bodyCell="{ column, record }">
            <template v-if="column.key === 'stepNo'">
              <span class="font-medium text-[#1e293b]">
                第 {{ record.stepNo }} 轮
              </span>
            </template>
            <template v-else-if="column.key === 'overdue'">
              <span
                :class="
                  record.overdue > 0 ? 'font-semibold text-[#dc2626]' : 'text-[#64748b]'
                "
              >
                {{ record.overdue }}
              </span>
            </template>
            <template v-else-if="column.key === 'replyRate'">
              <span class="font-semibold text-[#16a34a]">{{ record.replyRate }}%</span>
            </template>
          </template>
        </Table>
      </div>
    </Spin>
  </section>
</template>
