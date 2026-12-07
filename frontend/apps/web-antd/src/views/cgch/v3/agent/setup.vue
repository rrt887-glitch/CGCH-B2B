<script lang="ts" setup>
/**
 * 步骤 2 · 定人设与能力（小白傻瓜式一页搞定）：
 * 1. 顶部 3 张外贸岗位一键预设卡（点一下自动配好人设、性格与核心技能，支持 5 秒撤销）
 * 2. 极简身份设置（对外称呼、沟通性格、默认语言、一句话职责）
 * 3. 核心能力 4 个大白话自动保存开关（发目录、自动跟进、参考报价、自动背调建档）
 */
import type { AgentApi } from '#/api/channel/agent';
import type { ChannelAiApi } from '#/api/channel/ai';

import { computed, h, onMounted, ref } from 'vue';
import { useRouter } from 'vue-router';

import { IconifyIcon } from '@vben/icons';

import { Input, message, Select, Switch, Textarea } from 'ant-design-vue';

import { getAiConfig, saveAiConfig } from '#/api/channel/ai';

import { clone, sharedAgentName, useAgentSettings } from './use-settings';

const router = useRouter();
const { settings, load, save } = useAgentSettings();

const cfg = ref<ChannelAiApi.Config>({});
const saving = ref(false);
const editingName = ref(false);
const nameDraft = ref('');

const skills = computed(() => settings.value?.skills);

const ROLE_PRESETS = [
  {
    key: 'oem',
    title: '外贸工厂业务员',
    tag: 'OEM / ODM',
    desc: '专业严谨，擅长接定制询盘、追问规格与交期、自动发目录并背调买家。',
    icon: 'lucide:factory',
    tint: 'blue',
    agentName: 'Alex (Export Sales)',
    personality: 'professional',
    extraInstructions:
      '你是外贸制造工厂的资深海外销售代表，专注 OEM/ODM 定制订单。主动了解买家的目标产品规格、预计采购量、认证要求与目标交期，先专业解答再推进报价或寄样。',
    skills: { sendFiles: true, followUp: true, quote: false, autoResearch: true },
    leadAutoCreate: true,
  },
  {
    key: 'wholesale',
    title: '现货批发顾问',
    tag: '快反成单',
    desc: '高效简洁，直接回答起订量、现货库存与参考价，久未回复自动温和跟进。',
    icon: 'lucide:package-check',
    tint: 'green',
    agentName: 'Emma (Sales Support)',
    personality: 'concise',
    extraInstructions:
      '你是跨境现货批发顾问，回答简短干练、重点突出起订量 MOQ、现货发运周期与阶梯参考价，积极引导客户确认型号与收货国家以便核算运费。',
    skills: { sendFiles: true, followUp: true, quote: true, autoResearch: true },
    leadAutoCreate: true,
  },
  {
    key: 'qualifier',
    title: '售前询盘筛选员',
    tag: '只筛不报价',
    desc: '温和友好，负责 24 小时秒回接待、收集买家需求与背调，报价一律交真人。',
    icon: 'lucide:filter',
    tint: 'purple',
    agentName: 'Sophia (Inquiry Desk)',
    personality: 'friendly',
    extraInstructions:
      '你是外贸售前接待专员，热情礼貌地第一时间回复海外买家，了解对方的公司背景、目标产品、采购数量和国家地区；涉及具体报价和折扣时告知将由专属客户经理跟进。',
    skills: { sendFiles: true, followUp: false, quote: false, autoResearch: true },
    leadAutoCreate: true,
  },
];

const PERSONALITIES = [
  { value: 'professional', label: '专业严谨' },
  { value: 'concise', label: '高效简洁' },
  { value: 'friendly', label: '温和友好' },
  { value: 'proactive', label: '积极推进' },
  { value: 'calm', label: '冷静专业' },
];

const LANGS = [
  { value: 'auto', label: '自动跟随买家语言（推荐）' },
  { value: 'en', label: 'English' },
  { value: 'zh', label: '中文' },
  { value: 'es', label: 'Español' },
  { value: 'de', label: 'Deutsch' },
  { value: 'fr', label: 'Français' },
  { value: 'ja', label: '日本語' },
];

const activePresetKey = computed(() => {
  const cur = (cfg.value.extraInstructions || '').trim();
  return ROLE_PRESETS.find((p) => p.extraInstructions === cur)?.key;
});

