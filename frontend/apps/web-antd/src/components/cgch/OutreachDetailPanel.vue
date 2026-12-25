<script lang="ts" setup>
import type { OutreachCustomerDetail, OutreachTask } from '#/api/channel/outreach';

import { computed, ref, watch } from 'vue';

import { Button, message, Popconfirm, Spin, Tag, Textarea } from 'ant-design-vue';

import { fmtDateTime } from '#/utils/datetime';

import {
  deferOutreachTask,
  ensureOutreachPlan,
  generateOutreachDraft,
  getOutreachDetail,
  markOutreachDoNotContact,
  pauseOutreachPlan,
  resumeOutreachPlan,
  sendOutreachTask,
  skipOutreachTask,
} from '#/api/channel/outreach';
import OutreachProgressBar from '#/components/cgch/OutreachProgressBar.vue';

const props = withDefaults(
  defineProps<{
    customerId?: number | null;
    compact?: boolean;
  }>(),
  {
    customerId: null,
    compact: false,
  },
);

const emit = defineEmits<{
  (e: 'fill-draft', text: string): void;
  (e: 'updated'): void;
}>();

const loading = ref(false);
const detail = ref<OutreachCustomerDetail | null>(null);
const expanded = ref(!props.compact);
const busyTaskId = ref<number | null>(null);
const editingTaskId = ref<number | null>(null);
const draftText = ref('');
const ensuring = ref(false);

const activeTask = computed<OutreachTask | null>(() => {
  const list = detail.value?.tasks || [];
  return (
    list.find(
      (t) =>
        t.status === 'pending' ||
        t.status === 'draft_ready' ||
        t.status === 'failed',
    ) || null
  );
});

async function load() {
  if (!props.customerId) {
    detail.value = null;
    return;
  }
  loading.value = true;
  try {
    detail.value = await getOutreachDetail(props.customerId);
  } catch {
    detail.value = null;
  } finally {
    loading.value = false;
  }
}

watch(
  () => props.customerId,
  () => {
    editingTaskId.value = null;
    draftText.value = '';
    void load();
  },
  { immediate: true },
);

function fmtTime(t?: unknown) {
  return fmtDateTime(t, 'MM-DD HH:mm', '—');
}

function statusMeta(status: string): { label: string; color: string } {
  const map: Record<string, { label: string; color: string }> = {
    sent: { label: '已发送', color: 'green' },
    draft_ready: { label: '待确认', color: 'blue' },
    pending: { label: '待触达', color: 'default' },
    skipped: { label: '已跳过', color: 'default' },
    cancelled: { label: '已取消', color: 'default' },
    failed: { label: '需选模板/换渠道', color: 'red' },
  };
  return map[status] || { label: status, color: 'default' };
}

async function handleDraft(task: OutreachTask) {
  busyTaskId.value = task.id;
  try {
    const res = await generateOutreachDraft(task.id);
    draftText.value = res.draft || '';
    editingTaskId.value = task.id;
    task.draftContent = res.draft;
    task.status = 'draft_ready';
    message.success('本轮 AI 个性化草稿已生成，可直接确认发送或填入聊天框');
  } catch (err: any) {
    message.error(err?.message || '起草失败');
  } finally {
    busyTaskId.value = null;
  }
}

async function handleSend(task: OutreachTask) {
  const content =
    editingTaskId.value === task.id
      ? draftText.value
      : task.draftContent || '';
  if (!content.trim()) {
    message.warning('请先起草或填写触达内容');
    return;
  }
  busyTaskId.value = task.id;
  try {
    const res = await sendOutreachTask({
      taskId: task.id,
      content,
      sendMode: 'ai_assist',
    });
    if (res?.needTemplate) {
      message.warning(
        res.reason || '已超过 24 小时会话窗口，请在会话中选用 WhatsApp 模板或改发邮件',
      );
      await load();
    } else {
      message.success('触达消息已发送');
      editingTaskId.value = null;
      await load();
      emit('updated');
    }
  } catch (err: any) {
    message.error(err?.message || '发送失败');
    await load();
  } finally {
    busyTaskId.value = null;
  }
}

async function handleDefer(task: OutreachTask) {
  busyTaskId.value = task.id;
  try {
    await deferOutreachTask(task.id, 1);
    message.success('已延期 1 天');
    await load();
    emit('updated');
  } catch (err: any) {
    message.error(err?.message || '延期失败');
  } finally {
    busyTaskId.value = null;
  }
}

