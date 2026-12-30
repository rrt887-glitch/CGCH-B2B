<script lang="ts" setup>
/**
 * 第 1 步 · 确认身份与能力授权（V2 单一固定人设：外贸工厂业务员）：
 * 1. 顶部固定展示平台统一维护的「外贸工厂业务员」默认配置说明（无需挑岗位、无需选沟通风格、无需写提示词）
 * 2. 极简身份设置（对外称呼、默认回复语言、选填邮件签名与企业补充要求）
 * 3. 核心能力 4 个大白话自动保存开关（发目录、自动跟进、参考报价、自动背调建档）
 */
import type { AgentApi } from '#/api/channel/agent';
import type { ChannelAiApi } from '#/api/channel/ai';

import { computed, onMounted, ref, watch } from 'vue';
import { useRouter } from 'vue-router';

import { IconifyIcon } from '@vben/icons';

import { Input, message, Select, Switch, Textarea } from 'ant-design-vue';

import { getKnowledgeFiles } from '#/api/channel/agent';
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

const cfg = ref<ChannelAiApi.Config>({});
const saving = ref(false);
const editingName = ref(false);
const nameDraft = ref('');
const knowledgeFileCount = ref(0);

const skills = computed(() => settings.value?.skills);

const FACTORY_HIGHLIGHTS = [
  {
    icon: 'lucide:message-circle-heart',
    title: '真人外贸短句沟通',
    desc: '先承接客户关注点再推进，单次最多追问 1 个关键缺口，不发长篇模板',
  },
  {
    icon: 'lucide:layers',
    title: '24 类动态场景策略',
    desc: '按客户意图、上下文与销售阶段自动匹配开场、方案、报价与异议话术',
  },
  {
    icon: 'lucide:shield-check',
    title: '报价与边界硬护栏',
    desc: '仅使用企业知识库有效资料与授权价格，未核实信息自动拦截或转人工',
  },
];

const maturityPercent = computed(() => {
  let score = 40; // 出厂已内置完整外贸工厂业务员策略基础分
  if (knowledgeFileCount.value > 0 || sharedReadiness.knowledgeCount > 0) score += 30;
  if (cfg.value.mailSignature?.trim()) score += 10;
  if ((cfg.value.waMode && cfg.value.waMode !== 'off') || (cfg.value.mailMode && cfg.value.mailMode !== 'off')) {
    score += 20;
  }
  return Math.min(100, score);
});

const LANGS = [
  { value: 'auto', label: '自动跟随买家语言（推荐）' },
  { value: 'en', label: 'English' },
  { value: 'zh', label: '中文' },
  { value: 'es', label: 'Español' },
  { value: 'de', label: 'Deutsch' },
  { value: 'fr', label: 'Français' },
  { value: 'ja', label: '日本語' },
];

async function persistCfg(patch: Partial<ChannelAiApi.Config>, tip = '已自动保存') {
  saving.value = true;
  try {
    const latest = await getAiConfig().catch(() => cfg.value);
    const next = { ...latest, ...patch };
    await saveAiConfig(next);
    cfg.value = next;
    if (patch.agentName) sharedAgentName.value = patch.agentName;
    if (next.waMode) sharedReadiness.waMode = next.waMode as any;
    if (next.mailMode) sharedReadiness.mailMode = next.mailMode as any;
    if (tip) message.success(tip);
  } finally {
    saving.value = false;
  }
}

watch(
  () => [sharedReadiness.waMode, sharedReadiness.mailMode] as const,
  ([wa, mail]) => {
    if (cfg.value.waMode !== wa) cfg.value.waMode = wa;
    if (cfg.value.mailMode !== mail) cfg.value.mailMode = mail;
  },
);

async function patchSkills(p: Partial<AgentApi.Skills>, tip = '已自动保存') {
  if (!skills.value) return;
  const next = { ...clone(skills.value), ...p };
  await save({ skills: next }, tip);
}

function startEditName() {
  nameDraft.value = cfg.value.agentName || sharedAgentName.value;
  editingName.value = true;
}