async function persistCfg(patch: Partial<ChannelAiApi.Config>, tip = '已自动保存') {
  saving.value = true;
  try {
    const next = { ...cfg.value, ...patch };
    await saveAiConfig(next);
    cfg.value = next;
    if (patch.agentName) sharedAgentName.value = patch.agentName;
    if (tip) message.success(tip);
  } finally {
    saving.value = false;
  }
}

async function patchSkills(p: Partial<AgentApi.Skills>, tip = '已自动保存') {
  if (!skills.value) return;
  const next = { ...clone(skills.value), ...p };
  await save({ skills: next }, tip);
}

async function applyRolePreset(p: (typeof ROLE_PRESETS)[number]) {
  const prevCfg = clone(cfg.value);
  const prevSkills = skills.value ? clone(skills.value) : undefined;
  saving.value = true;
  try {
    await persistCfg(
      {
        agentName: p.agentName,
        personality: p.personality,
        extraInstructions: p.extraInstructions,
        leadAutoCreate: p.leadAutoCreate,
      },
      '',
    );
    if (skills.value) {
      await patchSkills(p.skills, '');
    }
    const toastKey = `agent-preset-${Date.now()}`;
    message.success({
      key: toastKey,
      duration: 5,
      content: h('span', { class: 'inline-flex items-center gap-2' }, [
        h('span', `已一键套用「${p.title}」配置`),
        h(
          'button',
          {
            type: 'button',
            class:
              'cursor-pointer border-0 bg-transparent p-0 text-[12px] font-semibold text-[#0071E3] underline',
            onClick: async () => {
              message.destroy(toastKey);
              await persistCfg(prevCfg, '');
              if (prevSkills) await save({ skills: prevSkills }, '');
              message.info('已撤销，恢复原配置');
            },
          },
          '撤销',
        ),
      ]),
    });
  } finally {
    saving.value = false;
  }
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

const MODES = [
  { value: 'off', label: '关闭' },
  { value: 'draft', label: '只起草' },
  { value: 'auto', label: '自动回复' },
] as const;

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
  const [c] = await Promise.all([
    getAiConfig().catch(() => ({}) as ChannelAiApi.Config),
    load().catch(() => undefined),
  ]);
  cfg.value = c;
  if (c.agentName) sharedAgentName.value = c.agentName;
});
</script>

<template>
  <div class="st">
    <header class="st__head">
      <div>
        <h2 class="st__title">定人设与能力</h2>
        <p class="st__sub">
          选一个外贸岗位预设即可开箱即用，所有开关实时自动保存，随时在右侧对话测试
        </p>
      </div>
      <span class="st__autosave">
        <span class="st__dot" :class="{ saving }"></span>
        <span>{{ saving ? '保存中…' : '自动保存已开启' }}</span>
      </span>
    </header>

    <!-- 卡片 1：一键套用外贸岗位预设 -->
    <section class="st-card">
      <div class="st-card__head">
        <b>一键选岗位（推荐小白直接点选）</b>
        <small>自动配好对外称呼、沟通性格、职责与核心技能</small>
      </div>
      <div class="st-presets">
        <button
          v-for="p in ROLE_PRESETS"
          :key="p.key"
          type="button"
          class="st-preset"
          :class="{ on: activePresetKey === p.key }"
          @click="applyRolePreset(p)"
        >
          <div class="flex items-center justify-between gap-2">
            <span class="st-preset__icon" :class="`is-${p.tint}`">
              <IconifyIcon :icon="p.icon" class="size-4" />
            </span>
            <span class="st-preset__tag">{{ p.tag }}</span>
          </div>
          <div class="st-preset__title">{{ p.title }}</div>
          <p class="st-preset__desc">{{ p.desc }}</p>
        </button>
      </div>
    </section>

    <!-- 卡片 2：极简身份与语气 -->
    <section class="st-card">
      <div class="st-card__head">
        <b>身份与语气微调</b>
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
            <b>沟通性格</b>
          </div>
          <div class="flex flex-wrap gap-2">
            <button
              v-for="t in PERSONALITIES"
              :key="t.value"
              type="button"
              class="st-tone-pill"
              :class="{ on: (cfg.personality || 'professional') === t.value }"
              @click="persistCfg({ personality: t.value })"
            >
              {{ t.label }}
            </button>
          </div>
        </div>

        <div class="st-row st-row--col">
          <div class="st-row__label">
            <b>角色职责说明（选填）</b>
            <small>用大白话告诉 AI 你的产品定位与接待原则，输入后自动保存</small>
          </div>
          <Textarea
            :value="cfg.extraInstructions"
            :rows="3"
            :maxlength="500"
            placeholder="例如：专注 LED 灯具出口，先确认采购量与认证标准再引导报价…"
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

    <!-- 卡片 3：渠道接待模式 + 4 个核心大白话能力开关 -->
    <section class="st-card">
      <div class="st-card__head">
        <b>渠道接待模式与核心能力（开启即生效）</b>
        <small>新手建议先选「只起草」观察效果，放心后再切「自动回复」</small>
      </div>

      <div class="st-mode-grid">
        <div class="st-mode-row">
          <div>
            <b>WhatsApp / 即时会话</b>
            <small>收到买家消息时的 AI 响应方式</small>
          </div>
          <div class="st-seg">
            <button
              v-for="m in MODES"
              :key="m.value"
              type="button"
              :class="{ on: (cfg.waMode || 'off') === m.value }"
              @click="persistCfg({ waMode: m.value })"
            >
              {{ m.label }}
            </button>
          </div>
        </div>

        <div class="st-mode-row">
          <div>
            <b>外贸邮件</b>
            <small>收到询盘邮件时的 AI 响应方式</small>
          </div>
          <div class="st-seg">
            <button
              v-for="m in MODES"
              :key="m.value"
              type="button"
              :class="{ on: (cfg.mailMode || 'off') === m.value }"
              @click="persistCfg({ mailMode: m.value })"
            >
              {{ m.label }}
            </button>
          </div>
        </div>
      </div>

      <div class="st-switches mt-3">
        <div class="st-sw-row">
          <span class="st-sw-icon is-blue">
            <IconifyIcon icon="lucide:file-text" class="size-4" />
          </span>
          <div class="min-w-0 flex-1">
            <b>主动发送产品目录与云盘资料</b>
            <p>买家索要目录、规格书或证书时，AI 自动匹配知识库文件发给对方</p>
          </div>
          <Switch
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
            <p>配置后即可全网反查买家电话、邮箱与 403 反爬官网</p>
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
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 10px;
}

