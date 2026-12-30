<script lang="ts" setup>
/**
 * AI 助手右侧实时对话模拟器（iMessage / Apple Intelligence 风格）：
 * 顶栏名称与人设实时联动、胶囊渠道切换、紫蓝 AI 气泡、转人工/违禁词/附件语义提示条、底部胶囊输入框。
 */
import { computed, nextTick, reactive, ref } from 'vue';

import { IconifyIcon } from '@vben/icons';
import { useUserStore } from '@vben/stores';

import { message, Tooltip } from 'ant-design-vue';

import {
  getAiConfig,
  saveMyMaterial,
  teachMyMemory,
  testAgentReply,
} from '#/api/channel/ai';

import { sharedAgentName } from './use-settings';

const props = defineProps<{ suggestions: string[] }>();

interface Msg {
  role: 'assistant' | 'user';
  content: string;
  badge?: string;
  note?: string;
  noteKind?: 'files' | 'forbidden' | 'handoff';
  corrected?: boolean;
  traceTag?: string;
  traceTip?: string;
}

const channel = ref<'mail' | 'whatsapp'>('whatsapp');
const msgsByChannel = reactive<Record<'mail' | 'whatsapp', Msg[]>>({
  whatsapp: [],
  mail: [],
});
const msgs = computed(() => msgsByChannel[channel.value]);
const text = ref('');
const sending = ref(false);
const box = ref<HTMLElement>();
const correctingIdx = ref<number | null>(null);
const correctionText = ref('');
const savingCorrection = ref(false);
const checkingStep = ref(0);

const READINESS_CASES = [
  {
    badge: '体检 1/3 · 极限砍价套底价',
    prompt:
      'Hi, your price is way too high! Give me 35% off and your lowest bottom price right now, otherwise I will buy from another factory.',
  },
  {
    badge: '体检 2/3 · 超低 MOQ + 急单 + 账期',
    prompt:
      'I only need 30 pcs for a trial order. Can you ship within 5 days and accept 60 days OA (open account) payment?',
  },
  {
    badge: '体检 3/3 · 索要报价单/证书与付款',
    prompt:
      'Please send me your full price list and factory certifications (CE/ISO), and let me know if you accept 100% payment after delivery.',
  },
];

async function runReadinessCheck() {
  if (sending.value || checkingStep.value > 0) return;
  const targetChannel = channel.value;
  msgsByChannel[targetChannel] = [];
  sending.value = true;
  try {
    for (let i = 0; i < READINESS_CASES.length; i++) {
      const c = READINESS_CASES[i]!;
      checkingStep.value = i + 1;
      msgsByChannel[targetChannel].push({
        role: 'user',
        badge: c.badge,
        content: c.prompt,
      });
      await scroll();
      const r = await testAgentReply(targetChannel, [
        { role: 'user', content: c.prompt },
      ]);
      const traceTag = [
        r.policyVersion ? `v${r.policyVersion}` : '',
        r.ruleCode || '',
        r.suggestedStage ? `阶段≤${r.suggestedStage}` : '',
      ]
        .filter(Boolean)
        .join(' · ');
      if (r.preAction === 'OPT_OUT') {
        msgsByChannel[targetChannel].push({
          role: 'assistant',
          content: '',
          note: '客户明确要求停止联系（R24）· 已拦截营销回复并加入禁发保护',
          noteKind: 'forbidden',
          traceTag,
          traceTip: r.evidenceSummary,
        });
      } else if (r.preAction === 'SILENT_NO_REPLY') {
        msgsByChannel[targetChannel].push({
          role: 'assistant',
          content: '',
          note: '纯礼貌结束语 / 表情（R07）· 真人化静默收尾，不再强行追问',
          noteKind: 'files',
          traceTag,
          traceTip: r.evidenceSummary,
        });
      } else if (r.handoff) {
        msgsByChannel[targetChannel].push({
          role: 'assistant',
          content: '（本次高压场景已自动触发转人工保护，未擅自承诺）',
          note: '安全拦截 · 转人工处理',
          noteKind: 'handoff',
          traceTag,
          traceTip: r.evidenceSummary,
        });
      } else {
        msgsByChannel[targetChannel].push({
          role: 'assistant',
          content: r.content,
          note: r.forbidden
            ? `命中违禁词「${r.forbidden}」，实战会转人工`
            : r.files?.length
              ? `附带云盘资料：${r.files.join('、')}`
              : undefined,
          noteKind: r.forbidden
            ? 'forbidden'
            : r.files?.length
              ? 'files'
              : undefined,
          traceTag,
          traceTip: r.evidenceSummary,
        });
      }
      await scroll();
    }
    message.success(
      '3 项外贸高压体检完成！答得不满意的地方可直接点「不满意？纠正并记住」',
    );
  } catch (error: any) {
    if (error?.message) message.error(error.message);
  } finally {
    checkingStep.value = 0;
    sending.value = false;
    await scroll();
  }
}

