<script lang="ts" setup>
import type { ChannelAiApi } from '#/api/channel/ai';

import { computed, onMounted, ref } from 'vue';

import { IconifyIcon } from '@vben/icons';

import { Button, Empty, Input, message, Popconfirm, Spin, Switch } from 'ant-design-vue';

import {
  consolidateMyMemories,
  deleteMyMaterial,
  getMyMaterials,
  saveMyMaterial,
  teachMyMemory,
} from '#/api/channel/ai';

const MEMORY_PREFIX = '【长期记忆】';

const loading = ref(false);
const saving = ref(false);
const consolidating = ref(false);
const memories = ref<ChannelAiApi.Knowledge[]>([]);
const quickInput = ref('');
const editingId = ref<number | null>(null);
const editDraft = ref('');

const isMemoryItem = (k: ChannelAiApi.Knowledge) => {
  const t = k.title || '';
  return (
    k.category === 'memory' ||
    t.startsWith(MEMORY_PREFIX) ||
    t.startsWith('【红线') ||
    t.startsWith('【场景')
  );
};

function parseMeta(k: ChannelAiApi.Knowledge) {
  const t = k.title || '';
  const isScenario = t.startsWith('【场景') && !(k.sort && k.sort > 0);
  const topicMatch = t.match(/^【(?:红线|场景)·([^】]+)】/);
  return {
    tierLabel: isScenario ? '特定场景' : '通用规矩',
    isScenario,
    topic: topicMatch?.[1] || '',
  };
}

const activeCount = computed(
  () => memories.value.filter((m) => m.enabled !== false).length,
);

async function reload() {
  loading.value = true;
  try {
    const list = await getMyMaterials();
    memories.value = list.filter(isMemoryItem).reverse();
  } finally {
    loading.value = false;
  }
}

async function addMemory() {
  const raw = quickInput.value.trim();
  if (!raw || saving.value) return;
  saving.value = true;
  try {
    try {
      const res = await teachMyMemory(raw);
      message.success(
        res.action === 'UPDATE'
          ? `已更新记忆（${res.topic || '业务规范'}）`
          : `已记住（${res.topic || '业务规范'}）`,
      );
    } catch {
      const shortTitle = raw.length > 26 ? `${raw.slice(0, 26)}…` : raw;
      await saveMyMaterial({
        type: 'faq',
        category: 'memory',
        title: `${MEMORY_PREFIX}${shortTitle}`,
        content: raw,
        enabled: true,
      });
      message.success('已记入我的 AI 长期记忆');
    }
    quickInput.value = '';
    await reload();
  } finally {
    saving.value = false;
  }
}

async function toggleMemory(item: ChannelAiApi.Knowledge, enabled: boolean) {
  const prev = item.enabled;
  item.enabled = enabled;
  try {
    await saveMyMaterial({ ...item, enabled });
    message.success(enabled ? '已启用该条记忆' : '已暂停该条记忆');
  } catch {
    item.enabled = prev;
  }
}

function startEdit(item: ChannelAiApi.Knowledge) {
  editingId.value = item.id ?? null;
  editDraft.value = item.content;
}

async function saveEdit(item: ChannelAiApi.Knowledge) {
  const next = editDraft.value.trim();
  if (!next) {
    message.warning('记忆内容不能为空');
    return;
  }
  const shortTitle = next.length > 26 ? `${next.slice(0, 26)}…` : next;
  const oldTitle = item.title || '';
  const prefixMatch = oldTitle.match(/^(【[^】]+】)/);
  const kwMatch = oldTitle.match(/(\s*\([^()]+\)\s*)$/);
  const keptPrefix = prefixMatch?.[1] || MEMORY_PREFIX;
  const keptKw = kwMatch?.[1] ? kwMatch[1].trimEnd() : '';
  await saveMyMaterial({
    ...item,
    title: `${keptPrefix}${shortTitle}${keptKw}`,
    content: next,
  });
  editingId.value = null;
  message.success('记忆已更新，下次生成回复立即生效');
  await reload();
}

async function removeMemory(id?: number) {
  if (!id) return;
  await deleteMyMaterial(id);
  message.success('已删除该条记忆');
  await reload();
}

async function handleConsolidate() {
  if (consolidating.value) return;
  consolidating.value = true;
  try {
    const res = await consolidateMyMemories();
    if (res.merged) {
      message.success(`整理完成：已将 ${res.before} 条记忆精简为 ${res.after} 条核心规则`);
      await reload();
    } else {
      message.info('当前记忆已很精炼，无需合并');
    }
  } finally {
    consolidating.value = false;
  }
}

onMounted(() => {
  void reload();
});

defineExpose({ reload });
</script>

