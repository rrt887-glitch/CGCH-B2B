<script lang="ts" setup>
/**
 * 步骤 3 · 设安全底线（小白一页放心上岗）：
 * 不再拆 5 个子页签！一页直出最核心的 2 条保命底线：
 * 1. 高风险场景自动转人工（系统默认已开启最佳实践）
 * 2. 真人回复后 AI 立即暂停接管（点击即自动保存）
 * 其余工作时间、限频与黑名单收纳在「高级设置」。
 */
import type { AgentApi } from '#/api/channel/agent';

import { computed, onMounted, ref, watch } from 'vue';
import { useRouter } from 'vue-router';

import { IconifyIcon } from '@vben/icons';

import { InputNumber, message, Switch } from 'ant-design-vue';

import { getAiConfig, saveAiConfig } from '#/api/channel/ai';

import {
  clone,
  refreshAgentReadiness,
  sharedAgentName,
  sharedReadiness,
  triggerOpenModelConfig,
  useAgentSettings,
} from './use-settings';

const router = useRouter();
const { settings, load, save } = useAgentSettings();
const h = ref<AgentApi.Handoff>();
const pauseHours = ref(12);
const modeSaving = ref(false);

const RECEPTION_MODES = [
  { value: 'off' as const, label: '关闭' },
  { value: 'draft' as const, label: '只起草（推荐新手）' },
  { value: 'auto' as const, label: '自动回复' },
];

const canGoLive = computed(
  () => sharedReadiness.hasModel && sharedReadiness.knowledgeCount > 0,
);

async function setChannelMode(
  channel: 'mailMode' | 'waMode',
  mode: 'auto' | 'draft' | 'off',
) {
  if (mode !== 'off' && !canGoLive.value) {
    message.warning('请先完成上岗必检项（接入大模型并喂入至少 1 份资料）后再开启上岗');
    return;
  }
  if (mode !== 'off' && sharedReadiness[channel] === mode) return;
  if (modeSaving.value) return;
  modeSaving.value = true;
  try {
    // 必须拿到完整最新配置再提交，禁止在拉取失败时用空对象覆写其他渠道模式与参数
    const currentCfg = await getAiConfig();
    await saveAiConfig({ ...currentCfg, [channel]: mode });
    sharedReadiness[channel] = mode;
    const chName = channel === 'waMode' ? 'WhatsApp / 社媒会话' : '外贸邮件';
    const modeName =
      mode === 'auto' ? '自动回复' : mode === 'draft' ? '只起草待审' : '已关闭';
    message.success(`${chName}接待已切换为：${modeName}`);
  } finally {
    modeSaving.value = false;
  }
}

watch(
  () => settings.value,
  (s) => {
    if (!s) return;
    h.value = clone(s.handoff);
    pauseHours.value = s.humanPauseHours;
  },
  { immediate: true },
);

const presets = computed(() => settings.value?.presets ?? []);

function presetOn(key: string) {
  const v = h.value?.presets?.[key];
  return v === undefined ? !['ask_quote', 'ask_sample'].includes(key) : v;
}

async function setPreset(key: string, v: boolean) {
  if (!h.value) return;
  h.value.presets = { ...h.value.presets, [key]: v };
  await save({ handoff: h.value }, v ? '已开启该场景自动转人工' : '已关闭');
}

async function setTakeoverMode(mode: 'none' | 'off' | 'pause') {
  if (!h.value) return;
  h.value.takeoverMode = mode;
  await save({ handoff: h.value, humanPauseHours: pauseHours.value }, '接管规则已自动保存');
}

async function savePauseHours() {
  if (!h.value) return;
  await save({ handoff: h.value, humanPauseHours: pauseHours.value }, '暂停时长已保存');
}

const TAKEOVER_OPTIONS = [
  {
    value: 'pause' as const,
    title: '真人回复后，AI 自动暂停一段时间（推荐）',
    desc: '当你在手机 WhatsApp 或系统后台亲自回复客户时，AI 立刻闭嘴，避免抢话。',
  },
  {
    value: 'off' as const,
    title: '真人回复后，该会话永久交给真人',
    desc: '只要真人介入一次，AI 不再自动回复该买家，直到你手动重新开启托管。',
  },
  {
    value: 'none' as const,
    title: '不自动暂停（仅适合纯自动接待）',
    desc: '真人回复后 AI 仍会继续接管后续消息。',
  },
];