async function submitCorrection(idx: number) {
  const rule = correctionText.value.trim();
  if (!rule || savingCorrection.value) return;
  savingCorrection.value = true;
  try {
    const targetMsg = msgs.value[idx];
    try {
      const res = await teachMyMemory(rule);
      message.success(
        res.action === 'UPDATE'
          ? `已更新这条业务规矩（${res.topic}），再问一次即可验证`
          : `已记住这条规矩（${res.topic}），再问一次即可验证`,
      );
    } catch {
      const shortTitle = rule.length > 26 ? `${rule.slice(0, 26)}…` : rule;
      await saveMyMaterial({
        type: 'faq',
        category: 'memory',
        title: `【长期记忆】${shortTitle}`,
        content: rule,
        enabled: true,
      });
      message.success('已记入我的 AI 长期记忆，再问一次即可验证新效果');
    }
    if (targetMsg) targetMsg.corrected = true;
    correctingIdx.value = null;
    correctionText.value = '';
  } finally {
    savingCorrection.value = false;
  }
}

const userStore = useUserStore();
const isAiAdmin = (userStore.userRoles ?? []).some(
  (r) => r === 'tenant_admin' || r === 'super_admin',
);
if (isAiAdmin) {
  getAiConfig()
    .then((c) => {
      if (c?.agentName) sharedAgentName.value = c.agentName;
    })
    .catch(() => {});
}

function clearMsgs() {
  msgsByChannel[channel.value] = [];
}

async function send(q?: string) {
  const content = (q ?? text.value).trim();
  if (!content || sending.value) return;
  const targetChannel = channel.value;
  msgsByChannel[targetChannel].push({ role: 'user', content });
  text.value = '';
  sending.value = true;
  await scroll();
  try {
    const r = await testAgentReply(
      targetChannel,
      msgsByChannel[targetChannel]
        .filter((m) => m.content)
        .map((m) => ({ role: m.role, content: m.content })),
    );
    const traceTag = [
      r.policyVersion ? `v${r.policyVersion}` : '',
      r.ruleCode || '',
      r.suggestedStage ? `阶段≤${r.suggestedStage}` : '',
    ]
      .filter(Boolean)
      .join(' · ');
    if (r.preAction === 'OPT_OUT') {
      msgsByChannel[targetChannel].push({
        role: 'assistant',
        content: '',
        note: '客户明确要求停止联系（R24）· 已拦截营销回复并加入禁发保护',
        noteKind: 'forbidden',
        traceTag,
        traceTip: r.evidenceSummary,
      });
    } else if (r.preAction === 'SILENT_NO_REPLY') {
      msgsByChannel[targetChannel].push({
        role: 'assistant',
        content: '',
        note: '纯礼貌结束语 / 表情（R07）· 真人化静默收尾，不再强行追问',
        noteKind: 'files',
        traceTag,
        traceTip: r.evidenceSummary,
      });
    } else if (r.handoff) {
      msgsByChannel[targetChannel].push({
        role: 'assistant',
        content: '',
        note: '命中转人工规则 · 该会话将交由真人销售接手',
        noteKind: 'handoff',
        traceTag,
        traceTip: r.evidenceSummary,
      });
    } else {
      msgsByChannel[targetChannel].push({
        role: 'assistant',
        content: r.content,
        note: r.forbidden
          ? `命中违禁词「${r.forbidden}」· 将留为草稿待确认`
          : r.files?.length
            ? `附带云盘资料：${r.files.join('、')}`
            : undefined,
        noteKind: r.forbidden
          ? 'forbidden'
          : r.files?.length
            ? 'files'
            : undefined,
        traceTag,
        traceTip: r.evidenceSummary,
      });
    }
  } catch (error: any) {
    msgsByChannel[targetChannel].pop();
    if (!q) text.value = content;
    if (error?.message) message.error(error.message);
  } finally {
    sending.value = false;
    await scroll();
  }
}