<template>
  <div class="flex min-h-0 flex-1 flex-col gap-2.5">
    <div class="flex items-center justify-between gap-2">
      <div class="text-[11.5px] text-[#6E6E73]">
        已生效 <b class="text-[#7C3AED]">{{ activeCount }}</b> / {{ memories.length }} 条（与「调教与长期记忆」实时同步）
      </div>
      <button
        v-if="memories.length >= 3"
        type="button"
        class="shrink-0 cursor-pointer rounded-md border-0 bg-[#F5F3FF] px-2 py-0.5 text-[11px] font-medium text-[#7C3AED] hover:bg-[#EDE9FE]"
        :disabled="consolidating"
        @click="handleConsolidate"
      >
        {{ consolidating ? '整理中…' : '整理去重' }}
      </button>
    </div>

    <div class="flex flex-col gap-1.5 rounded-xl border border-solid border-[#7C3AED]/20 bg-[#FAF8FF] p-2.5">
      <Input.TextArea
        v-model:value="quickInput"
        :auto-size="{ minRows: 2, maxRows: 4 }"
        :maxlength="400"
        placeholder="直接写一条新规矩给 AI（如：不接 100 件以下散单，先推样品）"
        class="!rounded-lg !border-[#7C3AED]/20 !bg-white !text-[12px]"
      />
      <div class="flex justify-end">
        <Button
          type="primary"
          size="small"
          shape="round"
          class="!border-[#7C3AED] !bg-[#7C3AED]"
          :loading="saving"
          :disabled="!quickInput.trim()"
          @click="addMemory"
        >
          记住这条规矩
        </Button>
      </div>
    </div>

    <Spin :spinning="loading" wrapper-class-name="flex-1 min-h-0 overflow-y-auto">
      <Empty
        v-if="!loading && memories.length === 0"
        :image="Empty.PRESENTED_IMAGE_SIMPLE"
        description="还没有个人调教记忆，可在下方输入框切到「调教 AI」随时教它"
      />
      <div v-else class="flex flex-col gap-2 pb-2">
        <div
          v-for="item in memories"
          :key="item.id"
          class="flex flex-col gap-1.5 rounded-xl border border-solid border-black/[0.06] bg-[#F8F8FA] p-2.5 transition"
          :class="{ 'opacity-55': item.enabled === false }"
        >
          <div class="flex items-center justify-between gap-2">
            <div class="flex min-w-0 items-center gap-1">
              <span
                class="shrink-0 rounded-full px-1.5 py-0.5 text-[10px] font-semibold"
                :class="
                  parseMeta(item).isScenario
                    ? 'bg-[#EEF2FF] text-[#4F46E5]'
                    : 'bg-[#F5F3FF] text-[#7C3AED]'
                "
              >
                {{ parseMeta(item).tierLabel }}
              </span>
              <span
                v-if="parseMeta(item).topic"
                class="truncate text-[11px] font-medium text-[#6E6E73]"
              >
                {{ parseMeta(item).topic }}
              </span>
            </div>
            <div class="flex shrink-0 items-center gap-1.5">
              <Switch
                size="small"
                :checked="item.enabled !== false"
                @change="(v: any) => toggleMemory(item, Boolean(v))"
              />
              <button
                type="button"
                class="cursor-pointer border-0 bg-transparent p-0.5 text-[#86868B] hover:text-[#1D1D1F]"
                title="编辑"
                @click="startEdit(item)"
              >
                <IconifyIcon icon="lucide:pencil" class="size-3.5" />
              </button>
              <Popconfirm
                title="确定删除这条记忆吗？"
                ok-text="删除"
                cancel-text="取消"
                @confirm="removeMemory(item.id)"
              >
                <button
                  type="button"
                  class="cursor-pointer border-0 bg-transparent p-0.5 text-[#86868B] hover:text-[#D70015]"
                  title="删除"
                >
                  <IconifyIcon icon="lucide:trash-2" class="size-3.5" />
                </button>
              </Popconfirm>
            </div>
          </div>

          <template v-if="editingId === item.id">
            <Input.TextArea
              v-model:value="editDraft"
              :auto-size="{ minRows: 2, maxRows: 5 }"
              class="!text-[12px]"
            />
            <div class="flex justify-end gap-1.5">
              <Button size="small" @click="editingId = null">取消</Button>
              <Button
                type="primary"
                size="small"
                class="!border-[#7C3AED] !bg-[#7C3AED]"
                @click="saveEdit(item)"
              >
                保存
              </Button>
            </div>
          </template>
          <div
            v-else
            class="whitespace-pre-wrap text-[12px] leading-[18px] text-[#1D1D1F]"
          >
            {{ item.content }}
          </div>
        </div>
      </div>
    </Spin>
  </div>
</template>