async function handleSkip(task: OutreachTask) {
  busyTaskId.value = task.id;
  try {
    await skipOutreachTask(task.id, '业务员手动跳过');
    message.success('已跳过本轮，进入下一节点');
    await load();
    emit('updated');
  } catch (err: any) {
    message.error(err?.message || '跳过失败');
  } finally {
    busyTaskId.value = null;
  }
}

async function handlePauseResume() {
  if (!props.customerId || !detail.value?.plan) return;
  try {
    if (detail.value.plan.status === 'paused') {
      await resumeOutreachPlan(props.customerId);
      message.success('已恢复智能触达计划（暂停期间已过期节点已自动跳过）');
    } else {
      await pauseOutreachPlan(props.customerId, '业务员手动暂停');
      message.success('已暂停智能触达计划');
    }
    await load();
    emit('updated');
  } catch (err: any) {
    message.error(err?.message || '操作失败');
  }
}

async function handleDoNotContact() {
  if (!props.customerId) return;
  try {
    await markOutreachDoNotContact(props.customerId, '业务员标记禁止触达');
    message.success('已加入禁止触达名单，后续不再提醒或发送');
    await load();
    emit('updated');
  } catch (err: any) {
    message.error(err?.message || '操作失败');
  }
}

async function handleEnsurePlan() {
  if (!props.customerId || ensuring.value) return;
  ensuring.value = true;
  try {
    const res = await ensureOutreachPlan(props.customerId);
    if (res?.created) {
      message.success('已建立 7 轮触达计划');
    } else {
      message.info(res?.reason || '该客户已有触达计划');
    }
    await load();
    emit('updated');
  } catch (err: any) {
    message.error(err?.message || '建立触达计划失败');
  } finally {
    ensuring.value = false;
  }
}

defineExpose({ reload: load });
</script>