onMounted(() => {
  load().catch(() => {});
  void refreshAgentReadiness();
});
</script>

<template>
  <div class="sf">
    <header class="sf__head">
      <div>
        <h2 class="sf__title">第 3 步 · 设底线并正式上岗</h2>
        <p class="sf__sub">
          确认必检项全部就绪并设好转人工安全红线后，即可解锁开启 AI 接待上岗；上线后随时可到「调教与记忆」日常纠偏
        </p>
      </div>
    </header>

    <!-- 上岗硬门禁与正式接待总开关 -->
    <section class="sf-card">
      <div class="sf-card__head">
        <span
          class="sf-icon"
          :class="canGoLive ? 'is-green' : 'is-amber'"
        >
          <IconifyIcon
            :icon="canGoLive ? 'lucide:rocket' : 'lucide:lock'"
            class="size-4"
          />
        </span>
        <div class="min-w-0 flex-1">
          <b>{{ canGoLive ? '全局接待总开关（唯一集中管理入口）' : '未满足上岗条件 · 全局接待总开关已锁定' }}</b>
          <small>
            {{
              canGoLive
                ? '所有渠道的 AI 接待模式统一在此切换；设为「关闭」后立即停止自动起草与回复并清理历史待发送自动草稿'
                : '为保证回复专业准确，请先完成下方未完成的准备项'
            }}
          </small>
        </div>
      </div>

      <!-- 3 项上岗必检清单 -->
      <div class="grid grid-cols-1 gap-2 sm:grid-cols-3">
        <div
          class="flex items-center justify-between gap-2 rounded-xl px-3 py-2 text-[12px]"
          :class="sharedReadiness.hasModel ? 'bg-[#EAF9EE] text-[#1E7E34]' : 'bg-[#FFFBEB] text-[#B45309]'"
        >
          <span class="inline-flex min-w-0 items-center gap-1.5 font-semibold">
            <IconifyIcon
              :icon="sharedReadiness.hasModel ? 'lucide:check-circle-2' : 'lucide:alert-circle'"
              class="size-3.5 shrink-0"
            />
            <span class="truncate">{{ sharedReadiness.hasModel ? '大模型已连接' : '未接入大模型' }}</span>
          </span>
          <button
            v-if="!sharedReadiness.hasModel"
            type="button"
            class="shrink-0 cursor-pointer border-0 bg-transparent p-0 text-[11.5px] font-semibold text-[#0071E3] hover:underline"
            @click="triggerOpenModelConfig()"
          >
            去接入 ›
          </button>
        </div>

        <div
          class="flex items-center justify-between gap-2 rounded-xl px-3 py-2 text-[12px]"
          :class="sharedReadiness.knowledgeCount > 0 ? 'bg-[#EAF9EE] text-[#1E7E34]' : 'bg-[#FFFBEB] text-[#B45309]'"
        >
          <span class="inline-flex min-w-0 items-center gap-1.5 font-semibold tabular-nums">
            <IconifyIcon
              :icon="sharedReadiness.knowledgeCount > 0 ? 'lucide:check-circle-2' : 'lucide:alert-circle'"
              class="size-3.5 shrink-0"
            />
            <span class="truncate">
              {{ sharedReadiness.knowledgeCount > 0 ? `已喂 ${sharedReadiness.knowledgeCount} 份资料` : '未喂企业资料' }}
            </span>
          </span>
          <button
            v-if="sharedReadiness.knowledgeCount === 0"
            type="button"
            class="shrink-0 cursor-pointer border-0 bg-transparent p-0 text-[11.5px] font-semibold text-[#0071E3] hover:underline"
            @click="router.replace({ query: { tab: 'knowledge' } })"
          >
            去喂资料 ›
          </button>
        </div>

        <div class="flex items-center justify-between gap-2 rounded-xl bg-[#EAF9EE] px-3 py-2 text-[12px] text-[#1E7E34]">
          <span class="inline-flex min-w-0 items-center gap-1.5 font-semibold">
            <IconifyIcon icon="lucide:check-circle-2" class="size-3.5 shrink-0" />
            <span class="truncate">{{ sharedAgentName }}</span>
          </span>
        </div>
      </div>

      <!-- 渠道接待开关（未达标自动禁用锁定） -->
      <div class="mt-3 flex flex-col gap-2.5 rounded-xl bg-[#F7F8FB] p-3">
        <div class="flex flex-wrap items-center justify-between gap-2">
          <div class="text-[12.5px] font-semibold text-[#1D1D1F]">
            WhatsApp / 社媒会话接待
          </div>
          <div class="inline-flex rounded-lg bg-black/[0.05] p-0.5">
            <button
              v-for="m in RECEPTION_MODES"
              :key="m.value"
              type="button"
              class="cursor-pointer rounded-md border-0 px-2.5 py-1 text-[11.5px] font-semibold transition-all disabled:cursor-not-allowed disabled:opacity-45"
              :class="
                sharedReadiness.waMode === m.value
                  ? 'bg-white text-[#1D1D1F] shadow-sm'
                  : 'bg-transparent text-[#636366] hover:text-[#1D1D1F]'
              "
              :disabled="modeSaving || (m.value !== 'off' && !canGoLive)"
              @click="setChannelMode('waMode', m.value)"
            >
              {{ m.label }}
            </button>
          </div>
        </div>

        <div class="h-px bg-black/[0.06]"></div>

        <div class="flex flex-wrap items-center justify-between gap-2">
          <div class="text-[12.5px] font-semibold text-[#1D1D1F]">
            外贸邮件自动接待
          </div>
          <div class="inline-flex rounded-lg bg-black/[0.05] p-0.5">
            <button
              v-for="m in RECEPTION_MODES"
              :key="m.value"
              type="button"
              class="cursor-pointer rounded-md border-0 px-2.5 py-1 text-[11.5px] font-semibold transition-all disabled:cursor-not-allowed disabled:opacity-45"
              :class="
                sharedReadiness.mailMode === m.value
                  ? 'bg-white text-[#1D1D1F] shadow-sm'
                  : 'bg-transparent text-[#636366] hover:text-[#1D1D1F]'
              "
              :disabled="modeSaving || (m.value !== 'off' && !canGoLive)"
              @click="setChannelMode('mailMode', m.value)"
            >
              {{ m.label }}
            </button>
          </div>
        </div>
      </div>
    </section>

    <!-- 底线 1：真人回复立即暂停 AI -->
    <section class="sf-card">
      <div class="sf-card__head">
        <span class="sf-icon is-blue">
          <IconifyIcon icon="lucide:hand-helping" class="size-4" />
        </span>
        <div>
          <b>真人介入接管规则（防 AI 与业务员抢话）</b>
          <small>点击选项即刻自动保存生效</small>
        </div>
      </div>

      <div class="sf-modes">
        <button
          v-for="opt in TAKEOVER_OPTIONS"
          :key="opt.value"
          type="button"
          class="sf-mode"
          :class="{ on: (h?.takeoverMode || 'pause') === opt.value }"
          @click="setTakeoverMode(opt.value)"
        >
          <div class="flex items-center justify-between gap-2">
            <b>{{ opt.title }}</b>
            <IconifyIcon
              :icon="
                (h?.takeoverMode || 'pause') === opt.value
                  ? 'lucide:check-circle-2'
                  : 'lucide:circle'
              "
              class="size-4 shrink-0"
              :class="
                (h?.takeoverMode || 'pause') === opt.value
                  ? 'text-[#0071E3]'
                  : 'text-[#C7C7CC]'
              "
            />
          </div>
          <p>{{ opt.desc }}</p>
        </button>
      </div>

      <div
        v-if="(h?.takeoverMode || 'pause') === 'pause'"
        class="mt-3 flex flex-wrap items-center gap-2 rounded-xl bg-[#F7F8FB] px-3.5 py-2.5 text-[12.5px] text-[#3A3A3C]"
      >
        <span>真人回复后暂停 AI</span>
        <InputNumber
          v-model:value="pauseHours"
          size="small"
          :min="1"
          :max="168"
          class="!w-20"
          @change="savePauseHours"
        />
        <span>小时，超时未再人工回复则自动恢复 AI 接待</span>
      </div>
    </section>

    <!-- 底线 2：高风险客户意图自动转人工 -->
    <section class="sf-card">
      <div class="sf-card__head">
        <span class="sf-icon is-amber">
          <IconifyIcon icon="lucide:shield-alert" class="size-4" />
        </span>
        <div>
          <b>遇到以下买家场景，自动暂停并提醒真人接手</b>
          <small>所有开关改动实时生效，可在右侧输入 "I want to talk to a real person" 立即测试</small>
        </div>
      </div>

      <div class="sf-presets">
        <div v-for="p in presets" :key="p.key" class="sf-preset-row">
          <div class="min-w-0 flex-1">
            <b>{{ p.text }}</b>
            <small>{{ p.group }}</small>
          </div>
          <Switch
            :checked="presetOn(p.key)"
            :disabled="!h"
            @change="(v: any) => setPreset(p.key, Boolean(v))"
          />
        </div>
      </div>

      <div class="sf-more">
        <span>需要添加自定义转人工关键词、设置 AI 工作时间、限频防封或黑名单？</span>
        <button
          type="button"
          class="sf-more__link"
          @click="router.replace({ query: { tab: 'advanced', sub: 'handoff' } })"
        >
          进入高级设置 ›
        </button>
      </div>
    </section>
  </div>