async function saveName() {
  editingName.value = false;
  const v = nameDraft.value.trim();
  if (v && v !== cfg.value.agentName) await persistCfg({ agentName: v });
}

function modeText(m?: string) {
  if (m === 'auto') return '自动回复';
  if (m === 'draft') return '只起草';
  return '已关闭';
}

let dutyTimer: ReturnType<typeof setTimeout> | undefined;
function onDutyInput(v: string) {
  cfg.value.extraInstructions = v;
  if (dutyTimer) clearTimeout(dutyTimer);
  dutyTimer = setTimeout(() => persistCfg({ extraInstructions: v }, ''), 700);
}

let sigTimer: ReturnType<typeof setTimeout> | undefined;
function onSignatureInput(v: string) {
  cfg.value.mailSignature = v;
  if (sigTimer) clearTimeout(sigTimer);
  sigTimer = setTimeout(() => persistCfg({ mailSignature: v }, ''), 700);
}

const autoResearchAndCrm = computed(
  () => Boolean(skills.value?.autoResearch || cfg.value.leadAutoCreate),
);

async function toggleAutoResearchAndCrm(v: boolean) {
  await Promise.all([
    skills.value ? patchSkills({ autoResearch: v }, '') : Promise.resolve(),
    persistCfg({ leadAutoCreate: v }, ''),
  ]);
  message.success(v ? '已开启新询盘自动背调与建档' : '已关闭自动背调与建档');
}

onMounted(async () => {
  const [c, , files] = await Promise.all([
    getAiConfig().catch(() => ({}) as ChannelAiApi.Config),
    load().catch(() => undefined),
    getKnowledgeFiles().catch(() => []),
  ]);
  cfg.value = c;
  knowledgeFileCount.value = files.length;
  if (c.agentName) sharedAgentName.value = c.agentName;
  sharedReadiness.activeRoleTitle = '外贸工厂业务员';
  void refreshAgentReadiness();
});
</script>