<template>
  <div
    v-if="customerId"
    class="rounded-xl border border-[#e5e7eb] bg-white p-3"
  >
    <Spin :spinning="loading" size="small">
      <div class="flex items-center justify-between gap-2">
        <div class="text-[12.5px] font-semibold text-[#1d1d1f]">
          智能触达进度（7 轮）
        </div>
        <div v-if="detail?.plan" class="flex items-center gap-1.5">
          <button
            v-if="
              detail.plan.status === 'active' ||
              detail.plan.status === 'paused'
            "
            type="button"
            class="cursor-pointer border-none bg-transparent p-0 text-[11.5px] text-[#2563eb] hover:underline"
            @click="handlePauseResume"
          >
            {{ detail.plan.status === 'paused' ? '恢复' : '暂停' }}
          </button>
          <Popconfirm
            v-if="detail.plan.status !== 'do_not_contact'"
            title="确认将该客户加入禁止触达名单？"
            @confirm="handleDoNotContact"
          >
            <button
              type="button"
              class="cursor-pointer border-none bg-transparent p-0 text-[11.5px] text-[#dc2626] hover:underline"
            >
              禁联
            </button>
          </Popconfirm>
          <button
            type="button"
            class="cursor-pointer border-none bg-transparent p-0 text-[11.5px] text-[#64748b] hover:text-[#1e293b]"
            @click="expanded = !expanded"
          >
            {{ expanded ? '收起明细' : '展开明细' }}
          </button>
        </div>
      </div>

      <template v-if="detail?.plan && detail.progress">
        <div class="mt-2">
          <OutreachProgressBar
            :progress="detail.progress"
            :reminder="detail.reminder"
            :clickable="false"
          />
        </div>

        <div
          v-if="detail.reminder?.source === 'manual' && detail.reminder.primaryTime"
          class="mt-2 rounded-lg bg-[#fff7ed] px-2.5 py-1.5 text-[11.5px] text-[#c2410c]"
        >
          手动提醒优先：{{ fmtTime(detail.reminder.primaryTime) }}
          <span v-if="detail.reminder.deferredSystemTime">（系统自动触达已顺延）</span>
        </div>

        <div
          v-if="detail.plan.stopReason"
          class="mt-2 rounded-lg bg-[#f8fafc] px-2.5 py-1.5 text-[11.5px] text-[#475569]"
        >
          {{ detail.plan.stopReason }}
        </div>

        <!-- 快捷起草按钮 -->
        <div
          v-if="activeTask && detail.plan.status === 'active'"
          class="mt-2.5 flex flex-wrap items-center gap-1.5"
        >
          <Button
            size="small"
            type="primary"
            :loading="busyTaskId === activeTask.id"
            @click="handleDraft(activeTask)"
          >
            {{ activeTask.draftContent ? `重新起草第 ${activeTask.stepNo} 轮` : `AI 起草第 ${activeTask.stepNo} 轮` }}
          </Button>
          <Button
            v-if="activeTask.draftContent && editingTaskId !== activeTask.id"
            size="small"
            type="primary"
            ghost
            @click="
              draftText = activeTask.draftContent || '';
              editingTaskId = activeTask.id;
            "
          >
            查看/发送草稿
          </Button>
          <Button
            size="small"
            :loading="busyTaskId === activeTask.id"
            @click="handleDefer(activeTask)"
          >
            延期 1 天
          </Button>
          <Button
            size="small"
            :loading="busyTaskId === activeTask.id"
            @click="handleSkip(activeTask)"
          >
            跳过
          </Button>
        </div>

        <!-- 草稿确认区 -->
        <div
          v-if="editingTaskId && activeTask && editingTaskId === activeTask.id"
          class="mt-2.5 space-y-2 rounded-lg border border-[#dbeafe] bg-[#f8fafc] p-2.5"
        >
          <div class="text-[11.5px] font-medium text-[#1e40af]">
            第 {{ activeTask.stepNo }} 轮 · {{ activeTask.stepName }}（可修改后直接发送）
          </div>
          <Textarea v-model:value="draftText" :rows="3" class="text-[12px]" />
          <div class="flex items-center justify-end gap-1.5">
            <Button size="small" @click="editingTaskId = null">取消</Button>
            <Button
              v-if="compact"
              size="small"
              @click="
                emit('fill-draft', draftText);
                message.success('已填入聊天输入框');
              "
            >
              填入聊天框
            </Button>
            <Button
              size="small"
              type="primary"
              :loading="busyTaskId === activeTask.id"
              @click="handleSend(activeTask)"
            >
              确认发送
            </Button>
          </div>
        </div>

        <!-- 7 轮执行明细 -->
        <div
          v-if="expanded"
          class="mt-3 space-y-2 border-t border-[#f1f5f9] pt-2.5"
        >
          <div
            v-for="t in detail.tasks"
            :key="t.id"
            class="rounded-lg border border-[#f1f5f9] bg-[#fafafa] px-2.5 py-2 text-[11.5px]"
          >
            <div class="flex items-center justify-between gap-2">
              <span class="font-medium text-[#1e293b]">
                第 {{ t.stepNo }} 轮 · {{ t.stepName }}
              </span>
              <Tag :color="statusMeta(t.status).color" class="!mr-0 text-[10.5px]">
                {{ statusMeta(t.status).label }}
              </Tag>
            </div>
            <div v-if="t.purpose" class="mt-0.5 text-[11px] text-[#64748b]">
              目标：{{ t.purpose }}
            </div>
            <div class="mt-1 flex flex-wrap gap-x-3 gap-y-0.5 text-[11px] text-[#64748b]">
              <span>计划：{{ fmtTime(t.dueTime) }}</span>
              <span v-if="t.executedTime">实发：{{ fmtTime(t.executedTime) }}</span>
              <span v-if="t.channel">渠道：{{ t.channel }}</span>
              <span v-if="t.repliedAfter" class="font-medium text-[#16a34a]">
                ✓ 触达后客户已回复
              </span>
            </div>
            <div
              v-if="t.sentContent || t.draftContent"
              class="mt-1 line-clamp-3 whitespace-pre-wrap rounded bg-white px-2 py-1 text-[11px] text-[#334155]"
            >
              {{ t.sentContent || t.draftContent }}
            </div>
            <div v-if="t.failReason" class="mt-1 text-[11px] text-[#dc2626]">
              {{ t.failReason }}
            </div>
          </div>
        </div>
      </template>

      <div v-else class="mt-1.5 text-[12px] text-[#94a3b8]">
        暂无进行中的 7 轮触达计划（仅对「新询盘」阶段且我方首轮回复后未回复客户自动启用）。
        <div class="mt-2">
          <Button size="small" :loading="ensuring" @click="handleEnsurePlan">
            为 TA 建立 7 轮触达计划
          </Button>
        </div>
      </div>
    </Spin>
  </div>
</template>
