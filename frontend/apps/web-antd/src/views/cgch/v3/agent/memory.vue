<script lang="ts" setup>
/**
 * 步骤 4 · 调教与长期记忆（像教新员工一样用对话持续调教 AI）：
 * 1. 对话式纠偏框：直接用大白话告诉 AI 哪里答得不好、以后该怎么回，AI 立刻确认并永久写入长期记忆；
 * 2. 长期记忆清单：透明展示 AI 已记住的全部纠偏经验，支持随时编辑、启停或删除。
 */
import type { ChannelAiApi } from '#/api/channel/ai';

import { computed, onMounted, ref } from 'vue';

import { IconifyIcon } from '@vben/icons';

import { Input, message, Popconfirm, Switch } from 'ant-design-vue';

import {
  consolidateMemories,
  consolidateMyMemories,
  deleteKnowledge,
  deleteMyMaterial,
  getKnowledgeList,
  getMyMaterials,
  saveKnowledge,
  saveMyMaterial,
  teachMemory,
  teachMyMemory,
} from '#/api/channel/ai';

import { sharedAgentName } from './use-settings';

const MEMORY_PREFIX = '【长期记忆】';

const scope = ref<'enterprise' | 'personal'>('enterprise');
const loading = ref(false);
const saving = ref(false);
const consolidating = ref(false);
const memories = ref<ChannelAiApi.Knowledge[]>([]);
const teachInput = ref('');
const editingId = ref<number | null>(null);
const editDraft = ref('');

interface CoachTurn {
  role: 'ai' | 'user';
  text: string;
}
const coachLog = ref<CoachTurn[]>([]);

const QUICK_EXAMPLES = [
  '以后客户问有没有折扣，不要直接拒绝，先问清楚预计采购量和目标交期再回复。',
  '欧美客户问生产交期统一回复 15-20 天，不要随便承诺 7 天发货。',
  '我们不接 100 件以下的零售散单，遇到小单礼貌说明 MOQ 为 100 件，并推荐样品试单方案。',
];

const isMemoryItem = (k: ChannelAiApi.Knowledge) => {
  const t = k.title || '';
  return (
    k.category === 'memory' ||
    t.startsWith(MEMORY_PREFIX) ||
    t.startsWith('【红线') ||
    t.startsWith('【场景')
  );
};

function parseMemoryMeta(k: ChannelAiApi.Knowledge) {
  const t = k.title || '';
  const isScenario = t.startsWith('【场景') && !(k.sort && k.sort > 0);
  const topicMatch = t.match(/^【(?:红线|场景)·([^】]+)】/);
  const topic = topicMatch?.[1] || '';
  return {
    tierLabel: isScenario ? '场景按需召回' : '全局红线',
    isScenario,
    topic,
  };
}

const activeCount = computed(
  () => memories.value.filter((m) => m.enabled !== false).length,
);
const globalCount = computed(
  () =>
    memories.value.filter(
      (m) => m.enabled !== false && !parseMemoryMeta(m).isScenario,
    ).length,
);
const scenarioCount = computed(
  () =>
    memories.value.filter(
      (m) => m.enabled !== false && parseMemoryMeta(m).isScenario,
    ).length,
);

async function loadMemories() {
  loading.value = true;
  try {
    const list =
      scope.value === 'enterprise'
        ? await getKnowledgeList('faq')
        : await getMyMaterials();
    memories.value = list.filter(isMemoryItem).reverse();
  } finally {
    loading.value = false;
  }
}

function switchScope(next: 'enterprise' | 'personal') {
  if (scope.value === next) return;
  scope.value = next;
  editingId.value = null;
  coachLog.value = [];
  void loadMemories();
}

