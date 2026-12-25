<script lang="ts" setup>
import type {
  OutreachTodayItem,
  OutreachTodayResp,
} from '#/api/channel/outreach';

import { computed, onMounted, ref } from 'vue';
import { useRouter } from 'vue-router';

import { Button, message, Spin, Tag, Textarea } from 'ant-design-vue';

import { fmtDateTime } from '#/utils/datetime';

import {
  batchGenerateOutreachDraft,
  bootstrapOutreachPlans,
  deferOutreachTask,
  generateOutreachDraft,
  getOutreachToday,
  sendOutreachTask,
  skipOutreachTask,
} from '#/api/channel/outreach';

const router = useRouter();
const loading = ref(false);
const batchDrafting = ref(false);
const bootstrapping = ref(false);
const data = ref<OutreachTodayResp | null>(null);
const selectedStep = ref<number | undefined>(undefined);
const onlyOverdue = ref(false);

const busyTaskId = ref<number | null>(null);
const editingTaskId = ref<number | null>(null);
const draftMap = ref<Record<number, string>>({});

const summary = computed(
  () =>
    data.value?.summary || {
      dueCount: 0,
      overdueCount: 0,
      manualCount: 0,
      doneCount: 0,
      activatedCount: 0,
    },
);

const manualReminders = computed(() => data.value?.manualReminders || []);
const stepCounts = computed(() => data.value?.stepCounts || {});

const tasks = computed(() => {
  const list = data.value?.dueTasks || [];
  return list.filter((t) => {
    if (selectedStep.value !== undefined && t.stepNo !== selectedStep.value) {
      return false;
    }
    if (onlyOverdue.value && !t.overdue) {
      return false;
    }
    return true;
  });
});

async function load() {
  loading.value = true;
  try {
    data.value = await getOutreachToday();
    for (const t of data.value?.dueTasks || []) {
      if (t.draftContent && !draftMap.value[t.taskId]) {
        draftMap.value[t.taskId] = t.draftContent;
      }
    }
  } catch {
    data.value = null;
  } finally {
    loading.value = false;
  }
}

function fmtTime(t?: unknown) {
  return fmtDateTime(t, 'MM-DD HH:mm', '—');
}

async function handleBootstrap() {
  bootstrapping.value = true;
  try {
    const res = await bootstrapOutreachPlans();
    message.success(
      `老客户触达计划已同步：新建 ${res?.created ?? 0} 个计划（跳过已过期节点，不集中补发）`,
    );
    await load();
  } catch (err: any) {
    message.error(err?.message || '初始化失败');
  } finally {
    bootstrapping.value = false;
  }
}

async function handleBatchDraft() {
  const targetIds = tasks.value
    .filter((t) => !draftMap.value[t.taskId]?.trim())
    .slice(0, 15)
    .map((t) => t.taskId);
  if (!targetIds.length) {
    message.info('当前列表中的待触达任务均已有草稿');
    return;
  }
  batchDrafting.value = true;
  try {
    const res = await batchGenerateOutreachDraft(targetIds);
    let ok = 0;
    for (const r of res || []) {
      if (r.draft) {
        draftMap.value[r.taskId] = r.draft;
        ok++;
      }
    }
    message.success(`已为 ${ok} 位客户批量生成 AI 个性化触达草稿`);
    if (targetIds[0]) {
      editingTaskId.value = targetIds[0];
    }
  } catch (err: any) {
    message.error(err?.message || '批量起草失败');
  } finally {
    batchDrafting.value = false;
  }
}

async function handleDraft(item: OutreachTodayItem) {
  busyTaskId.value = item.taskId;
  try {
    const res = await generateOutreachDraft(item.taskId);
    draftMap.value[item.taskId] = res.draft || '';
    editingTaskId.value = item.taskId;
    message.success('AI 个性化草稿已生成');
  } catch (err: any) {
    message.error(err?.message || '起草失败');
  } finally {
    busyTaskId.value = null;
  }
}

async function handleSend(item: OutreachTodayItem) {
  const content = draftMap.value[item.taskId] || item.draftContent || '';
  if (!content.trim()) {
    message.warning('请先点击「AI 起草」生成或填写话术');
    return;
  }
  busyTaskId.value = item.taskId;
  try {
    const res = await sendOutreachTask({
      taskId: item.taskId,
      content,
      sendMode: 'ai_assist',
    });
    if (res?.needTemplate) {
      message.warning(
        res.reason || '超过 24 小时会话窗口，请点击「进会话」选择模板或改发邮件',
      );
      await load();
    } else {
      message.success(`已向 ${item.customerName} 发送第 ${item.stepNo} 轮触达`);
      editingTaskId.value = null;
      await load();
    }
  } catch (err: any) {
    message.error(err?.message || '发送失败');
    await load();
  } finally {
    busyTaskId.value = null;
  }
}

