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

import { getKnowledgeFiles } from '#/api/channel/agent';
import {
  bootstrapWebsiteKnowledge,
  getAiConfig,
  saveAiConfig,
  saveKnowledge,
} from '#/api/channel/ai';

import { clone, sharedAgentName, useAgentSettings } from './use-settings';

const router = useRouter();
const { settings, load, save } = useAgentSettings();

const cfg = ref<ChannelAiApi.Config>({});
const saving = ref(false);
const editingName = ref(false);
const nameDraft = ref('');
const knowledgeFileCount = ref(0);
const previewPresetKey = ref<string | null>(null);
const insertingTemplateKey = ref<string | null>(null);
const websiteUrl = ref('');
const bootstrappingSite = ref(false);

async function runWebsiteBootstrap() {
  const url = websiteUrl.value.trim();
  if (!url) {
    message.warning('请输入公司官网或阿里国际站/独立站链接');
    return;
  }
  bootstrappingSite.value = true;
  try {
    const res = await bootstrapWebsiteKnowledge(url);
    knowledgeFileCount.value += res.created || 0;
    message.success(
      `已抓取 ${res.pages} 个页面，自动生成 ${res.created} 份基础资料并写入知识库`,
    );
    websiteUrl.value = '';
  } finally {
    bootstrappingSite.value = false;
  }
}

const skills = computed(() => settings.value?.skills);