async function teach(presetText?: string) {
  const raw = (presetText ?? teachInput.value).trim();
  if (!raw || saving.value) return;
  saving.value = true;
  teachInput.value = '';
  coachLog.value.push({ role: 'user', text: raw });
  try {
    let replyText = '';
    try {
      const res =
        scope.value === 'enterprise'
          ? await teachMemory(raw)
          : await teachMyMemory(raw);
      const actionTag =
        res.action === 'UPDATE' ? '已自动更新覆盖旧规矩' : '已新增记入活笔记本';
      const tierTag =
        res.tier === 'SCENARIO' ? '场景按需召回' : '全局红线必带';
      replyText =
        res.reply ||
        `${actionTag}（${res.topic || '业务规范'} · ${tierTag}）：${res.rule}`;
      message.success(
        res.action === 'UPDATE'
          ? `已自动覆盖冲突旧记忆（${res.topic}）`
          : `已记入${tierTag}（${res.topic}）`,
      );
    } catch {
      // 兼容远端尚未部署 /memory/teach 时的平滑降级
      const shortTitle = raw.length > 26 ? `${raw.slice(0, 26)}…` : raw;
      const payload: ChannelAiApi.Knowledge = {
        type: 'faq',
        category: 'memory',
        title: `${MEMORY_PREFIX}${shortTitle}`,
        content: raw,
        enabled: true,
      };
      if (scope.value === 'enterprise') {
        await saveKnowledge(payload);
      } else {
        await saveMyMaterial(payload);
      }
      replyText =
        scope.value === 'enterprise'
          ? '好的，已记入【公司统一规矩】，后续全团队回复将自动遵守。'
          : '好的，已记入【我的个人习惯】，后续仅在你负责的会话生效。';
      message.success('已记入 AI 长期记忆');
    }
    coachLog.value.push({ role: 'ai', text: replyText });
    await loadMemories();
  } catch {
    teachInput.value = raw;
    coachLog.value.pop();
  } finally {
    saving.value = false;
  }
}