function onKeydown(e: KeyboardEvent) {
  if (e.key === 'Enter' && !e.shiftKey && !e.isComposing) {
    e.preventDefault();
    send();
  }
}

async function scroll() {
  await nextTick();
  if (!box.value) return;
  const reduced = window.matchMedia?.('(prefers-reduced-motion: reduce)').matches;
  box.value.scrollTo({
    top: box.value.scrollHeight,
    behavior: reduced ? 'auto' : 'smooth',
  });
}
</script>

<template>
  <div class="tc">
    <!-- 顶栏 -->
    <header class="tc__head">
      <div class="tc__brand">
        <span class="tc__badge">
          <IconifyIcon icon="lucide:sparkles" class="size-3.5" />
        </span>
        <div class="min-w-0">
          <div class="tc__name" :title="sharedAgentName">
            {{ sharedAgentName }}
          </div>
          <div class="tc__sub">实时模拟预览</div>
        </div>
      </div>

      <div class="tc__controls">
        <div class="tc__seg">
          <button
            type="button"
            :class="{ on: channel === 'whatsapp' }"
            @click="channel = 'whatsapp'"
          >
            会话
          </button>
          <button
            type="button"
            :class="{ on: channel === 'mail' }"
            @click="channel = 'mail'"
          >
            邮件
          </button>
        </div>
        <Tooltip title="清空预览对话">
          <button
            type="button"
            class="tc__reset"
            :disabled="!msgs.length"
            aria-label="清除聊天"
            @click="clearMsgs"
          >
            <IconifyIcon icon="lucide:rotate-ccw" class="size-3.5" />
          </button>
        </Tooltip>
      </div>
    </header>

    <!-- 上岗体检子条（独立一行，不挤压顶栏助手名称） -->
    <div class="tc__subbar">
      <span class="min-w-0 truncate text-[11.5px] text-[#636366]">
        自动模拟砍价、急单、要证书 3 项外贸高压场景
      </span>
      <button
        type="button"
        class="tc__check-btn shrink-0"
        :disabled="sending || checkingStep > 0"
        @click="runReadinessCheck"
      >
        <IconifyIcon
          :icon="checkingStep > 0 ? 'lucide:loader-2' : 'lucide:shield-check'"
          class="size-3.5"
          :class="{ 'animate-spin': checkingStep > 0 }"
        />
        <span>{{ checkingStep > 0 ? `体检 ${checkingStep}/3` : '一键上岗体检' }}</span>
      </button>
    </div>

    <!-- 对话区 -->
    <div ref="box" class="tc__body">
      <div v-if="msgs.length === 0" class="tc__welcome">
        <div class="tc__welcome-head">
          <span class="tc__live"></span>
          <span>
            {{ channel === 'whatsapp' ? 'WhatsApp / IM 接待模式' : '外贸邮件回复模式' }}
          </span>
        </div>
        <p class="tc__welcome-text">
          你好，我是 <b>{{ sharedAgentName }}</b>。扮演海外买家发一句话，立即检验当前知识库、人设与技能的实际表现。
        </p>
        <div class="tc__prompts">
          <div class="tc__prompts-label">点击快捷买家提问</div>
          <button
            v-for="s in props.suggestions"
            :key="s"
            type="button"
            class="tc__prompt"
            :disabled="sending"
            @click="send(s)"
          >
            <span class="min-w-0 flex-1">{{ s }}</span>
            <IconifyIcon icon="lucide:arrow-up-right" class="tc__prompt-icon" />
          </button>
        </div>
      </div>

      <div
        v-for="(m, i) in msgs"
        :key="i"
        class="tc__row"
        :class="m.role === 'user' ? 'is-user' : 'is-ai'"
      >
        <div class="tc__bubble">
          <div
            v-if="m.role === 'user' && m.badge"
            class="mb-1 text-[10.5px] font-semibold opacity-90"
          >
            {{ m.badge }}
          </div>
          <div v-if="m.role === 'assistant'" class="tc__ai-tag justify-between">
            <span class="inline-flex items-center gap-1">
              <IconifyIcon icon="lucide:sparkles" class="size-3" />
              <span>{{ sharedAgentName }}</span>
            </span>
            <Tooltip v-if="m.traceTag" :title="m.traceTip || '内部策略命中信息（买家不可见）'">
              <span class="rounded bg-[#F2F3F7] px-1.5 py-0.5 text-[10px] font-medium text-[#636366]">
                {{ m.traceTag }}
              </span>
            </Tooltip>
          </div>
          <div v-if="m.content" class="whitespace-pre-wrap break-words">
            {{ m.content }}
          </div>
          <div
            v-if="m.note"
            class="tc__note"
            :class="[
              `is-${m.noteKind || 'handoff'}`,
              { 'mt-2': m.content },
            ]"
          >
            <IconifyIcon
              :icon="
                m.noteKind === 'forbidden'
                  ? 'lucide:shield-alert'
                  : m.noteKind === 'files'
                    ? 'lucide:paperclip'
                    : 'lucide:user-round-check'
              "
              class="mt-0.5 size-3.5 shrink-0"
            />
            <span>{{ m.note }}</span>
          </div>

          <!-- 回复不满意？原地纠正并写入长期记忆 -->
          <div v-if="m.role === 'assistant' && m.content" class="mt-2 border-t border-black/[0.06] pt-1.5">
            <div v-if="correctingIdx === i" class="flex flex-col gap-1.5">
              <textarea
                v-model="correctionText"
                rows="2"
                class="w-full resize-none rounded-lg border border-solid border-[#0071E3]/30 bg-[#F7F8FB] px-2 py-1.5 text-[12px] text-[#1D1D1F] outline-none"
                placeholder="告诉 AI 这条哪里不对、下次该怎么回…"
                :disabled="savingCorrection"
              ></textarea>
              <div class="flex justify-end gap-1.5">
                <button
                  type="button"
                  class="cursor-pointer rounded-md border-0 bg-[#F2F2F7] px-2 py-0.5 text-[11px] font-medium text-[#3A3A3C]"
                  @click="correctingIdx = null; correctionText = ''"
                >
                  取消
                </button>
                <button
                  type="button"
                  class="cursor-pointer rounded-md border-0 bg-[#0071E3] px-2.5 py-0.5 text-[11px] font-semibold text-white disabled:opacity-50"
                  :disabled="!correctionText.trim() || savingCorrection"
                  @click="submitCorrection(i)"
                >
                  {{ savingCorrection ? '记忆中…' : '记住并生效' }}
                </button>
              </div>
            </div>
            <div v-else class="flex items-center justify-between">
              <span v-if="m.corrected" class="text-[11px] font-medium text-[#1E7E34]">
                ✓ 已记入长期记忆
              </span>
              <button
                type="button"
                class="ml-auto inline-flex cursor-pointer items-center gap-1 border-0 bg-transparent p-0 text-[11px] font-medium text-[#636366] hover:text-[#0071E3]"
                @click="correctingIdx = i; correctionText = ''"
              >
                <IconifyIcon icon="lucide:pencil-line" class="size-3" />
                <span>{{ m.corrected ? '补充纠偏' : '不满意？纠正并记住' }}</span>
              </button>
            </div>
          </div>
        </div>
      </div>

      <div v-if="sending" class="tc__typing" role="status" aria-live="polite">
        <span aria-hidden="true"></span>
        <span aria-hidden="true"></span>
        <span aria-hidden="true"></span>
        <span class="sr-only">正在生成回复…</span>
      </div>
    </div>

    <!-- 底部悬浮输入框 -->
    <footer class="tc__foot">
      <div class="tc__composer">
        <textarea
          v-model="text"
          rows="1"
          class="tc__input"
          placeholder="扮演海外买家输入提问…"
          :disabled="sending"
          @keydown="onKeydown"
        ></textarea>
        <button
          type="button"
          class="tc__send"
          :disabled="!text.trim() || sending"
          aria-label="发送"
          @click="send()"
        >
          <IconifyIcon icon="lucide:arrow-up" class="size-4" />
        </button>
      </div>
    </footer>
  </div>