async function handleDefer(item: OutreachTodayItem) {
  busyTaskId.value = item.taskId;
  try {
    await deferOutreachTask(item.taskId, 1);
    message.success('已延期 1 天');
    await load();
  } catch (err: any) {
    message.error(err?.message || '延期失败');
  } finally {
    busyTaskId.value = null;
  }
}

async function handleSkip(item: OutreachTodayItem) {
  busyTaskId.value = item.taskId;
  try {
    await skipOutreachTask(item.taskId, '工作台手动跳过');
    message.success('已跳过本轮');
    await load();
  } catch (err: any) {
    message.error(err?.message || '跳过失败');
  } finally {
    busyTaskId.value = null;
  }
}

function goChat(customerId: number, conversationId?: number | null) {
  if (conversationId) {
    void router.push({
      path: '/v3/conversation',
      query: { conversationId: String(conversationId) },
    });
  } else {
    void router.push({
      path: '/v3/crm',
      query: { customerId: String(customerId) },
    });
  }
}

onMounted(load);
</script>

<template>
  <section class="rounded-2xl border border-[#e5e7eb] bg-white p-5 shadow-xs">
    <div class="flex flex-wrap items-center justify-between gap-3">
      <div>
        <div class="flex items-center gap-2">
          <h3 class="m-0 text-[16px] font-bold text-[#1d1d1f]">
            智能触达待办（7 轮新询盘跟进）
          </h3>
          <Tag color="blue">待触达 {{ summary.dueCount }}</Tag>
          <Tag v-if="summary.overdueCount > 0" color="red">
            已逾期 {{ summary.overdueCount }}
          </Tag>
          <Tag v-if="summary.manualCount > 0" color="orange">
            手动提醒优先 {{ summary.manualCount }}
          </Tag>
        </div>
        <p class="m-0 mt-1 text-[12px] text-[#64748b]">
          近 7 天已完成触达 {{ summary.doneCount }} 轮 · 触达后客户回复 {{ summary.activatedCount }} 位 · 手动提醒绝对优先，未到手动日期不自动打扰
        </p>
      </div>
      <div class="flex flex-wrap items-center gap-2">
        <Button size="small" :loading="bootstrapping" @click="handleBootstrap">
          同步老客户触达计划
        </Button>
        <Button
          size="small"
          type="primary"
          :loading="batchDrafting"
          :disabled="!tasks.length"
          @click="handleBatchDraft"
        >
          批量 AI 起草
        </Button>
      </div>
    </div>

    <!-- 手动提醒优先区 -->
    <div
      v-if="manualReminders.length"
      class="mt-4 rounded-xl border border-[#fed7aa] bg-[#fff7ed]/60 p-3"
    >
      <div class="mb-2 flex items-center justify-between">
        <span class="text-[12.5px] font-semibold text-[#c2410c]">
          手动设置的跟进提醒（最高优先级）
        </span>
        <span class="text-[11px] text-[#9a3412]">
          手动提醒未到期前，系统自动触达已自动顺延
        </span>
      </div>
      <div class="space-y-2">
        <div
          v-for="m in manualReminders"
          :key="m.customerId"
          class="flex flex-wrap items-center justify-between gap-3 rounded-lg bg-white px-3 py-2"
        >
          <div class="min-w-0 flex-1">
            <div class="flex items-center gap-2">
              <span class="font-medium text-[#1d1d1f]">{{ m.customerName }}</span>
              <Tag :color="m.overdue ? 'red' : 'orange'" class="!mr-0">
                {{ m.overdue ? '已逾期' : '手动提醒' }} · {{ fmtTime(m.dueTime) }}
              </Tag>
              <span v-if="m.demandProduct" class="truncate text-[12px] text-[#64748b]">
                {{ m.demandProduct }}
              </span>
            </div>
          </div>
          <Button
            size="small"
            type="primary"
            ghost
            @click="goChat(m.customerId, null)"
          >
            去跟进
          </Button>
        </div>
      </div>
    </div>

    <!-- 7 轮节点筛选栏 -->
    <div class="mt-4 flex flex-wrap items-center justify-between gap-2">
      <div class="flex flex-wrap items-center gap-1.5">
        <button
          type="button"
          class="cursor-pointer rounded-full border px-2.5 py-1 text-[12px] transition"
          :class="
            selectedStep === undefined
              ? 'border-[#2563eb] bg-[#eff6ff] font-medium text-[#2563eb]'
              : 'border-[#e5e7eb] bg-white text-[#475569] hover:border-[#cbd5e1]'
          "
          @click="selectedStep = undefined"
        >
          全部轮次（{{ summary.dueCount }}）
        </button>
        <button
          v-for="step in 7"
          :key="step"
          type="button"
          class="cursor-pointer rounded-full border px-2.5 py-1 text-[12px] transition"
          :class="
            selectedStep === step
              ? 'border-[#2563eb] bg-[#eff6ff] font-medium text-[#2563eb]'
              : 'border-[#e5e7eb] bg-white text-[#475569] hover:border-[#cbd5e1]'
          "
          @click="selectedStep = step"
        >
          第 {{ step }} 轮
          <span v-if="stepCounts[String(step)]" class="ml-0.5 font-semibold">
            ({{ stepCounts[String(step)] }})
          </span>
        </button>
      </div>

      <button
        type="button"
        class="cursor-pointer rounded-full border px-2.5 py-1 text-[12px] transition"
        :class="
          onlyOverdue
            ? 'border-[#dc2626] bg-[#fef2f2] font-medium text-[#dc2626]'
            : 'border-[#e5e7eb] bg-white text-[#64748b] hover:border-[#cbd5e1]'
        "
        @click="onlyOverdue = !onlyOverdue"
      >
        仅看逾期
      </button>
    </div>

    <!-- 待触达任务列表 -->
    <Spin :spinning="loading">
      <div v-if="tasks.length" class="mt-3 space-y-2.5">
        <div
          v-for="item in tasks"
          :key="item.taskId"
          class="rounded-xl border p-3 transition"
          :class="
            item.overdue
              ? 'border-[#fecaca] bg-[#fef2f2]/40'
              : 'border-[#e5e7eb] bg-[#fafafa]/60'
          "
        >
          <div class="flex flex-wrap items-center justify-between gap-3">
            <div class="min-w-0 flex-1 space-y-1">
              <div class="flex flex-wrap items-center gap-2">
                <span class="text-[13.5px] font-semibold text-[#1d1d1f]">
                  {{ item.customerName }}
                </span>
                <Tag :color="item.overdue ? 'red' : 'blue'" class="!mr-0">
                  第 {{ item.stepNo }} 轮 · {{ item.stepName }}
                </Tag>
                <Tag v-if="item.notDueYet" color="default" class="!mr-0">
                  未到点
                </Tag>
                <span class="text-[11.5px] text-[#64748b]">
                  计划 {{ fmtTime(item.dueTime) }}
                </span>
                <span v-if="item.demandProduct" class="truncate text-[12px] text-[#475569]">
                  · {{ item.demandProduct }}
                </span>
              </div>
              <div v-if="item.purpose" class="text-[12px] text-[#64748b]">
                本轮目标：{{ item.purpose }}
              </div>
              <div v-if="item.failReason" class="text-[11.5px] text-[#dc2626]">
                {{ item.failReason }}
              </div>
            </div>

            <div class="flex flex-wrap items-center gap-1.5">
              <Button
                size="small"
                type="primary"
                :loading="busyTaskId === item.taskId"
                @click="handleDraft(item)"
              >
                {{ draftMap[item.taskId] ? '重新起草' : 'AI 起草' }}
              </Button>
              <Button
                v-if="draftMap[item.taskId]"
                size="small"
                type="primary"
                ghost
                :loading="busyTaskId === item.taskId"
                @click="
                  editingTaskId =
                    editingTaskId === item.taskId ? null : item.taskId
                "
              >
                {{ editingTaskId === item.taskId ? '收起草稿' : '查看/发送' }}
              </Button>
              <Button
                size="small"
                :loading="busyTaskId === item.taskId"
                @click="handleDefer(item)"
              >
                延期
              </Button>
              <Button
                size="small"
                :loading="busyTaskId === item.taskId"
                @click="handleSkip(item)"
              >
                跳过
              </Button>
              <Button
                size="small"
                @click="goChat(item.customerId, item.conversationId)"
              >
                进会话
              </Button>
            </div>
          </div>

          <div
            v-if="editingTaskId === item.taskId"
            class="mt-3 space-y-2 rounded-lg border border-[#dbeafe] bg-white p-3"
          >
            <Textarea
              v-model:value="draftMap[item.taskId]"
              :rows="3"
              placeholder="点击上方「AI 起草」自动生成，或直接编辑本轮触达内容"
            />
            <div class="flex items-center justify-between">
              <span class="text-[11.5px] text-[#64748b]">
                发送前系统会自动校验客户是否已回复、已推进阶段或超过 24h 会话窗口
              </span>
              <div class="flex items-center gap-2">
                <Button size="small" @click="editingTaskId = null">收起</Button>
                <Button
                  size="small"
                  type="primary"
                  :loading="busyTaskId === item.taskId"
                  @click="handleSend(item)"
                >
                  确认发送
                </Button>
              </div>
            </div>
          </div>
        </div>
      </div>
      <div
        v-else
        class="mt-4 rounded-xl bg-[#f8fafc] py-6 text-center text-[12.5px] text-[#94a3b8]"
      >
        当前没有今天到期或已逾期的待触达客户；如您有历史新询盘老客户，可点击右上角「同步老客户触达计划」一键启用。
      </div>
    </Spin>
  </section>
</template>