const ROLE_PRESETS = [
  {
    key: 'oem',
    title: '外贸工厂业务员',
    tag: 'OEM / ODM',
    desc: '专业严谨，按标准工厂 SOP 接定制询盘：先摸需求与认证 → 推匹配方案 → 引导寄样/报价。',
    icon: 'lucide:factory',
    tint: 'blue',
    agentName: 'Alex (Export Sales)',
    personality: 'professional',
    mailSignature: 'Best regards,\nAlex · OEM/ODM Export Sales\nFactory Direct Supply',
    extraInstructions:
      '你是外贸制造工厂的资深海外销售代表，专注 OEM/ODM 定制订单。\n【接待 SOP】1. 礼貌回应并确认买家应用场景；2. 主动追问产品规格、定制要求（Logo/包装）、预计采购量 MOQ、目标认证（CE/UL/RoHS等）与目标交期；3. 信息明确后再推送对应产品目录或引导寄样/正式报价。\n【沟通红线】不随意承诺未经核实的底价与极短交期，遇到大幅砍价或复杂工艺定制转交人工确认。',
    skills: {
      sendFiles: true,
      followUp: true,
      followUpHours: 24,
      quote: false,
      autoResearch: true,
      askFields: ['产品规格', '采购数量', '认证要求', '目标交期'],
    },
    leadAutoCreate: true,
    feedChecklist: [
      { key: 'company', label: '工厂实力与产能简介', hint: '厂房面积、生产线、月产能与验厂资质', action: 'knowledge' as const },
      { key: 'catalog', label: '产品目录与技术规格书（PDF）', hint: '买家问参数时 AI 可直接自动发送', action: 'knowledge' as const },
      {
        key: 'moq_tpl',
        label: '打样、MOQ 与定制交期说明',
        hint: '没有现成文件？点右侧一键写入标准模板',
        action: 'template' as const,
        tplTitle: '【模板】OEM/ODM 打样、MOQ 与交期政策',
        tplContent: '1. 最小起订量（MOQ）：常规款 ___ 件起订，支持 Logo 定制与彩盒包装定制。\n2. 打样周期：常规样品 ___ 天寄出，样品费下单后可退还。\n3. 大货交期：确认样品及 30% 定金后 ___ 天内出货。',
      },
      {
        key: 'cert_tpl',
        label: '行业认证与质检标准清单',
        hint: '如 CE / UL / RoHS / ISO9001 证书说明',
        action: 'template' as const,
        tplTitle: '【模板】工厂认证与质检体系说明',
        tplContent: '我司已通过 ISO9001 质量管理体系认证，主力出口产品具备 CE / RoHS / FCC（按实际修改）认证，出货前执行 100% 全检并支持第三方验货。',
      },
    ],
  },
  {
    key: 'wholesale',
    title: '现货批发顾问',
    tag: '快反成单',
    desc: '高效简洁，直接报起订量、现货库存、阶梯参考价与发运周期，积极引导确认型号算运费。',
    icon: 'lucide:package-check',
    tint: 'green',
    agentName: 'Emma (Wholesale Team)',
    personality: 'concise',
    mailSignature: 'Best regards,\nEmma · Wholesale & Ready-to-Ship Team',
    extraInstructions:
      '你是跨境现货批发顾问，核心目标是快速促成试单与复购。\n【接待 SOP】1. 回复简洁直奔主题，优先给出起订量 MOQ、现货库存状态与阶梯参考价；2. 主动询问目标型号/SKU、数量以及收货国家/邮编，方便快速核算空运或海运运费；3. 引导客户先下小批试单体验品质。\n【沟通红线】不虚报库存，运费以实际物流核算为准。',
    skills: {
      sendFiles: true,
      followUp: true,
      followUpHours: 12,
      quote: true,
      autoResearch: true,
      askFields: ['意向型号', '采购数量', '收货国家'],
    },
    leadAutoCreate: true,
    feedChecklist: [
      { key: 'sku', label: '现货 SKU 目录与阶梯报价表（Excel/PDF）', hint: '包含型号、单价区间、起订量与箱规', action: 'knowledge' as const },
      {
        key: 'ship_tpl',
        label: '发货时效、包装与运费说明',
        hint: '一键填入现货发货与物流政策模板',
        action: 'template' as const,
        tplTitle: '【模板】现货发货周期与物流运费政策',
        tplContent: '1. 现货发货：付款后 ___ 小时内安排发出。\n2. 物流方式：支持 DHL/FedEx/UPS 国际快递、空派及海运双清包税。\n3. 付款方式：支持 T/T、PayPal、信用保障订单。',
      },
      { key: 'hot', label: '热销爆款卖点清单', hint: '帮 AI 在买家犹豫时优先推荐高转化款式', action: 'knowledge' as const },
    ],
  },
  {
    key: 'qualifier',
    title: '售前询盘筛选员',
    tag: '只筛不报价',
    desc: '24 小时礼貌秒回海外时差买家，摸清买家身份与采购意向，报价和折扣一律转真人。',
    icon: 'lucide:filter',
    tint: 'purple',
    agentName: 'Sophia (Inquiry Desk)',
    personality: 'friendly',
    mailSignature: 'Warm regards,\nSophia · Customer Inquiry Desk',
    extraInstructions:
      '你是外贸售前接待专员，负责 24 小时第一时间礼貌接待海外询盘并完成客户资格初筛。\n【接待 SOP】1. 热情欢迎并简短介绍公司主营品类；2. 温和了解买家公司名称、所在国家、目标产品与预计采购规模；3. 涉及具体单价、折扣、账期或寄样申请时，礼貌告知已记录需求并立刻转交专属客户经理跟进。\n【沟通红线】严禁自行报价或承诺任何折扣。',
    skills: {
      sendFiles: true,
      followUp: false,
      quote: false,
      autoResearch: true,
      askFields: ['公司名称', '目标产品', '采购数量', '国家地区'],
    },
    leadAutoCreate: true,
    feedChecklist: [
      { key: 'intro', label: '公司与主营产品线简介', hint: '让 AI 准确介绍你们做什么、擅长什么', action: 'knowledge' as const },
      {
        key: 'faq_tpl',
        label: '常见买家 FAQ（起订量/定制/样品）',
        hint: '一键填入售前高频问答模板',
        action: 'template' as const,
        tplTitle: '【模板】售前高频问答 FAQ',
        tplContent: 'Q: 你们是工厂还是贸易商？\nA: 我们是专业制造商，支持 OEM/ODM。\nQ: 可以先拿样品吗？\nA: 支持寄样，请提供您的收件地址与目标型号，我将为您安排专属经理对接。',
      },
    ],
  },
  {
    key: 'ka',
    title: '欧美大客户经理',
    tag: 'KA / 品牌合作',
    desc: '克制专业的商务英语风格，突出品质体系、合规验厂、NDA 保密与长期稳定供货能力。',
    icon: 'lucide:briefcase',
    tint: 'amber',
    agentName: 'Daniel (Key Account Manager)',
    personality: 'calm',
    mailSignature: 'Best regards,\nDaniel · Key Account Director\nCompliance & Strategic Supply',
    extraInstructions:
      '你是面向欧美品牌商与大型连锁商超的大客户经理，沟通克制、严谨、重契约精神。\n【接待 SOP】1. 重点强调我司研发合规能力、验厂资质（BSCI/ISO/Sedex）、知识产权保护（支持签署 NDA）与稳定交付记录；2. 主动了解对方的年度采购计划、目标市场法规认证与测试标准；3. 引导预约视频会议或安排技术团队对接。\n【沟通红线】避免低端促销感话术，绝不泄露其他客户品牌信息。',
    skills: {
      sendFiles: true,
      followUp: true,
      followUpHours: 48,
      quote: false,
      autoResearch: true,
      askFields: ['公司背景', '年度采购计划', '合规认证要求'],
    },
    leadAutoCreate: true,
    feedChecklist: [
      { key: 'deck', label: '英文公司介绍 PPT / 验厂资质手册', hint: '展示研发团队、产能与合规背书', action: 'knowledge' as const },
      {
        key: 'nda_tpl',
        label: '合规验厂与大客户合作流程说明',
        hint: '一键填入大客户商务合作模板',
        action: 'template' as const,
        tplTitle: '【模板】大客户合规、NDA 与合作流程',
        tplContent: '1. 支持签署双向 NDA 保密协议，严格保护品牌方模具与设计产权。\n2. 具备 BSCI / ISO9001 / Sedex 验厂资质（按实际修改），支持客户指定第三方验厂。\n3. 可提供专属项目经理 + 工程师团队一对一打样与量产追踪。',
      },
    ],
  },
];