<template>
  <div class="st">
    <header class="st__head">
      <div>
        <h2 class="st__title">第 1 步 · 确认身份与能力授权</h2>
        <p class="st__sub">
          已默认加载平台标准「外贸工厂业务员」真人化销售策略，无需自行写提示词或选风格，确认对外称呼并开启能力即可
        </p>
      </div>
      <span class="st__autosave">
        <span class="st__dot" :class="{ saving }"></span>
        <span>{{ saving ? '保存中…' : '自动保存已开启' }}</span>
      </span>
    </header>

    <!-- 未接入大模型引擎时，第 1 步顶部直接引导一步接入 -->
    <section
      v-if="sharedReadiness.loaded && !sharedReadiness.hasModel"
      class="flex flex-wrap items-center justify-between gap-3 rounded-2xl border border-solid border-[#F59E0B]/35 bg-[#FFFBEB] px-4 py-3"
    >
      <div class="flex min-w-0 items-center gap-2.5">
        <span class="grid size-8 shrink-0 place-items-center rounded-xl bg-[#FEF3C7] text-[#B45309]">
          <IconifyIcon icon="lucide:cpu" class="size-4" />
        </span>
        <div class="min-w-0">
          <div class="text-[13px] font-bold text-[#92400E]">
            上岗前请先接入大模型引擎（DeepSeek / 通义千问 / OpenAI 等）
          </div>
          <div class="text-[11.5px] text-[#B45309]">
            接入 API Key 后，即可使用官网一键建库、右侧模拟测试与正式自动接待
          </div>
        </div>
      </div>
      <button
        type="button"
        class="st-mini-btn shrink-0"
        @click="triggerOpenModelConfig()"
      >
        <IconifyIcon icon="lucide:key-round" class="size-3.5" />
        <span>立即接入大模型 ›</span>
      </button>
    </section>

    <!-- 卡片 1：单一固定人设说明（平台负责通用外贸销售逻辑，企业负责产品事实资料） -->
    <section class="st-card">
      <div class="st-card__head flex flex-wrap items-center justify-between gap-2">
        <div class="flex items-center gap-2.5">
          <span class="grid size-9 shrink-0 place-items-center rounded-xl bg-[#E8F2FF] text-[#0071E3]">
            <IconifyIcon icon="lucide:factory" class="size-5" />
          </span>
          <div>
            <div class="flex flex-wrap items-center gap-2">
              <b class="!inline">默认角色：外贸工厂业务员</b>
              <span class="rounded-full bg-[#EAF9EE] px-2.5 py-0.5 text-[11px] font-semibold text-[#1E7E34]">
                已自动加载出厂策略
              </span>
            </div>
            <small>
              平台统一维护外贸真人化沟通逻辑与销售规则；贵司只需提供真实产品目录、MOQ 与报价政策
            </small>
          </div>
        </div>
        <span class="st-maturity">
          <span>就绪度 {{ maturityPercent }}%</span>
        </span>
      </div>

      <div class="grid grid-cols-1 gap-2.5 sm:grid-cols-3">
        <div
          v-for="item in FACTORY_HIGHLIGHTS"
          :key="item.title"
          class="rounded-xl bg-[#F7F8FB] p-3"
        >
          <div class="flex items-center gap-1.5 text-[12.5px] font-bold text-[#1D1D1F]">
            <IconifyIcon :icon="item.icon" class="size-3.5 text-[#0071E3]" />
            <span>{{ item.title }}</span>
          </div>
          <p class="m-0 mt-1 text-[11.5px] leading-relaxed text-[#636366]">
            {{ item.desc }}
          </p>
        </div>
      </div>

      <div class="mt-3 flex flex-wrap items-center justify-between gap-2 rounded-xl bg-[#F5F9FF] px-3.5 py-2.5 text-[12px] text-[#3A3A3C]">
        <span>
          接下来到<b>第 2 步</b>上传产品目录、规格书与价格政策，AI 即可严格依据真实资料接待买家
        </span>
        <button
          type="button"
          class="st-mini-btn st-mini-btn--ghost shrink-0"
          @click="router.replace({ query: { tab: 'knowledge' } })"
        >
          <span>去第 2 步喂资料 ›</span>
        </button>
      </div>
    </section>

    <!-- 卡片 2：对外身份与选填补充 -->
    <section class="st-card">
      <div class="st-card__head">
        <b>对外身份信息</b>
        <small>无需编写复杂人设提示词，确认对外业务员称呼即可</small>
      </div>

      <div class="st-form-grid">
        <div class="st-row">
          <div class="st-row__label">
            <b>AI 对外称呼</b>
            <small>买家看到的业务员名字</small>
          </div>
          <div class="flex items-center gap-2">
            <template v-if="editingName">
              <Input
                v-model:value="nameDraft"
                size="small"
                class="!w-48"
                :maxlength="64"
                autofocus
                @press-enter="saveName"
                @keydown.esc="editingName = false"
              />
              <button type="button" class="st-mini-btn" @mousedown.prevent="saveName">
                保存
              </button>
            </template>
            <template v-else>
              <span class="text-[13.5px] font-semibold text-[#1D1D1F]">
                {{ cfg.agentName || sharedAgentName }}
              </span>
              <button type="button" class="st-mini-btn st-mini-btn--ghost" @click="startEditName">
                改名
              </button>
            </template>
          </div>
        </div>

        <div class="st-row">
          <div class="st-row__label">
            <b>默认回复语言</b>
            <small>建议自动跟随买家语言</small>
          </div>
          <Select
            :value="cfg.defaultLanguage || 'auto'"
            size="small"
            class="!w-52"
            :options="LANGS"
            @change="(v: any) => persistCfg({ defaultLanguage: String(v) })"
          />
        </div>

        <div class="st-row st-row--col">
          <div class="st-row__label">
            <b>企业补充要求（选填，不填即可直接使用）</b>
            <small>仅需补充贵司特殊业务规矩（如报价币种、主力市场），输入后自动保存</small>
          </div>
          <Textarea
            :value="cfg.extraInstructions"
            :rows="2"
            :maxlength="500"
            placeholder="选填：例如「报价默认使用 USD FOB 深圳；定制 Logo 起订量 500 件」…"
            @update:value="onDutyInput"
          />
        </div>

        <div class="st-row st-row--col">
          <div class="st-row__label">
            <b>邮件回复落款签名（选填）</b>
            <small>AI 代写或自动回复外贸邮件时自动附在末尾</small>
          </div>
          <Textarea
            :value="cfg.mailSignature"
            :rows="2"
            :maxlength="500"
            placeholder="例如：Best regards,&#10;Alex · Export Sales Manager"
            @update:value="onSignatureInput"
          />
        </div>
      </div>
    </section>

    <!-- 卡片 3：4 个核心大白话能力开关（全局接待模式开关统一收口至第 3 步） -->
    <section class="st-card">
      <div class="st-card__head flex flex-wrap items-center justify-between gap-2">
        <div>
          <b>核心能力开关（开启即生效）</b>
          <small>决定 AI 接待时具备哪些业务能力；各渠道「关闭 / 只起草 / 自动回复」总开关统一在第 3 步集中管理</small>
        </div>
        <button
          type="button"
          class="st-mini-btn st-mini-btn--ghost shrink-0"
          @click="router.replace({ query: { tab: 'safety' } })"
        >
          <span>
            当前接待：社媒 {{ modeText(sharedReadiness.waMode) }} · 邮件
            {{ modeText(sharedReadiness.mailMode) }} · 去第 3 步调整 ›
          </span>
        </button>
      </div>

      <div class="st-switches">
        <div class="st-sw-row">
          <span class="st-sw-icon is-blue">
            <IconifyIcon icon="lucide:file-text" class="size-4" />
          </span>
          <div class="min-w-0 flex-1">
            <b>主动发送产品目录与云盘资料</b>
            <p>买家索要目录、规格书或证书时，AI 自动匹配知识库文件发给对方</p>
          </div>
          <Switch
            aria-label="主动发送产品目录与云盘资料"
            :checked="Boolean(skills?.sendFiles)"
            :disabled="!skills"
            @change="(v: any) => patchSkills({ sendFiles: Boolean(v) })"
          />
        </div>

        <div class="st-sw-row">
          <span class="st-sw-icon is-green">
            <IconifyIcon icon="lucide:clock-4" class="size-4" />
          </span>
          <div class="min-w-0 flex-1">
            <b>买家沉默超时自动温和跟进</b>
            <p>客户读完消息未回复时，在合理窗口期内自动提醒一次，防丢单</p>
          </div>
          <Switch
            aria-label="买家沉默超时自动温和跟进"
            :checked="Boolean(skills?.followUp)"
            :disabled="!skills"
            @change="(v: any) => patchSkills({ followUp: Boolean(v) })"
          />
        </div>

        <div class="st-sw-row">
          <span class="st-sw-icon is-amber">
            <IconifyIcon icon="lucide:badge-dollar-sign" class="size-4" />
          </span>
          <div class="min-w-0 flex-1">
            <b>按知识库自动给出参考报价</b>
            <p>关闭则遇到询价时自动转交真人销售，避免报错底价</p>
          </div>
          <Switch
            aria-label="按知识库自动给出参考报价"
            :checked="Boolean(skills?.quote)"
            :disabled="!skills"
            @change="(v: any) => patchSkills({ quote: Boolean(v) })"
          />
        </div>

        <div class="st-sw-row">
          <span class="st-sw-icon is-purple">
            <IconifyIcon icon="lucide:radar" class="size-4" />
          </span>
          <div class="min-w-0 flex-1">
            <b>新询盘自动背调并录入 CRM</b>
            <p>新买家进线后自动识别意向建档并核验官网/背景，省去手工录入</p>
          </div>
          <Switch
            aria-label="新询盘自动背调并录入 CRM"
            :checked="autoResearchAndCrm"
            :disabled="!skills"
            @change="(v: any) => toggleAutoResearchAndCrm(Boolean(v))"
          />
        </div>

        <div
          v-if="autoResearchAndCrm && !settings?.webSearch?.hasKey"
          class="st-sw-row st-sw-row--warn"
        >
          <span class="st-sw-icon is-amber">
            <IconifyIcon icon="lucide:globe" class="size-4" />
          </span>
          <div class="min-w-0 flex-1">
            <b>尚未配置联网搜索密钥（Tavily）</b>
            <p>配置后即可全网反查买家电话、邮箱与受限官网背景</p>
          </div>
          <button
            type="button"
            class="st-mini-btn"
            @click="router.replace({ query: { tab: 'setup', openModel: '1' } })"
          >
            去配置 ›
          </button>
        </div>

        <div v-if="cfg.leadAutoCreate" class="st-sw-row st-sw-row--sub">
          <span class="st-sw-icon is-blue">
            <IconifyIcon icon="lucide:sparkles" class="size-4" />
          </span>
          <div class="min-w-0 flex-1">
            <b>AI 自动提取公司、国家与采购需求</b>
            <p>关闭时仅按邮箱域名和电话区号识别国家，开启后自动从询盘正文提取产品与数量</p>
          </div>
          <Switch
            aria-label="AI 自动提取公司、国家与采购需求"
            :checked="Boolean(cfg.leadAiExtract)"
            @change="(v: any) => persistCfg({ leadAiExtract: Boolean(v) })"
          />
        </div>
      </div>

      <div class="st-more">
        <span>需要精细配置追问字段、报价区间、联网搜索或学习真人话术？</span>
        <button
          type="button"
          class="st-more__link"
          @click="router.replace({ query: { tab: 'advanced', sub: 'skills' } })"
        >
          进入高级设置 ›
        </button>
      </div>
    </section>

    <!-- 底部向导流转 -->
    <div class="flex flex-wrap items-center justify-between gap-2 rounded-2xl bg-white px-4 py-3 shadow-[0_1px_2px_rgba(0,0,0,0.03)] ring-1 ring-black/[0.05]">
      <span class="text-[12.5px] text-[#636366]">
        第 1 步对外身份与能力已就绪，下一步去上传企业与产品资料
      </span>
      <button
        type="button"
        class="st-mini-btn shrink-0"
        @click="router.replace({ query: { tab: 'knowledge' } })"
      >
        <span>下一步：喂企业资料</span>
        <IconifyIcon icon="lucide:arrow-right" class="size-3.5" />
      </button>
    </div>
  </div>