</template>

<style scoped>
.sf {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.sf__title {
  margin: 0;
  font-size: 20px;
  font-weight: 700;
  color: #1d1d1f;
  letter-spacing: -0.015em;
}

.sf__sub {
  margin: 4px 0 0;
  font-size: 13px;
  color: #636366;
}

.sf-card {
  padding: 18px 20px;
  background: #fff;
  border: 0.5px solid rgb(60 60 67 / 9%);
  border-radius: 18px;
  box-shadow: var(--ap-shadow-rest);
}

.sf-card__head {
  display: flex;
  gap: 10px;
  align-items: center;
  margin-bottom: 14px;
}

.sf-card__head b {
  display: block;
  font-size: 14.5px;
  font-weight: 700;
  color: #1d1d1f;
}

.sf-card__head small {
  display: block;
  margin-top: 2px;
  font-size: 12px;
  color: #636366;
}

.sf-icon {
  display: grid;
  flex: none;
  place-items: center;
  width: 34px;
  height: 34px;
  border-radius: 10px;
}

.sf-icon.is-blue {
  color: #0071e3;
  background: #e8f2ff;
}

.sf-icon.is-amber {
  color: #9a4400;
  background: #fff4e0;
}

.sf-icon.is-green {
  color: #1e7e34;
  background: #eaf9ee;
}

.sf-modes {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.sf-mode {
  width: 100%;
  padding: 12px 14px;
  text-align: left;
  cursor: pointer;
  background: #f7f8fb;
  border: 1.5px solid transparent;
  border-radius: 13px;
  transition:
    background-color 160ms cubic-bezier(0.16, 1, 0.3, 1),
    border-color 160ms cubic-bezier(0.16, 1, 0.3, 1);
}

.sf-mode:hover {
  background: #f0f6ff;
}

.sf-mode.on {
  background: #eef5ff;
  border-color: #0071e3;
}

.sf-mode b {
  font-size: 13.5px;
  font-weight: 600;
  color: #1d1d1f;
}

.sf-mode p {
  margin: 4px 0 0;
  font-size: 12px;
  line-height: 1.5;
  color: #636366;
}

.sf-presets {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 8px;
}

.sf-preset-row {
  display: flex;
  gap: 10px;
  align-items: center;
  justify-content: space-between;
  padding: 10px 13px;
  background: #f7f8fb;
  border-radius: 12px;
}

.sf-preset-row b {
  display: block;
  font-size: 13px;
  font-weight: 600;
  color: #1d1d1f;
}

.sf-preset-row small {
  display: block;
  margin-top: 1px;
  font-size: 11.5px;
  color: #636366;
}

.sf-more {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  align-items: center;
  justify-content: space-between;
  padding-top: 12px;
  margin-top: 14px;
  font-size: 12px;
  color: #636366;
  border-top: 0.5px solid rgb(60 60 67 / 8%);
}

.sf-more__link {
  padding: 0;
  font-size: 12px;
  font-weight: 600;
  color: #0071e3;
  cursor: pointer;
  background: transparent;
  border: 0;
}

.sf-more__link:hover {
  text-decoration: underline;
}

@media (width <= 860px) {
  .sf-presets {
    grid-template-columns: 1fr;
  }
}
</style>