async function toggleMemory(item: ChannelAiApi.Knowledge, enabled: boolean) {
  const prev = item.enabled;
  item.enabled = enabled;
  try {
    if (scope.value === 'enterprise') {
      await saveKnowledge({ ...item, enabled });
    } else {
      await saveMyMaterial({ ...item, enabled });
    }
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
  const payload = {
    ...item,
    title: `${MEMORY_PREFIX}${shortTitle}`,
    content: next,
  };
  if (scope.value === 'enterprise') {
    await saveKnowledge(payload);
  } else {
    await saveMyMaterial(payload);
  }
  editingId.value = null;
  message.success('长期记忆已更新');
  await loadMemories();
}

async function removeMemory(id?: number) {
  if (!id) return;
  if (scope.value === 'enterprise') {
    await deleteKnowledge(id);
  } else {
    await deleteMyMaterial(id);
  }
  message.success('已忘掉该条记忆');
  await loadMemories();
}

async function handleConsolidate() {
  if (consolidating.value) return;
  consolidating.value = true;
  try {
    const res =
      scope.value === 'enterprise'
        ? await consolidateMemories()
        : await consolidateMyMemories();
    if (res.merged) {
      message.success(`整理完成：已将 ${res.before} 条零散记忆合并精简为 ${res.after} 条核心规则`);
      await loadMemories();
    } else {
      message.info('当前记忆已经足够精简，无需合并');
    }
  } finally {
    consolidating.value = false;
  }
}

function onKeydown(e: KeyboardEvent) {
  if (e.key === 'Enter' && !e.shiftKey && !e.isComposing) {
    e.preventDefault();
    void teach();
  }
}

onMounted(() => {
  void loadMemories();
});
</script>

<template>
  <div class="mm">
    <header class="mm__head">
      <div>
        <h2 class="mm__title">调教与长期记忆</h2>
        <p class="mm__sub">
          觉得 {{ sharedAgentName }} 某句话答得不好？直接用大白话告诉 TA，记入长期记忆后全渠道永久生效
        </p>
      </div>
      <span class="mm__badge">
        <IconifyIcon icon="lucide:brain" class="size-3.5 text-[#0071E3]" />
        <span>
          活记忆 {{ activeCount }} 条（红线 {{ globalCount }} · 场景 {{ scenarioCount }}）
        </span>
      </span>
    </header>

    <!-- 双层记忆作用域切换：公司统一规矩 vs 个人专属习惯 -->
    <div class="flex flex-wrap items-center justify-between gap-2">
      <div class="inline-flex rounded-xl bg-black/[0.045] p-1">
        <button
          type="button"
          class="cursor-pointer rounded-lg border-0 px-3 py-1.5 text-[12.5px] font-semibold transition-all"
          :class="
            scope === 'enterprise'
              ? 'bg-white text-[#1D1D1F] shadow-sm'
              : 'bg-transparent text-[#636366] hover:text-[#1D1D1F]'
          "
          @click="switchScope('enterprise')"
        >
          公司统一规矩（全员生效）
        </button>
        <button
          type="button"
          class="cursor-pointer rounded-lg border-0 px-3 py-1.5 text-[12.5px] font-semibold transition-all"
          :class="
            scope === 'personal'
              ? 'bg-white text-[#1D1D1F] shadow-sm'
              : 'bg-transparent text-[#636366] hover:text-[#1D1D1F]'
          "
          @click="switchScope('personal')"
        >
          我的个人习惯（仅我负责的会话）
        </button>
      </div>
      <span class="inline-flex items-center gap-1 text-[11.5px] text-[#636366]">
        <IconifyIcon icon="lucide:user-check" class="size-3.5 shrink-0 text-[#0071E3]" />
        <span>买家个人画像已由 CRM 商务黑板自动注入</span>
      </span>
    </div>

    <!-- 上半区：对话式叮嘱 AI -->
    <section class="mm-card">
      <div class="mm-card__head">
        <b>直接跟 {{ sharedAgentName }} 说话教它</b>
        <small>像带新业务员一样纠正话术、补充规矩或禁区，回车即永久记住</small>
      </div>

      <!-- 快捷示例 -->
      <div class="mm-examples">
        <span class="text-[11.5px] font-medium text-[#636366]">试试这样教：</span>
        <button
          v-for="(ex, i) in QUICK_EXAMPLES"
          :key="i"
          type="button"
          class="mm-example-pill"
          :disabled="saving"
          @click="teachInput = ex"
        >
          {{ ex }}
        </button>
      </div>

      <!-- 本次对话反馈流 -->
      <div v-if="coachLog.length" class="mm-chat">
        <div
          v-for="(turn, idx) in coachLog"
          :key="idx"
          class="mm-turn"
          :class="turn.role === 'user' ? 'is-user' : 'is-ai'"
        >
          <div class="mm-bubble">{{ turn.text }}</div>
        </div>
      </div>

      <!-- 对话输入框 -->
      <div class="mm-composer">
        <textarea
          v-model="teachInput"
          rows="2"
          class="mm-input"
          placeholder="例如：以后客户问付款方式，首单坚持 30% T/T 定金 + 70% 见提单复印件，不要答应 OA 账期…"
          :disabled="saving"
          @keydown="onKeydown"
        ></textarea>
        <button
          type="button"
          class="mm-send"
          :disabled="!teachInput.trim() || saving"
          @click="teach()"
        >
          <IconifyIcon
            :icon="saving ? 'lucide:loader-2' : 'lucide:sparkles'"
            class="size-3.5"
            :class="{ 'animate-spin': saving }"
          />
          <span>{{ saving ? '记忆中…' : '记住这条' }}</span>
        </button>
      </div>
    </section>

    <!-- 下半区：已记住的长期经验清单 -->
    <section class="mm-card">
      <div class="mm-card__head flex flex-wrap items-center justify-between gap-2">
        <div>
          <b>AI 活笔记本（{{ memories.length }} · 无限存储）</b>
          <small>
            每次教 AI 自动去重与覆盖冲突旧规矩：全局红线每轮必带，细分场景带双语关键词按需召回
          </small>
        </div>
        <Popconfirm
          v-if="activeCount >= 2"
          title="AI 将自动去重、合并同类记忆，并以新规则覆盖冲突旧规则，确定梳理？"
          ok-text="立即梳理"
          cancel-text="取消"
          @confirm="handleConsolidate"
        >
          <button
            type="button"
            class="mm-mini-btn mm-mini-btn--primary"
            :disabled="consolidating"
          >
            <IconifyIcon
              :icon="consolidating ? 'lucide:loader-2' : 'lucide:wand-sparkles'"
              class="size-3.5"
              :class="{ 'animate-spin': consolidating }"
            />
            <span>{{ consolidating ? 'AI 梳理中…' : '一键 AI 梳理合并' }}</span>
          </button>
        </Popconfirm>
      </div>

      <div v-if="!loading && memories.length === 0" class="mm-empty">
        <IconifyIcon icon="lucide:brain-circuit" class="size-7 text-[#0071E3] opacity-70" />
        <div class="mt-2 text-[13.5px] font-semibold text-[#1D1D1F]">
          还没有调教记录
        </div>
        <p class="mt-1 text-[12px] text-[#636366]">
          在上方输入框告诉 AI 一条你的业务规矩，或在右侧模拟测试中点击任意 AI 回复下方的「纠正并记住」即可沉淀经验。
        </p>
      </div>

      <TransitionGroup v-else name="mm-row" tag="div" class="mm-list">
        <div
          v-for="item in memories"
          :key="item.id"
          class="mm-item"
          :class="{ 'is-off': item.enabled === false }"
        >
          <div class="min-w-0 flex-1">
            <template v-if="editingId === item.id">
              <Input.TextArea
                v-model:value="editDraft"
                :rows="2"
                :maxlength="500"
              />
              <div class="mt-2 flex gap-2">
                <button
                  type="button"
                  class="mm-mini-btn mm-mini-btn--primary"
                  @click="saveEdit(item)"
                >
                  保存修改
                </button>
                <button
                  type="button"
                  class="mm-mini-btn"
                  @click="editingId = null"
                >
                  取消
                </button>
              </div>
            </template>
            <template v-else>
              <div class="mb-1 flex flex-wrap items-center gap-1.5">
                <span
                  class="rounded-full px-2 py-0.5 text-[10.5px] font-semibold"
                  :class="
                    parseMemoryMeta(item).isScenario
                      ? 'bg-[#F3EEFE] text-[#6D28D9]'
                      : 'bg-[#E8F2FF] text-[#0071E3]'
                  "
                >
                  {{ parseMemoryMeta(item).tierLabel }}
                </span>
                <span
                  v-if="parseMemoryMeta(item).topic"
                  class="rounded-full bg-black/[0.045] px-2 py-0.5 text-[10.5px] font-medium text-[#636366]"
                >
                  {{ parseMemoryMeta(item).topic }}
                </span>
              </div>
              <div class="text-[13px] leading-relaxed text-[#1D1D1F]">
                {{ item.content }}
              </div>
            </template>
          </div>

          <div class="flex shrink-0 items-center gap-2">
            <Switch
              size="small"
              :checked="item.enabled !== false"
              @change="(v: any) => toggleMemory(item, Boolean(v))"
            />
            <button
              type="button"
              class="mm-icon-btn"
              title="编辑记忆"
              aria-label="编辑记忆"
              @click="startEdit(item)"
            >
              <IconifyIcon icon="lucide:pencil" class="size-3.5" />
            </button>
            <Popconfirm
              title="让 AI 忘掉这条长期记忆？"
              ok-text="删除"
              cancel-text="取消"
              @confirm="removeMemory(item.id)"
            >
              <button
                type="button"
                class="mm-icon-btn mm-icon-btn--danger"
                title="删除记忆"
                aria-label="删除记忆"
              >
                <IconifyIcon icon="lucide:trash-2" class="size-3.5" />
              </button>
            </Popconfirm>
          </div>
        </div>
      </TransitionGroup>
    </section>
  </div>
</template>

<style scoped>
.mm {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.mm__head {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
  align-items: flex-start;
  justify-content: space-between;
}

.mm__title {
  margin: 0;
  font-size: 20px;
  font-weight: 700;
  color: #1d1d1f;
  letter-spacing: -0.015em;
}

.mm__sub {
  margin: 4px 0 0;
  font-size: 13px;
  color: #636366;
}

.mm__badge {
  display: inline-flex;
  gap: 6px;
  align-items: center;
  padding: 5px 12px;
  font-size: 12px;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
  color: #1d1d1f;
  background: rgb(255 255 255 / 92%);
  border: 0.5px solid rgb(60 60 67 / 10%);
  border-radius: 999px;
}

.mm-card {
  padding: 18px 20px;
  background: #fff;
  border: 0.5px solid rgb(60 60 67 / 9%);
  border-radius: 18px;
  box-shadow: var(--ap-shadow-rest);
}

.mm-card__head {
  margin-bottom: 12px;
}

.mm-card__head b {
  display: block;
  font-size: 14.5px;
  font-weight: 700;
  color: #1d1d1f;
}

.mm-card__head small {
  display: block;
  margin-top: 2px;
  font-size: 12px;
  color: #636366;
}

.mm-examples {
  display: flex;
  flex-direction: column;
  gap: 6px;
  margin-bottom: 12px;
}

.mm-example-pill {
  padding: 7px 11px;
  font-size: 12px;
  line-height: 1.45;
  color: #3a3a3c;
  text-align: left;
  cursor: pointer;
  background: #f7f8fb;
  border: 0.5px solid rgb(60 60 67 / 8%);
  border-radius: 10px;
  transition:
    background-color 150ms cubic-bezier(0.16, 1, 0.3, 1),
    border-color 150ms cubic-bezier(0.16, 1, 0.3, 1),
    color 150ms ease;
}

.mm-example-pill:hover {
  color: #0071e3;
  background: #eef5ff;
  border-color: rgb(0 113 227 / 24%);
}

.mm-chat {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 12px;
  margin-bottom: 12px;
  background: #f5f5f7;
  border-radius: 14px;
}

.mm-turn {
  display: flex;
}

.mm-turn.is-user {
  justify-content: flex-end;
}

.mm-bubble {
  max-width: 85%;
  padding: 8px 12px;
  font-size: 12.5px;
  line-height: 1.55;
  border-radius: 13px;
}

.mm-turn.is-user .mm-bubble {
  color: #fff;
  background: #0071e3;
  border-bottom-right-radius: 4px;
}

.mm-turn.is-ai .mm-bubble {
  color: #1d1d1f;
  background: #fff;
  border-bottom-left-radius: 4px;
  box-shadow: 0 1px 3px rgb(0 0 0 / 5%);
}

.mm-composer {
  display: flex;
  gap: 10px;
  align-items: flex-end;
  padding: 10px 12px;
  background: #f7f8fb;
  border: 0.5px solid rgb(60 60 67 / 12%);
  border-radius: 14px;
  transition:
    border-color 160ms cubic-bezier(0.16, 1, 0.3, 1),
    box-shadow 160ms cubic-bezier(0.16, 1, 0.3, 1);
}

.mm-composer:focus-within {
  background: #fff;
  border-color: rgb(0 113 227 / 45%);
  box-shadow: 0 0 0 3px rgb(0 113 227 / 14%);
}

.mm-input {
  flex: 1;
  min-width: 0;
  font-family: inherit;
  font-size: 13px;
  line-height: 1.5;
  color: #1d1d1f;
  resize: none;
  background: transparent;
  border: 0;
  outline: none;
}

.mm-input::placeholder {
  color: #636366;
}

.mm-send {
  display: inline-flex;
  flex: none;
  gap: 5px;
  align-items: center;
  height: 32px;
  padding: 0 14px;
  font-size: 12.5px;
  font-weight: 600;
  color: #fff;
  cursor: pointer;
  background: #0071e3;
  border: 0;
  border-radius: 999px;
  transition:
    background-color 150ms cubic-bezier(0.16, 1, 0.3, 1),
    transform 120ms cubic-bezier(0.16, 1, 0.3, 1),
    opacity 150ms ease;
}

.mm-send:hover:not(:disabled) {
  background: #0066cc;
}

.mm-send:active:not(:disabled) {
  transform: scale(0.96);
}

.mm-send:disabled {
  cursor: not-allowed;
  opacity: 0.45;
}

.mm-empty {
  padding: 28px 16px;
  text-align: center;
  background: #f7f8fb;
  border-radius: 14px;
}

.mm-list {
  display: flex;
  flex-direction: column;
  overflow: hidden;
  border: 0.5px solid rgb(60 60 67 / 8%);
  border-radius: 13px;
}

.mm-item {
  display: flex;
  gap: 12px;
  align-items: flex-start;
  justify-content: space-between;
  padding: 12px 14px;
  background: #fff;
  transition:
    background-color 140ms ease,
    opacity 150ms ease;
}

.mm-item + .mm-item {
  border-top: 0.5px solid rgb(60 60 67 / 8%);
}

.mm-item:hover {
  background: #fafbfd;
}

.mm-item.is-off {
  opacity: 0.52;
}

.mm-row-enter-active,
.mm-row-leave-active {
  transition:
    opacity 200ms cubic-bezier(0.16, 1, 0.3, 1),
    transform 200ms cubic-bezier(0.16, 1, 0.3, 1);
}

.mm-row-enter-from {
  opacity: 0;
  transform: translateY(-6px);
}

.mm-row-leave-to {
  opacity: 0;
  transform: translateX(12px);
}

@media (prefers-reduced-motion: reduce) {
  .mm-row-enter-active,
  .mm-row-leave-active {
    transition: none;
  }
}

.mm-icon-btn {
  display: grid;
  place-items: center;
  width: 26px;
  height: 26px;
  color: #636366;
  cursor: pointer;
  background: #fff;
  border: 0.5px solid rgb(60 60 67 / 10%);
  border-radius: 7px;
}

.mm-icon-btn:hover {
  color: #0071e3;
  background: #eef5ff;
}

.mm-icon-btn--danger:hover {
  color: #d70015;
  background: #ffeceb;
}

.mm-mini-btn {
  display: inline-flex;
  gap: 5px;
  align-items: center;
  justify-content: center;
  height: 28px;
  padding: 0 12px;
  font-size: 12px;
  font-weight: 600;
  line-height: 1;
  color: #3a3a3c;
  white-space: nowrap;
  cursor: pointer;
  background: #e5e5ea;
  border: 0;
  border-radius: 999px;
  transition:
    background-color 160ms ease,
    opacity 160ms ease;
}

.mm-mini-btn:hover:not(:disabled) {
  background: #d1d1d6;
}

.mm-mini-btn:disabled {
  cursor: not-allowed;
  opacity: 0.45;
}

.mm-mini-btn--primary {
  color: #fff;
  background: #0071e3;
}

.mm-mini-btn--primary:hover:not(:disabled) {
  background: #0066cc;
}
</style>