</template>

<style scoped>
.st {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.st__head {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
  align-items: flex-start;
  justify-content: space-between;
}

.st__title {
  margin: 0;
  font-size: 20px;
  font-weight: 700;
  color: #1d1d1f;
  letter-spacing: -0.015em;
}

.st__sub {
  margin: 4px 0 0;
  font-size: 13px;
  color: #636366;
}

.st__autosave {
  display: inline-flex;
  gap: 6px;
  align-items: center;
  padding: 5px 11px;
  font-size: 12px;
  font-weight: 500;
  color: #636366;
  background: rgb(255 255 255 / 88%);
  border: 0.5px solid rgb(60 60 67 / 10%);
  border-radius: 999px;
}

.st__dot {
  width: 6px;
  height: 6px;
  background: #34c759;
  border-radius: 50%;
}

.st__dot.saving {
  background: #0071e3;
}

.st-card {
  padding: 18px 20px;
  background: #fff;
  border: 0.5px solid rgb(60 60 67 / 9%);
  border-radius: 18px;
  box-shadow: var(--ap-shadow-rest);
}

.st-card__head {
  margin-bottom: 14px;
}

.st-card__head b {
  display: block;
  font-size: 14.5px;
  font-weight: 700;
  color: #1d1d1f;
}

.st-card__head small {
  display: block;
  margin-top: 2px;
  font-size: 12px;
  color: #636366;
}

.st-presets {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px;
}

.st-maturity {
  display: inline-flex;
  align-items: center;
  padding: 3px 10px;
  font-size: 11.5px;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
  color: #0071e3;
  background: #e8f2ff;
  border-radius: 999px;
}

.st-expand-enter-active,
.st-expand-leave-active {
  transition:
    opacity 180ms cubic-bezier(0.16, 1, 0.3, 1),
    transform 180ms cubic-bezier(0.16, 1, 0.3, 1);
}

.st-expand-enter-from,
.st-expand-leave-to {
  opacity: 0;
  transform: translateY(-4px);
}

@media (prefers-reduced-motion: reduce) {
  .st-expand-enter-active,
  .st-expand-leave-active {
    transition: none;
  }
}

.st-preset__icon.is-amber {
  color: #9a4400;
  background: #fff4e0;
}

.st-feed-box {
  padding: 13px 14px;
  margin-top: 14px;
  background: #f7f8fb;
  border-radius: 14px;
}

.st-site-bar {
  display: flex;
  gap: 8px;
  align-items: center;
  padding: 5px 5px 5px 12px;
  margin-bottom: 10px;
  background: #fff;
  border: 0.5px solid rgb(60 60 67 / 12%);
  border-radius: 999px;
  transition:
    border-color 160ms ease,
    box-shadow 160ms ease;
}

.st-site-bar:focus-within {
  border-color: #0071e3;
  box-shadow: 0 0 0 3px rgb(0 113 227 / 12%);
}

.st-feed-list {
  display: flex;
  flex-direction: column;
  overflow: hidden;
  background: #fff;
  border: 0.5px solid rgb(60 60 67 / 8%);
  border-radius: 12px;
}

.st-feed-row {
  display: flex;
  gap: 10px;
  align-items: center;
  justify-content: space-between;
  padding: 10px 12px;
  transition: background-color 140ms ease;
}

.st-feed-row + .st-feed-row {
  border-top: 0.5px solid rgb(60 60 67 / 8%);
}

.st-feed-row:hover {
  background: #fafbfd;
}

.st-preset {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 13px 14px;
  text-align: left;
  cursor: pointer;
  background: #f7f8fb;
  border: 1px solid rgb(60 60 67 / 6%);
  border-radius: 14px;
  transition:
    background-color 160ms cubic-bezier(0.16, 1, 0.3, 1),
    border-color 160ms cubic-bezier(0.16, 1, 0.3, 1),
    box-shadow 180ms cubic-bezier(0.16, 1, 0.3, 1),
    transform 140ms cubic-bezier(0.16, 1, 0.3, 1);
}

.st-preset:hover {
  background: #f2f7ff;
  border-color: rgb(0 113 227 / 28%);
  box-shadow: 0 4px 12px rgb(0 113 227 / 6%);
}

.st-preset:active {
  transform: scale(0.985);
}

.st-preset.on {
  background: #eef5ff;
  border-color: #0071e3;
  box-shadow: 0 2px 10px rgb(0 113 227 / 10%);
}

.st-preset__icon {
  display: grid;
  place-items: center;
  width: 30px;
  height: 30px;
  border-radius: 9px;
}

.st-preset__icon.is-blue {
  color: #0071e3;
  background: #e8f2ff;
}

.st-preset__icon.is-green {
  color: #1e7e34;
  background: #eaf9ee;
}

.st-preset__icon.is-purple {
  color: #6d28d9;
  background: #f3eefe;
}

.st-preset__tag {
  padding: 2px 8px;
  font-size: 11px;
  font-weight: 600;
  color: #636366;
  background: rgb(255 255 255 / 90%);
  border-radius: 999px;
}

.st-preset__title {
  font-size: 13.5px;
  font-weight: 700;
  color: #1d1d1f;
}

.st-preset__desc {
  margin: 0;
  font-size: 12px;
  line-height: 1.55;
  color: #636366;
}

.st-form-grid {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.st-row {
  display: flex;
  gap: 12px;
  align-items: center;
  justify-content: space-between;
  padding: 10px 14px;
  background: #f7f8fb;
  border-radius: 12px;
}

.st-row--col {
  flex-direction: column;
  align-items: stretch;
  gap: 8px;
}

.st-row__label b {
  display: block;
  font-size: 13px;
  font-weight: 600;
  color: #1d1d1f;
}

.st-row__label small {
  display: block;
  margin-top: 1px;
  font-size: 11.5px;
  color: #636366;
}

.st-mini-btn {
  display: inline-flex;
  gap: 5px;
  align-items: center;
  justify-content: center;
  height: 28px;
  padding: 0 12px;
  font-size: 12px;
  font-weight: 600;
  line-height: 1;
  color: #fff;
  white-space: nowrap;
  cursor: pointer;
  background: #0071e3;
  border: 0;
  border-radius: 999px;
  transition:
    background-color 160ms ease,
    opacity 160ms ease;
}

.st-mini-btn:hover:not(:disabled) {
  background: #0066cc;
}

.st-mini-btn:disabled {
  cursor: not-allowed;
  opacity: 0.45;
}

.st-mini-btn--ghost {
  color: #0071e3;
  background: #e8f2ff;
}

.st-mini-btn--ghost:hover:not(:disabled) {
  background: #dbeafe;
}

.st-tone-pill {
  height: 30px;
  padding: 0 13px;
  font-size: 12.5px;
  font-weight: 500;
  color: #3a3a3c;
  cursor: pointer;
  background: #fff;
  border: 0.5px solid rgb(60 60 67 / 12%);
  border-radius: 999px;
  transition:
    background-color 150ms cubic-bezier(0.16, 1, 0.3, 1),
    color 150ms cubic-bezier(0.16, 1, 0.3, 1),
    border-color 150ms cubic-bezier(0.16, 1, 0.3, 1);
}

.st-tone-pill.on {
  font-weight: 600;
  color: #fff;
  background: #0071e3;
  border-color: #0071e3;
}

.st-switches {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.st-sw-row.st-sw-row--sub {
  background: #f5f9ff;
}

/* 用 inset 阴影而非 border，避免 0.5px 边框把这一行的图标/文字整体挤偏 */
.st-sw-row.st-sw-row--warn {
  background: #fffaf0;
  box-shadow: inset 0 0 0 1px rgb(255 149 0 / 24%);
}

.st-sw-row {
  display: flex;
  gap: 12px;
  align-items: center;
  padding: 12px 14px;
  background: #f7f8fb;
  border-radius: 13px;
}

.st-sw-row b {
  display: block;
  font-size: 13.5px;
  font-weight: 600;
  color: #1d1d1f;
}

.st-sw-row p {
  margin: 2px 0 0;
  font-size: 12px;
  color: #636366;
}

.st-sw-icon {
  display: grid;
  flex: none;
  place-items: center;
  width: 34px;
  height: 34px;
  border-radius: 10px;
}

.st-sw-icon.is-blue {
  color: #0071e3;
  background: #e8f2ff;
}

.st-sw-icon.is-green {
  color: #1e7e34;
  background: #eaf9ee;
}

.st-sw-icon.is-amber {
  color: #9a4400;
  background: #fff4e0;
}

.st-sw-icon.is-purple {
  color: #6d28d9;
  background: #f3eefe;
}

.st-more {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  align-items: center;
  justify-content: space-between;
  padding-top: 12px;
  margin-top: 12px;
  font-size: 12px;
  color: #636366;
  border-top: 0.5px solid rgb(60 60 67 / 8%);
}

.st-more__link {
  padding: 0;
  font-size: 12px;
  font-weight: 600;
  color: #0071e3;
  cursor: pointer;
  background: transparent;
  border: 0;
}

.st-more__link:hover {
  text-decoration: underline;
}

@media (width <= 860px) {
  .st-presets,
  .st-mode-grid {
    grid-template-columns: 1fr;
  }
}
</style>