.st-preset {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 13px 14px;
  text-align: left;
  cursor: pointer;
  background: #f7f8fb;
  border: 1.5px solid transparent;
  border-radius: 14px;
  transition:
    background-color 160ms cubic-bezier(0.16, 1, 0.3, 1),
    border-color 160ms cubic-bezier(0.16, 1, 0.3, 1),
    transform 140ms cubic-bezier(0.16, 1, 0.3, 1);
}

.st-preset:hover {
  background: #f0f6ff;
  border-color: rgb(0 113 227 / 28%);
}

.st-preset:active {
  transform: scale(0.985);
}

.st-preset.on {
  background: #eef5ff;
  border-color: #0071e3;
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
  height: 26px;
  padding: 0 11px;
  font-size: 12px;
  font-weight: 600;
  color: #fff;
  cursor: pointer;
  background: #0071e3;
  border: 0;
  border-radius: 999px;
}

.st-mini-btn--ghost {
  color: #0071e3;
  background: #e8f2ff;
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

.st-mode-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px;
}

.st-mode-row {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 12px 14px;
  background: #f7f8fb;
  border-radius: 13px;
}

.st-mode-row b {
  display: block;
  font-size: 13px;
  font-weight: 600;
  color: #1d1d1f;
}

.st-mode-row small {
  display: block;
  margin-top: 1px;
  font-size: 11.5px;
  color: #636366;
}

.st-seg {
  display: grid;
  grid-template-columns: repeat(3, 1fr);
  gap: 2px;
  padding: 2.5px;
  background: rgb(118 118 128 / 11%);
  border-radius: 9px;
}

.st-seg button {
  height: 28px;
  font-size: 12px;
  font-weight: 500;
  color: #636366;
  cursor: pointer;
  background: transparent;
  border: 0;
  border-radius: 7px;
  transition:
    background-color 150ms cubic-bezier(0.16, 1, 0.3, 1),
    color 150ms cubic-bezier(0.16, 1, 0.3, 1),
    box-shadow 150ms cubic-bezier(0.16, 1, 0.3, 1);
}

.st-seg button.on {
  font-weight: 600;
  color: #1d1d1f;
  background: #fff;
  box-shadow: 0 1px 3px rgb(0 0 0 / 8%);
}

.st-switches {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.st-sw-row--sub {
  margin-left: 18px;
  background: #f5f9ff;
}

.st-sw-row--warn {
  margin-left: 18px;
  background: #fffaf0;
  border: 0.5px solid rgb(255 149 0 / 24%);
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