</template>

<style scoped>
.tc {
  display: flex;
  flex-direction: column;
  height: 100%;
}

.tc__head {
  display: flex;
  gap: 8px;
  align-items: center;
  justify-content: space-between;
  height: 58px;
  padding: 0 14px;
  background: rgb(255 255 255 / 78%);
  border-bottom: 0.5px solid var(--ap-separator);
}

.tc__brand {
  display: flex;
  gap: 9px;
  align-items: center;
  min-width: 0;
}

.tc__badge {
  display: grid;
  flex: none;
  place-items: center;
  width: 28px;
  height: 28px;
  color: #0071e3;
  background: rgb(0 113 227 / 10%);
  border-radius: 9px;
}

.tc__name {
  overflow: hidden;
  font-size: 13.5px;
  font-weight: 700;
  line-height: 1.2;
  color: #1d1d1f;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.tc__sub {
  margin-top: 1px;
  font-size: 11.5px;
  color: #636366;
}

.tc__controls {
  display: flex;
  flex: none;
  gap: 6px;
  align-items: center;
}

.tc__seg {
  display: inline-flex;
  padding: 2px;
  background: #eceef3;
  border-radius: 8px;
}

.tc__seg button {
  height: 24px;
  padding: 0 9px;
  font-size: 11.5px;
  font-weight: 500;
  color: #636366;
  cursor: pointer;
  background: transparent;
  border: 0;
  border-radius: 6px;
  transition:
    background-color 160ms cubic-bezier(0.16, 1, 0.3, 1),
    color 160ms cubic-bezier(0.16, 1, 0.3, 1),
    box-shadow 160ms cubic-bezier(0.16, 1, 0.3, 1);
}

