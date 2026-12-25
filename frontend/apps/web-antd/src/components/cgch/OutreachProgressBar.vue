<script lang="ts" setup>
import type { OutreachProgress, OutreachReminder } from '#/api/channel/outreach';

import { computed } from 'vue';

import { Popover } from 'ant-design-vue';

import { fmtDateTime } from '#/utils/datetime';

const props = withDefaults(
  defineProps<{
    progress?: OutreachProgress | null;
    reminder?: OutreachReminder | null;
    compact?: boolean;
    clickable?: boolean;
  }>(),
  {
    progress: null,
    reminder: null,
    compact: false,
    clickable: true,
  },
);

const emit = defineEmits<{
  (e: 'click'): void;
}>();

const toneClass = computed(() => {
  const tone = props.progress?.tone || 'gray';
  if (tone === 'red') return 'text-[#dc2626]';
  if (tone === 'green') return 'text-[#16a34a]';
  if (tone === 'blue') return 'text-[#2563eb]';
  if (tone === 'orange') return 'text-[#d97706]';
  return 'text-[#64748b]';
});

const segColor = (color: string) => {
  if (color === 'green') return '#22c55e';
  if (color === 'blue') return '#3b82f6';
  if (color === 'red') return '#ef4444';
  return '#e2e8f0';
};

const statusLabel = (s: string) => {
  const map: Record<string, string> = {
    sent: '已发送',
    pending: '待发送',
    draft_ready: '草稿已生成',
    skipped: '已跳过',
    cancelled: '已取消',
    failed: '发送失败',
    upcoming: '未到时间',
  };
  return map[s] || s;
};

const fmtTime = (t?: unknown) => fmtDateTime(t, 'MM-DD HH:mm', '—');
</script>

<template>
  <Popover
    v-if="progress"
    placement="top"
    :overlay-inner-style="{ padding: '10px 12px', maxWidth: '300px' }"
  >
    <template #content>
      <div class="space-y-1.5 text-[12px]">
        <div class="flex items-center justify-between gap-3">
          <span class="font-semibold" :class="toneClass">{{ progress.label }}</span>
          <span class="text-[11px] text-[#64748b]">
            {{ progress.completedSteps }}/{{ progress.totalSteps }} 轮
          </span>
        </div>
        <div
          v-if="reminder?.source === 'manual' && reminder.primaryTime"
          class="rounded bg-[#fff7ed] px-2 py-1 text-[11px] text-[#c2410c]"
        >
          手动提醒优先：{{ fmtTime(reminder.primaryTime) }}
          <span v-if="reminder.deferredSystemTime">（系统触达已顺延）</span>
        </div>
        <div
          v-else-if="progress.nextDueTime"
          class="text-[11px] text-[#475569]"
        >
          下一节点：{{ fmtTime(progress.nextDueTime) }}
        </div>
        <div class="mt-1 space-y-1 border-t border-[#f1f5f9] pt-1.5">
          <div
            v-for="seg in progress.segments"
            :key="seg.stepNo"
            class="flex items-center justify-between gap-2 text-[11px]"
          >
            <div class="flex min-w-0 items-center gap-1.5">
              <span
                class="inline-block h-2 w-2 shrink-0 rounded-full"
                :style="{ backgroundColor: segColor(seg.color) }"
              />
              <span class="truncate font-medium text-[#1e293b]">
                {{ seg.stepNo }}. {{ seg.name }}
              </span>
            </div>
            <span class="shrink-0 text-[#64748b]">
              {{ statusLabel(seg.status) }}
              <template v-if="seg.executedTime">· {{ fmtTime(seg.executedTime) }}</template>
              <template v-else-if="seg.dueTime">· {{ fmtTime(seg.dueTime) }}</template>
            </span>
          </div>
        </div>
      </div>
    </template>

    <div
      class="inline-flex w-full flex-col gap-1 select-none"
      :class="[
        compact ? 'max-w-[140px]' : 'max-w-[180px]',
        clickable ? 'cursor-pointer' : '',
      ]"
      @click="clickable && emit('click')"
    >
      <div class="flex items-center justify-between gap-1 text-[11.5px] leading-tight">
        <span class="truncate font-medium" :class="toneClass">
          {{ progress.label }}
        </span>
      </div>
      <div class="flex w-full items-center gap-[3px]">
        <span
          v-for="seg in progress.segments"
          :key="seg.stepNo"
          class="h-[5px] flex-1 rounded-full transition-colors"
          :style="{ backgroundColor: segColor(seg.color) }"
        />
      </div>
    </div>
  </Popover>
  <span v-else class="text-[12px] text-[#94a3b8]">—</span>
</template>