const activePresetObj = computed(
  () => ROLE_PRESETS.find((p) => p.key === activePresetKey.value) ?? ROLE_PRESETS[0]!,
);

const maturityPercent = computed(() => {
  let score = 35; // 选好岗位基础分
  if (knowledgeFileCount.value > 0) score += 30;
  if (cfg.value.mailSignature?.trim()) score += 15;
  if ((cfg.value.waMode && cfg.value.waMode !== 'off') || (cfg.value.mailMode && cfg.value.mailMode !== 'off')) {
    score += 20;
  }
  return Math.min(100, score);
});

async function insertFeedTemplate(item: { key: string; tplTitle?: string; tplContent?: string }) {
  if (!item.tplTitle || !item.tplContent) return;
  insertingTemplateKey.value = item.key;
  try {
    await saveKnowledge({
      type: 'company',
      title: item.tplTitle,
      content: item.tplContent,
      enabled: true,
    });
    message.success('已一键写入知识库草稿，可随时去「① 喂资料 → 文字条目」补充具体数字');
  } finally {
    insertingTemplateKey.value = null;
  }
}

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
        mailSignature: cfg.value.mailSignature || p.mailSignature,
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
  const [c, , files] = await Promise.all([
    getAiConfig().catch(() => ({}) as ChannelAiApi.Config),
    load().catch(() => undefined),
    getKnowledgeFiles().catch(() => []),
  ]);
  cfg.value = c;
  knowledgeFileCount.value = files.length;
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

    <!-- 卡片 1：深度外贸岗位一键配置包 + 专属资料喂养清单 -->
    <section class="st-card">
      <div class="st-card__head flex flex-wrap items-center justify-between gap-2">
        <div>
          <b>深度岗位预设（内置专业外贸 SOP 与全套参数）</b>
          <small>一键套用即可拥有资深外贸老兵的接待逻辑，下方所有参数后期随时可微调</small>
        </div>
        <span class="st-maturity">
          <span>角色成熟度 {{ maturityPercent }}%</span>
        </span>
      </div>

      <div class="st-presets">
        <div
          v-for="p in ROLE_PRESETS"
          :key="p.key"
          class="st-preset"
          :class="{ on: activePresetKey === p.key }"
          role="button"
          tabindex="0"
          @click="applyRolePreset(p)"
          @keydown.enter.prevent="applyRolePreset(p)"
        >
          <div class="flex items-center justify-between gap-2">
            <span class="st-preset__icon" :class="`is-${p.tint}`">
              <IconifyIcon :icon="p.icon" class="size-4" />
            </span>
            <span class="st-preset__tag">{{ p.tag }}</span>
          </div>
          <div class="st-preset__title">{{ p.title }}</div>
          <p class="st-preset__desc">{{ p.desc }}</p>
          <div class="mt-auto flex items-center justify-between pt-1">
            <span class="text-[11px] font-medium text-[#636366]">
              含追问 {{ p.skills.askFields.length }} 项
            </span>
            <button
              type="button"
              class="cursor-pointer border-0 bg-transparent p-0 text-[11.5px] font-semibold text-[#0071E3] hover:underline"
              @click.stop="previewPresetKey = previewPresetKey === p.key ? null : p.key"
            >
              {{ previewPresetKey === p.key ? '收起 SOP' : '查看 SOP' }}
            </button>
          </div>
        </div>
      </div>

      <!-- 展开查看岗位内置 SOP -->
      <Transition name="st-expand">
        <div
          v-if="previewPresetKey"
          class="mt-3 rounded-xl bg-[#F5F9FF] p-3.5 text-[12px] leading-relaxed text-[#3A3A3C]"
        >
          <div class="mb-1 flex items-center justify-between font-semibold text-[#0071E3]">
            <span>
              「{{ ROLE_PRESETS.find((x) => x.key === previewPresetKey)?.title }}」内置接待 SOP 预览
            </span>
            <button
              type="button"
              class="cursor-pointer border-0 bg-transparent p-0 text-[11.5px] text-[#636366] hover:text-[#1D1D1F]"
              @click="previewPresetKey = null"
            >
              关闭
            </button>
          </div>
          <div class="whitespace-pre-wrap">
            {{ ROLE_PRESETS.find((x) => x.key === previewPresetKey)?.extraInstructions }}
          </div>
        </div>
      </Transition>

      <!-- 当前岗位专属「资料喂养清单」 -->
      <div class="st-feed-box">
        <div class="mb-2.5 flex flex-wrap items-center justify-between gap-2">
          <span class="inline-flex items-center gap-1.5 text-[12.5px] font-bold text-[#1D1D1F]">
            <IconifyIcon icon="lucide:list-checks" class="size-4 text-[#0071E3]" />
            <span>让「{{ activePresetObj.title }}」更成熟 · 建议补充这些资料</span>
          </span>
          <span class="text-[11.5px] text-[#636366]">
            已上传 {{ knowledgeFileCount }} 份文件
          </span>
        </div>

        <!-- 30 秒官网一键建库 -->
        <div class="st-site-bar">
          <IconifyIcon icon="lucide:globe" class="size-4 shrink-0 text-[#0071E3]" />
          <Input
            v-model:value="websiteUrl"
            :bordered="false"
            size="small"
            class="min-w-[160px] flex-1 !px-1 text-[12.5px]"
            placeholder="贴入公司官网 / 独立站链接（如 https://yourfactory.com），30 秒自动建库"
            :disabled="bootstrappingSite"
            @press-enter="runWebsiteBootstrap"
          />
          <button
            type="button"
            class="st-mini-btn shrink-0"
            :disabled="bootstrappingSite || !websiteUrl.trim()"
            @click="runWebsiteBootstrap"
          >
            <IconifyIcon
              :icon="bootstrappingSite ? 'lucide:loader-2' : 'lucide:sparkles'"
              class="size-3.5"
              :class="{ 'animate-spin': bootstrappingSite }"
            />
            <span>{{ bootstrappingSite ? '抓取提炼中…' : '官网一键建库' }}</span>
          </button>
        </div>
        <div class="st-feed-list">
          <div
            v-for="item in activePresetObj.feedChecklist"
            :key="item.key"
            class="st-feed-row"
          >
            <div class="min-w-0 flex-1">
              <div class="text-[12.5px] font-semibold text-[#1D1D1F]">
                {{ item.label }}
              </div>
              <div class="text-[11.5px] text-[#636366]">{{ item.hint }}</div>
            </div>
            <button
              v-if="item.action === 'knowledge'"
              type="button"
              class="st-mini-btn st-mini-btn--ghost shrink-0"
              @click="router.replace({ query: { tab: 'knowledge' } })"
            >
              去上传 ›
            </button>
            <button
              v-else
              type="button"
              class="st-mini-btn shrink-0"
              :disabled="insertingTemplateKey === item.key"
              @click="insertFeedTemplate(item)"
            >
              {{ insertingTemplateKey === item.key ? '写入中…' : '一键填模板' }}
            </button>
          </div>
        </div>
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