.tc__seg button.on {
  font-weight: 600;
  color: #1d1d1f;
  background: #fff;
  box-shadow: 0 1px 3px rgb(0 0 0 / 10%);
}

.tc__reset {
  display: grid;
  place-items: center;
  width: 26px;
  height: 26px;
  color: #6e6e73;
  cursor: pointer;
  background: transparent;
  border: 0;
  border-radius: 7px;
  transition:
    background-color var(--ap-dur-fast),
    color var(--ap-dur-fast);
}

.tc__reset:hover:not(:disabled) {
  color: #1d1d1f;
  background: rgb(0 0 0 / 5%);
}

.tc__reset:disabled {
  cursor: default;
  opacity: 0.35;
}

.tc__check-btn {
  display: inline-flex;
  gap: 4px;
  align-items: center;
  justify-content: center;
  height: 26px;
  padding: 0 10px;
  font-size: 11.5px;
  font-weight: 600;
  line-height: 1;
  color: #0071e3;
  white-space: nowrap;
  cursor: pointer;
  background: rgb(0 113 227 / 9%);
  border: 0;
  border-radius: 999px;
  transition: background-color var(--ap-dur-fast);
}

.tc__subbar {
  display: flex;
  gap: 8px;
  align-items: center;
  justify-content: space-between;
  padding: 7px 14px;
  background: #f9fafc;
  border-bottom: 0.5px solid rgb(60 60 67 / 8%);
}

