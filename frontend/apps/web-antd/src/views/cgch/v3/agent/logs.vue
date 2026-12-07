<script lang="ts" setup>
/**
 * 高级设置 · AI 回复记录（原「设置 → AI 接待设置」底部的审计日志迁移至此）：
 * 查看 AI 在 WhatsApp 与邮件渠道的自动回复、草稿起草与转人工原因记录。
 */
import type { ChannelAiApi } from '#/api/channel/ai';

import { onMounted, ref } from 'vue';

import { IconifyIcon } from '@vben/icons';

import { Button, Table, Tag } from 'ant-design-vue';

import { DRAFT_REASON, getDraftPage } from '#/api/channel/ai';
import { fmtDateTime } from '#/utils/datetime';

const logs = ref<ChannelAiApi.Draft[]>([]);
const total = ref(0);
const page = ref(1);
const loading = ref(false);

const STATUS: Record<string, { color: string; label: string }> = {
  sent: { color: 'green', label: '已发出' },
  pending: { color: 'orange', label: '待处理' },
  discarded: { color: 'default', label: '已放弃' },
};

const columns = [
  { title: '时间', dataIndex: 'createTime', key: 'time', width: 165 },
  { title: '渠道', key: 'channel', width: 95 },
  { title: '状态', key: 'status', width: 85 },
  { title: '原因', key: 'reason', width: 200 },
  { title: '回复内容', key: 'content' },
  { title: 'Token', key: 'tokens', width: 85 },
];

async function loadLogs() {
  loading.value = true;
  try {
    const res = await getDraftPage({ pageNo: page.value, pageSize: 10 });
    logs.value = res.list;
    total.value = res.total;
  } finally {
    loading.value = false;
  }
}

onMounted(() => {
  void loadLogs();
});
</script>

<template>
  <section class="lg-card">
    <div class="lg-head">
      <div>
        <h3 class="lg-title">AI 回复与起草日志</h3>
        <p class="lg-sub">
          追踪 AI 在 WhatsApp 和邮件中自动发出或留存草稿的每一条记录与 Token 消耗
        </p>
      </div>
      <Button size="small" :loading="loading" @click="loadLogs">
        <template #icon>
          <IconifyIcon icon="lucide:refresh-cw" class="size-3.5" />
        </template>
        刷新
      </Button>
    </div>

    <Table
      :columns="columns"
      :data-source="logs"
      :loading="loading"
      row-key="id"
      size="small"
      :pagination="{
        current: page,
        pageSize: 10,
        total,
        onChange: (p: number) => {
          page = p;
          loadLogs();
        },
      }"
    >
      <template #bodyCell="{ column, record }">
        <template v-if="column.key === 'time'">
          {{ fmtDateTime(record.createTime) }}
        </template>
        <template v-else-if="column.key === 'channel'">
          {{ record.channel === 'mail' ? '邮件' : 'WhatsApp' }}
        </template>
        <template v-else-if="column.key === 'status'">
          <Tag :color="STATUS[record.status]?.color">
            {{ STATUS[record.status]?.label || record.status }}
          </Tag>
        </template>
        <template v-else-if="column.key === 'reason'">
          <span v-if="record.reason">
            {{ DRAFT_REASON[record.reason] ?? record.reason }}
          </span>
          <span v-if="record.reasonDetail" class="text-[#636366]">
            （{{ record.reasonDetail }}）
          </span>
          <span v-if="!record.reason && !record.reasonDetail" class="text-[#636366]">
            —
          </span>
        </template>
        <template v-else-if="column.key === 'content'">
          <div class="line-clamp-2 whitespace-pre-wrap text-[13px] text-[#1D1D1F]">
            {{ record.content || '—' }}
          </div>
        </template>
        <template v-else-if="column.key === 'tokens'">
          <span class="text-xs tabular-nums text-[#636366]">
            {{ (record.promptTokens || 0) + (record.completionTokens || 0) }}
          </span>
        </template>
      </template>
      <template #emptyText>还没有 AI 回复记录</template>
    </Table>
  </section>
</template>

<style scoped>
.lg-card {
  padding: 18px 20px;
  background: #fff;
  border: 0.5px solid rgb(60 60 67 / 9%);
  border-radius: 18px;
  box-shadow: var(--ap-shadow-rest);
}

.lg-head {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 14px;
}

.lg-title {
  margin: 0;
  font-size: 15px;
  font-weight: 700;
  color: #1d1d1f;
}

.lg-sub {
  margin: 2px 0 0;
  font-size: 12px;
  color: #636366;
}
</style>
