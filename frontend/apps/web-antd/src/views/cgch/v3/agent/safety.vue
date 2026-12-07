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

import { InputNumber, Switch } from 'ant-design-vue';

import { clone, useAgentSettings } from './use-settings';

const router = useRouter();
const { settings, load, save } = useAgentSettings();
const h = ref<AgentApi.Handoff>();
const pauseHours = ref(12);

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
});
</script>

<template>
  <div class="sf">
    <header class="sf__head">
      <div>
        <h2 class="sf__title">设安全底线</h2>
        <p class="sf__sub">
          明确 AI 什么时候必须把客户交给真人，默认已为你配置好外贸防踩坑最佳实践
        </p>
      </div>
    </header>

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