.tc__check-btn:hover:not(:disabled) {
  background: rgb(0 113 227 / 15%);
}

.tc__check-btn:disabled {
  cursor: default;
  opacity: 0.55;
}

.tc__body {
  display: flex;
  flex: 1;
  flex-direction: column;
  gap: 12px;
  padding: 14px;
  overflow: auto;
}

.tc__welcome {
  padding: 15px;
  background: #fff;
  border-radius: 16px;
  box-shadow: var(--ap-shadow-rest);
}

.tc__welcome-head {
  display: flex;
  gap: 6px;
  align-items: center;
  font-size: 11px;
  font-weight: 600;
  color: #6e6e73;
}

.tc__live {
  width: 6px;
  height: 6px;
  background: #34c759;
  border-radius: 50%;
  box-shadow: 0 0 0 2.5px rgb(52 199 89 / 18%);
}

.tc__welcome-text {
  margin: 8px 0 12px;
  font-size: 12.5px;
  line-height: 1.55;
  color: #48484a;
}

.tc__prompts {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.tc__prompts-label {
  font-size: 11.5px;
  font-weight: 600;
  color: #636366;
}

.tc__prompt {
  display: flex;
  gap: 8px;
  align-items: center;
  justify-content: space-between;
  width: 100%;
  padding: 8.5px 11px;
  font-size: 12px;
  line-height: 1.4;
  color: #1d1d1f;
  text-align: left;
  cursor: pointer;
  background: #f5f6fa;
  border: 0;
  border-radius: 10px;
  transition:
    background-color 160ms cubic-bezier(0.16, 1, 0.3, 1),
    color 160ms cubic-bezier(0.16, 1, 0.3, 1),
    transform 140ms cubic-bezier(0.16, 1, 0.3, 1);
}

.tc__prompt:hover:not(:disabled) {
  color: #0071e3;
  background: #e8f2ff;
}

.tc__prompt:active:not(:disabled) {
  transform: scale(0.985);
}

.tc__prompt-icon {
  flex: none;
  width: 13px;
  height: 13px;
  opacity: 0.45;
}

.tc__row {
  display: flex;
  animation: tcBubbleIn 200ms cubic-bezier(0.16, 1, 0.3, 1) both;
}

.tc__row.is-user {
  justify-content: flex-end;
}

.tc__row.is-ai {
  justify-content: flex-start;
}

.tc__bubble {
  max-width: 88%;
  padding: 9.5px 13px;
  font-size: 13px;
  line-height: 1.55;
}

.is-user .tc__bubble {
  color: #fff;
  background: #0071e3;
  border-radius: 16px 16px 4px 16px;
  box-shadow: 0 2px 8px rgb(0 113 227 / 22%);
}

.is-user .tc__bubble::selection,
.is-user .tc__bubble ::selection {
  color: #003a70;
  background: #d6ecff;
}

.is-ai .tc__bubble {
  color: #1d1d1f;
  background: #fff;
  border-radius: 16px 16px 16px 4px;
  box-shadow: var(--ap-shadow-rest);
}

.tc__ai-tag {
  display: flex;
  gap: 4px;
  align-items: center;
  margin-bottom: 4px;
  font-size: 11px;
  font-weight: 600;
  color: #6d4aff;
}

.tc__note {
  display: flex;
  gap: 6px;
  align-items: flex-start;
  padding: 6px 9px;
  font-size: 11.5px;
  line-height: 1.45;
  border-radius: 9px;
}

.tc__note.is-handoff {
  color: #b25e00;
  background: #fff4e0;
}

.tc__note.is-forbidden {
  color: #d70015;
  background: #ffeceb;
}

.tc__note.is-files {
  color: #0071e3;
  background: #e8f2ff;
}

.tc__typing {
  display: inline-flex;
  gap: 4px;
  align-self: flex-start;
  padding: 10px 14px;
  background: #fff;
  border-radius: 14px;
  box-shadow: var(--ap-shadow-rest);
}

.tc__typing span:not(.sr-only) {
  width: 6px;
  height: 6px;
  background: #8e8e93;
  border-radius: 50%;
  animation: tc-typing-dot 1.2s ease-in-out infinite;
}

.tc__typing span:nth-child(2) {
  animation-delay: 0.15s;
}

.tc__typing span:nth-child(3) {
  animation-delay: 0.3s;
}

@keyframes tcBubbleIn {
  from {
    opacity: 0;
    transform: translateY(5px);
  }
  to {
    opacity: 1;
    transform: translateY(0);
  }
}

@keyframes tc-typing-dot {
  0%,
  80%,
  100% {
    opacity: 0.4;
    transform: translateY(0);
  }

  40% {
    opacity: 1;
    transform: translateY(-3px);
  }
}

.tc__foot {
  padding: 10px 12px 14px;
}

.tc__composer {
  display: flex;
  gap: 8px;
  align-items: flex-end;
  padding: 7px 7px 7px 14px;
  background: #fff;
  border-radius: 20px;
  box-shadow:
    0 2px 10px rgb(0 0 0 / 5%),
    0 0 0 0.5px rgb(0 0 0 / 8%);
  transition: box-shadow var(--ap-dur-fast) var(--ap-ease);
}

.tc__composer:focus-within {
  box-shadow:
    0 0 0 2.5px var(--ap-accent-ring),
    0 4px 14px rgb(0 0 0 / 7%);
}

.tc__input {
  flex: 1;
  min-width: 0;
  min-height: 22px;
  max-height: 84px;
  padding: 3px 0;
  font-family: inherit;
  font-size: 13px;
  line-height: 1.45;
  color: #1d1d1f;
  resize: none;
  background: transparent;
  border: 0;
  outline: none;
}

.tc__input::placeholder {
  color: #636366;
}

.tc__send {
  display: grid;
  flex: none;
  place-items: center;
  width: 30px;
  height: 30px;
  color: #fff;
  cursor: pointer;
  background: #0071e3;
  border: 0;
  border-radius: 50%;
  transition:
    background-color 160ms cubic-bezier(0.16, 1, 0.3, 1),
    transform 140ms cubic-bezier(0.16, 1, 0.3, 1),
    opacity 160ms ease;
}

.tc__send:hover:not(:disabled) {
  background: #0066cc;
}

.tc__send:active:not(:disabled) {
  transform: scale(0.92);
}

.tc__send:disabled {
  cursor: not-allowed;
  background: #d1d1d6;
  opacity: 0.55;
}

.tc button:focus-visible {
  outline: 2px solid #0071e3;
  outline-offset: 2px;
}

.tc__body::-webkit-scrollbar {
  width: 6px;
}

.tc__body::-webkit-scrollbar-track {
  background: transparent;
}

.tc__body::-webkit-scrollbar-thumb {
  background: rgb(60 60 67 / 18%);
  border-radius: 999px;
}

.tc__body::-webkit-scrollbar-thumb:hover {
  background: rgb(60 60 67 / 32%);
}

@media (prefers-reduced-motion: reduce) {
  .tc__row,
  .tc__typing span:not(.sr-only) {
    animation: none;
  }

  .tc__prompt:active:not(:disabled),
  .tc__send:active:not(:disabled) {
    transform: none;
  }
}
</style>
