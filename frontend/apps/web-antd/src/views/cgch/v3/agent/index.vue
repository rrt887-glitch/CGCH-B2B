<script lang="ts" setup>
/**
 * AI 助手（Apple Intelligence 三栏训练工作台）：
 * 左侧毛玻璃步骤轨（身份头卡 + 弹簧滑块 + 步骤图标），中间透明画布承载配置白卡，
 * 右侧常驻实时对话模拟器（窄屏自动切换为悬浮「模拟测试」抽屉）。
 */
import type { ChannelAiApi } from '#/api/channel/ai';

import { computed, defineAsyncComponent, markRaw, onMounted, reactive, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';

import { useAccess } from '@vben/access';
import { IconifyIcon } from '@vben/icons';
import { useUserStore } from '@vben/stores';

import { AutoComplete, Button, Drawer, Input, InputPassword, message, Modal, Select, Tooltip } from 'ant-design-vue';

import { getAgentSettings } from '#/api/channel/agent';
import {
  getAiConfig,
  revealAiApiKey,
  saveAiConfig,
  testAiConfig,
} from '#/api/channel/ai';
import { ApSkeleton } from '#/components/apple';
import AiHealthBanner, {
  refreshTenantAiHealth,
  useTenantAiStatus,
} from '#/components/apple/AiHealthBanner.vue';
import { useSlidingIndicator } from '#/utils/motion';

import TestChat from './test-chat.vue';
import {
  openModelConfigSignal,
  refreshAgentReadiness,
  sharedAgentName,
  sharedReadiness,
  useAgentSettings,
} from './use-settings';

defineOptions({ name: 'CgchV3Agent' });

const route = useRoute();
const router = useRouter();
const userStore = useUserStore();
const { hasAccessByCodes } = useAccess();
const { aiHealth } = useTenantAiStatus();
/** 仅租户管理员 / 平台超级管理员可配置公司大模型、背调模型与企业知识库；普通成员自动共用管理员配置的 AI */
const isAiAdmin = computed(() =>
  (userStore.userRoles ?? []).some((r) => r === 'tenant_admin' || r === 'super_admin'),
);
/** 是否有权使用个人 AI 长期记忆与模拟测试（如纯运营角色未开通 AI 权限时避免 403） */
const canUsePersonalAi = computed(
  () =>
    isAiAdmin.value ||
    hasAccessByCodes([
      'channel:wa-message:send',
      'channel:mail-message:send',
      'channel:ai:knowledge',
      'channel:ai:draft',
    ]),
);
const canTestAiReply = computed(
  () => isAiAdmin.value || hasAccessByCodes(['channel:ai:draft']),
);
const mobileTestOpen = ref(false);

const lazy = (loader: () => Promise<any>) =>
  markRaw(
    defineAsyncComponent({
      loader,
      loadingComponent: ApSkeleton,
      delay: 140,
    }),
  );

const CORE_STEPS = [
  {
    key: 'setup',
    label: '确认身份与授权',
    sub: '外贸工厂业务员 · 接入引擎',
    icon: 'lucide:sparkles',
    view: lazy(() => import('./setup.vue')),
  },
  {
    key: 'knowledge',
    label: '喂企业资料',
    sub: '官网一键建库或传目录',
    icon: 'lucide:book-open',
    view: lazy(() => import('./knowledge.vue')),
  },
  {
    key: 'safety',
    label: '设底线并上岗',
    sub: '转人工红线与上岗开关',
    icon: 'lucide:shield-check',
    view: lazy(() => import('./safety.vue')),
  },
];

const POST_LAUNCH_STEPS = [
  {
    key: 'memory',
    label: '调教与记忆',
    sub: '对话纠偏、越用越懂你',
    icon: 'lucide:brain',
    view: lazy(() => import('./memory.vue')),
  },
  {
    key: 'advanced',
    label: '高级设置',
    sub: '详细技能 / 话术 / 工作时间',
    icon: 'lucide:sliders-horizontal',
    view: lazy(() => import('./advanced.vue')),
  },
];

const ALL_STEPS = [...CORE_STEPS, ...POST_LAUNCH_STEPS];

const SUGGESTIONS: Record<string, string[]> = {
  knowledge: [
    'Do you have certificates for the products?',
    'Could you send me a product catalog first?',
    'Which countries do you mainly export to?',
  ],
  setup: [
    'Hi, I am interested in your products. What is your MOQ?',
    'Can you send me the latest catalog PDF?',
    'We need OEM packaging with our logo.',
  ],
  safety: [
    'I want to talk to a real person.',
    'Please send me a sample.',
    'I am very disappointed with the last order.',
  ],
  memory: [
    'Can you give me a 20% discount for 50 pcs?',
    'Can you ship within 5 days to Germany?',
    'What payment terms do you accept?',
  ],
  advanced: [
    'Hi, can you share the price list for 500 pcs?',
    'What is your lead time for custom orders?',
    'Can we discuss payment terms?',
  ],
};

function resolveTabKey(raw?: unknown) {
  const k = String(raw || '');
  if (k === 'persona') return 'setup';
  if (k === 'handoff') return 'safety';
  if (k === 'skills' || k === 'scripts') return 'advanced';
  return ALL_STEPS.some((s) => s.key === k) ? k : 'setup';
}

const step = computed(() => {
  if (!isAiAdmin.value) {
    return POST_LAUNCH_STEPS.find((s) => s.key === 'memory') ?? POST_LAUNCH_STEPS[0]!;
  }
  return ALL_STEPS.find((s) => s.key === resolveTabKey(route.query.tab)) ?? CORE_STEPS[0]!;
});
const activeStepKey = computed(() => step.value.key);
const stepsRef = ref<HTMLElement>();
const { style: indicatorStyle } = useSlidingIndicator(
  stepsRef,
  activeStepKey,
  '.on',
);

const knowledgeCount = computed(() => sharedReadiness.knowledgeCount);
const isLive = computed(
  () => sharedReadiness.waMode !== 'off' || sharedReadiness.mailMode !== 'off',
);
const readyCount = computed(
  () =>
    (hasModelKey.value && Boolean(currentModel.value) ? 1 : 0) +
    (knowledgeCount.value > 0 ? 1 : 0) +
    (sharedAgentName.value.trim() ? 1 : 0),
);
function isStepDone(key: string) {
  if (key === 'setup')
    return hasModelKey.value && Boolean(currentModel.value) && Boolean(sharedAgentName.value.trim());
  if (key === 'knowledge') return knowledgeCount.value > 0;
  if (key === 'safety') return readyCount.value === 3 && isLive.value;
  return false;
}

const PROVIDERS = [
  {
    label: 'DeepSeek',
    base: 'https://api.deepseek.com/v1',
    model: 'deepseek-chat',
    deep: 'deepseek-reasoner',
    embed: '',
    models: [
      { value: 'deepseek-chat', label: 'deepseek-chat（推荐 · DeepSeek-V3 极速高性价比）' },
    ],
    deepModels: [
      { value: 'deepseek-reasoner', label: 'deepseek-reasoner（推荐 · DeepSeek-R1 深度推理）' },
      { value: '', label: '留空（复用极速主模型）' },
    ],
    embedModels: [{ value: '', label: '留空（DeepSeek 暂不提供向量模型）' }],
  },
  {
    label: '通义千问（兼容模式）',
    base: 'https://dashscope.aliyuncs.com/compatible-mode/v1',
    model: 'qwen-plus',
    deep: 'qwen-max',
    embed: 'text-embedding-v3',
    models: [
      { value: 'qwen-plus', label: 'qwen-plus（推荐 · 均衡高性价比）' },
      { value: 'qwen-turbo', label: 'qwen-turbo（极致低价 · 秒级响应）' },
      { value: 'qwen-max', label: 'qwen-max（旗舰通用）' },
    ],
    deepModels: [
      { value: 'qwen-max', label: 'qwen-max（推荐 · 复杂分析与背调）' },
      { value: 'qwq-plus', label: 'qwq-plus（深度推理）' },
      { value: '', label: '留空（复用极速主模型）' },
    ],
    embedModels: [
      { value: 'text-embedding-v3', label: 'text-embedding-v3（推荐 · 知识库检索）' },
      { value: 'text-embedding-v2', label: 'text-embedding-v2' },
    ],
  },
  {
    label: '硅基流动（SiliconFlow）',
    base: 'https://api.siliconflow.cn/v1',
    model: 'deepseek-ai/DeepSeek-V3',
    deep: 'deepseek-ai/DeepSeek-R1',
    embed: 'BAAI/bge-m3',
    models: [
      { value: 'deepseek-ai/DeepSeek-V3', label: 'DeepSeek-V3（推荐 · 极速主模型）' },
      { value: 'Qwen/Qwen2.5-72B-Instruct', label: 'Qwen2.5-72B-Instruct（多语种强）' },
    ],
    deepModels: [
      { value: 'deepseek-ai/DeepSeek-R1', label: 'DeepSeek-R1（推荐 · 深度思考）' },
      { value: '', label: '留空（复用极速主模型）' },
    ],
    embedModels: [
      { value: 'BAAI/bge-m3', label: 'BAAI/bge-m3（推荐 · 多语言向量）' },
      { value: 'BAAI/bge-large-zh-v1.5', label: 'BAAI/bge-large-zh-v1.5' },
    ],
  },
  {
    label: '豆包 / 火山方舟',
    base: 'https://ark.cn-beijing.volces.com/api/v3',
    model: 'doubao-1-5-pro-32k-250115',
    deep: 'deepseek-r1-250120',
    embed: '',
    models: [
      { value: 'doubao-1-5-pro-32k-250115', label: 'doubao-1-5-pro-32k（推荐 · 通用旗舰）' },
      { value: 'doubao-1-5-lite-32k-250115', label: 'doubao-1-5-lite-32k（极速低价）' },
    ],
    deepModels: [
      { value: 'deepseek-r1-250120', label: 'deepseek-r1（火山托管深度思考）' },
      { value: '', label: '留空（复用极速主模型）' },
    ],
    embedModels: [{ value: '', label: '留空（或填入接入点 ID）' }],
  },
  {
    label: '智谱 GLM',
    base: 'https://open.bigmodel.cn/api/paas/v4',
    model: 'glm-4-flash',
    deep: 'glm-4-plus',
    embed: 'embedding-3',
    models: [
      { value: 'glm-4-flash', label: 'glm-4-flash（推荐 · 极速免费/低价）' },
      { value: 'glm-4-air', label: 'glm-4-air（高性价比）' },
      { value: 'glm-4-plus', label: 'glm-4-plus（旗舰）' },
    ],
    deepModels: [
      { value: 'glm-4-plus', label: 'glm-4-plus（推荐 · 深度分析）' },
      { value: 'glm-z1-plus', label: 'glm-z1-plus（推理模型）' },
      { value: '', label: '留空（复用极速主模型）' },
    ],
    embedModels: [
      { value: 'embedding-3', label: 'embedding-3（推荐 · 知识库检索）' },
      { value: 'embedding-2', label: 'embedding-2' },
    ],
  },
  {
    label: 'Kimi（月之暗面）',
    base: 'https://api.moonshot.cn/v1',
    model: 'moonshot-v1-8k',
    deep: 'moonshot-v1-32k',
    embed: '',
    models: [
      { value: 'moonshot-v1-8k', label: 'moonshot-v1-8k（推荐 · 日常对话）' },
      { value: 'moonshot-v1-32k', label: 'moonshot-v1-32k（长上下文）' },
    ],
    deepModels: [
      { value: 'moonshot-v1-32k', label: 'moonshot-v1-32k（长文分析）' },
      { value: 'moonshot-v1-128k', label: 'moonshot-v1-128k（超长文档）' },
      { value: '', label: '留空（复用极速主模型）' },
    ],
    embedModels: [{ value: '', label: '留空（Kimi 暂不提供向量模型）' }],
  },
  {
    label: 'OpenAI',
    base: 'https://api.openai.com/v1',
    model: 'gpt-4o-mini',
    deep: 'gpt-4o',
    embed: 'text-embedding-3-small',
    models: [
      { value: 'gpt-4o-mini', label: 'gpt-4o-mini（推荐 · 极速高性价比）' },
      { value: 'gpt-4.1-mini', label: 'gpt-4.1-mini（新一代轻量）' },
      { value: 'gpt-4o', label: 'gpt-4o（旗舰）' },
    ],
    deepModels: [
      { value: 'gpt-4o', label: 'gpt-4o（推荐 · 综合深度）' },
      { value: 'o3-mini', label: 'o3-mini（深度推理）' },
      { value: '', label: '留空（复用极速主模型）' },
    ],
    embedModels: [
      { value: 'text-embedding-3-small', label: 'text-embedding-3-small（推荐）' },
      { value: 'text-embedding-3-large', label: 'text-embedding-3-large（高精度）' },
    ],
  },
  {
    label: 'OpenRouter',
    base: 'https://openrouter.ai/api/v1',
    model: 'openai/gpt-4o-mini',
    deep: 'openai/gpt-4o',
    embed: '',
    models: [
      { value: 'openai/gpt-4o-mini', label: 'openai/gpt-4o-mini（推荐）' },
      { value: 'deepseek/deepseek-chat', label: 'deepseek/deepseek-chat' },
      { value: 'anthropic/claude-3.5-haiku', label: 'anthropic/claude-3.5-haiku' },
    ],
    deepModels: [
      { value: 'openai/gpt-4o', label: 'openai/gpt-4o（推荐）' },
      { value: 'deepseek/deepseek-r1', label: 'deepseek/deepseek-r1' },
      { value: 'anthropic/claude-3.7-sonnet', label: 'anthropic/claude-3.7-sonnet' },
      { value: '', label: '留空（复用极速主模型）' },
    ],
    embedModels: [{ value: '', label: '留空（OpenRouter 暂不提供向量模型）' }],
  },
];
const CUSTOM_PROVIDER_LABEL = '自定义 OpenAI 兼容服务';

const activeProviderSpec = computed(() =>
  PROVIDERS.find((p) => p.label === matchedProvider.value),
);
const mainModelOptions = computed(
  () => activeProviderSpec.value?.models ?? PROVIDERS.flatMap((p) => p.models),
);
const deepModelOptions = computed(
  () => activeProviderSpec.value?.deepModels ?? [],
);
const embedModelOptions = computed(
  () => activeProviderSpec.value?.embedModels ?? [],
);

const webSearchForm = reactive({
  baseUrl: 'https://api.tavily.com',
  apiKey: '',
  apiKeyMasked: '',
  hasKey: false,
});
const tavilyGuideOpen = ref(false);

const currentModel = ref('');
const currentDeepModel = ref('');
const hasModelKey = ref(false);
const modelDrawerOpen = ref(false);
const modelForm = reactive<ChannelAiApi.Config>({});
const editingKey = ref(false);
const keyRevealed = ref(false);
const revealedPlainKey = ref('');
const revealingKey = ref(false);
const savingModel = ref(false);
const testingModel = ref(false);

const normalizeBase = (u?: string) => (u || '').trim().replace(/\/+$/, '').toLowerCase();

const matchedProvider = computed(() => {
  const cur = normalizeBase(modelForm.llmBaseUrl);
  if (!cur) return undefined;
  const hit = PROVIDERS.find((p) => normalizeBase(p.base) === cur);
  if (hit) return hit.label;
  if (cur.includes('deepseek.com')) return 'DeepSeek';
  if (cur.includes('dashscope.aliyuncs.com')) return '通义千问（兼容模式）';
  if (cur.includes('siliconflow')) return '硅基流动（SiliconFlow）';
  if (cur.includes('volces.com')) return '豆包 / 火山方舟';
  if (cur.includes('bigmodel.cn')) return '智谱 GLM';
  if (cur.includes('moonshot.cn')) return 'Kimi（月之暗面）';
  if (cur.includes('openai.com')) return 'OpenAI';
  if (cur.includes('openrouter.ai')) return 'OpenRouter';
  return CUSTOM_PROVIDER_LABEL;
});

const providerSelectOptions = computed(() => [
  ...PROVIDERS.map((p) => ({ value: p.label, label: `${p.label}（${p.model}）` })),
  { value: CUSTOM_PROVIDER_LABEL, label: CUSTOM_PROVIDER_LABEL },
]);

const savedKeyDisplay = computed(() => {
  if (keyRevealed.value && revealedPlainKey.value) return revealedPlainKey.value;
  if (modelForm.llmApiKeyMasked) return modelForm.llmApiKeyMasked;
  return 'sk-••••••••••••••••（已安全保存有效密钥）';
});

async function loadModelConfig() {
  try {
    const [cfg, agentSet] = await Promise.all([
      getAiConfig(),
      getAgentSettings().catch(() => undefined),
    ]);
    Object.assign(modelForm, cfg, { llmApiKey: '' });
    currentModel.value = cfg.llmModel || '';
    currentDeepModel.value = cfg.deepModel || '';
    hasModelKey.value = Boolean(cfg.hasApiKey);
    editingKey.value = !cfg.hasApiKey;
    keyRevealed.value = false;
    revealedPlainKey.value = '';
    const rawSearchBase = cfg.searchBaseUrl || agentSet?.webSearch?.baseUrl || 'https://api.tavily.com';
    webSearchForm.baseUrl = rawSearchBase.trim().replace(/\/+$/, '').replace(/\/search$/i, '') || 'https://api.tavily.com';
    webSearchForm.hasKey = Boolean(cfg.hasSearchKey ?? agentSet?.webSearch?.hasKey);
    webSearchForm.apiKeyMasked = cfg.searchApiKeyMasked || '';
    webSearchForm.apiKey = '';
  } catch {
    // 忽略无配置权限时的静默降级
  }
}

function openModelDrawer() {
  if (!isAiAdmin.value) return;
  loadModelConfig();
  modelDrawerOpen.value = true;
}

function useProvider(label: string) {
  if (label === CUSTOM_PROVIDER_LABEL) return;
  const p = PROVIDERS.find((x) => x.label === label);
  if (p) {
    modelForm.llmBaseUrl = p.base;
    modelForm.llmModel = p.model;
    modelForm.deepModel = p.deep;
    modelForm.embeddingModel = p.embed;
  }
}

async function toggleRevealKey() {
  if (keyRevealed.value) {
    keyRevealed.value = false;
    return;
  }
  if (revealedPlainKey.value) {
    keyRevealed.value = true;
    return;
  }
  revealingKey.value = true;
  try {
    const plain = await revealAiApiKey();
    if (plain) {
      revealedPlainKey.value = plain;
      keyRevealed.value = true;
    }
  } catch {
    message.info('已保存有效密钥，可点「测试连接」验证连通性或点「更换」重新填写');
  } finally {
    revealingKey.value = false;
  }
}

async function copySavedKey() {
  let plain = revealedPlainKey.value;
  if (!plain) {
    try {
      plain = await revealAiApiKey();
      if (plain) revealedPlainKey.value = plain;
    } catch {
      plain = '';
    }
  }
  if (!plain) {
    message.warning('当前可点「更换」重新填写密钥');
    return;
  }
  await navigator.clipboard.writeText(plain);
  message.success('API Key 已复制到剪贴板');
}

async function handleTestModel() {
  testingModel.value = true;
  try {
    const payload = { ...modelForm };
    if (!editingKey.value) payload.llmApiKey = '';
    const ans = await testAiConfig(payload);
    message.success(`连接正常，模型（${modelForm.llmModel || '默认'}）回复：${ans}`);
    refreshTenantAiHealth(true);
  } finally {
    testingModel.value = false;
  }
}

async function handleSaveModel() {
  savingModel.value = true;
  try {
    const latest = await getAiConfig().catch(() => ({}) as ChannelAiApi.Config);
    const payload: ChannelAiApi.Config = {
      ...latest,
      ...modelForm,
      waMode: latest.waMode ?? modelForm.waMode,
      mailMode: latest.mailMode ?? modelForm.mailMode,
    };
    if (!editingKey.value) payload.llmApiKey = '';
    const trimmedSearchKey = webSearchForm.apiKey.trim();
    if (trimmedSearchKey || webSearchForm.hasKey) {
      payload.searchBaseUrl =
        webSearchForm.baseUrl.trim().replace(/\/+$/, '').replace(/\/search$/i, '') ||
        'https://api.tavily.com';
    }
    if (trimmedSearchKey) {
      payload.searchApiKey = trimmedSearchKey;
    } else {
      delete payload.searchApiKey;
    }
    await saveAiConfig(payload);
    message.success('大模型与联网搜索配置已保存并立即生效');
    await Promise.all([
      loadModelConfig(),
      refreshAgentReadiness(),
      useAgentSettings().load(true).catch(() => undefined),
    ]);
    refreshTenantAiHealth(true);
    modelDrawerOpen.value = false;
  } finally {
    savingModel.value = false;
  }
}

onMounted(async () => {
  if (!isAiAdmin.value) {
    await refreshTenantAiHealth(true);
    return;
  }
  await Promise.all([loadModelConfig(), refreshAgentReadiness()]);
  if (route.query.openModel === '1') {
    modelDrawerOpen.value = true;
  }
});

watch(openModelConfigSignal, () => {
  if (isAiAdmin.value) openModelDrawer();
});

watch(
  () => route.query.openModel,
  (v) => {
    if (v === '1' && isAiAdmin.value) openModelDrawer();
  },
);

function goStep(key: string) {
  if (key !== step.value.key) router.replace({ query: { tab: key } });
}
</script>

<template>
  <div class="agent">
    <!-- 左侧训练步骤轨 -->
    <aside class="agent__rail">
      <div class="agent__brand">
        <span class="agent__orb">
          <IconifyIcon icon="lucide:sparkles" class="size-4" />
        </span>
        <div class="min-w-0">
          <div class="agent__brand-name" :title="sharedAgentName">
            {{ sharedAgentName }}
          </div>
          <div class="agent__brand-sub">
            {{ isAiAdmin ? 'AI 数字员工 · 3 步配置上岗' : 'AI 数字员工 · 我的专属调教' }}
          </div>
        </div>
      </div>

      <div v-if="isAiAdmin" ref="stepsRef" class="agent__steps">
        <div
          class="agent__indicator"
          :style="indicatorStyle"
          aria-hidden="true"
        ></div>
        <div class="agent__group">上岗必配 · 3 步</div>
        <button
          v-for="(s, i) in CORE_STEPS"
          :key="s.key"
          type="button"
          class="agent__step"
          :class="{ on: s.key === step.key }"
          @click="goStep(s.key)"
        >
          <span
            class="agent__num"
            :class="{
              '!bg-[#EAF9EE] !text-[#1E7E34]': isStepDone(s.key) && s.key !== step.key,
            }"
          >
            <IconifyIcon
              v-if="isStepDone(s.key)"
              icon="lucide:check"
              class="size-3.5"
            />
            <template v-else>{{ i + 1 }}</template>
          </span>
          <span class="agent__step-text">
            <b>{{ s.label }}</b>
            <small>{{ s.sub }}</small>
          </span>
          <IconifyIcon :icon="s.icon" class="agent__step-icon" />
        </button>

        <div class="agent__group mt-3">上岗后调优</div>
        <button
          v-for="s in POST_LAUNCH_STEPS"
          :key="s.key"
          type="button"
          class="agent__step"
          :class="{ on: step.key === s.key }"
          @click="goStep(s.key)"
        >
          <span class="agent__num">
            <IconifyIcon :icon="s.icon" class="size-3.5" />
          </span>
          <span class="agent__step-text">
            <b>{{ s.label }}</b>
            <small>{{ s.sub }}</small>
          </span>
        </button>
      </div>

      <!-- 成员精简步骤轨：仅保留个人调教与记忆 -->
      <div v-else class="agent__steps">
        <div class="agent__group">个人专属</div>
        <button type="button" class="agent__step on">
          <span class="agent__num">
            <IconifyIcon icon="lucide:brain" class="size-3.5" />
          </span>
          <span class="agent__step-text">
            <b>调教与记忆</b>
            <small>只对我负责的会话生效</small>
          </span>
        </button>
      </div>

      <div class="agent__rail-foot">
        <button
          v-if="isAiAdmin"
          type="button"
          class="mb-2 flex w-full cursor-pointer items-center justify-between gap-2 rounded-xl border border-solid border-black/[0.07] bg-white/80 px-3 py-2 text-left text-[12px] transition hover:border-[#0071E3]/40 hover:bg-white"
          title="查看或更换 AI 模型设置"
          @click="openModelDrawer"
        >
          <span class="min-w-0 truncate">
            <span
              class="mr-1.5 inline-block size-1.5 rounded-full align-middle"
              :class="hasModelKey && currentModel ? 'bg-[#34C759]' : 'bg-[#FF9500]'"
            ></span>
            <span class="font-medium text-[#1D1D1F]">
              {{
                hasModelKey && currentModel
                  ? `${currentModel}${currentDeepModel ? ' + 深度档' : ''}`
                  : '未接入大模型'
              }}
            </span>
          </span>
          <span class="shrink-0 text-[11px] font-medium text-[#0071E3]">引擎 ›</span>
        </button>
        <div
          v-else
          class="mb-2 flex w-full items-center justify-between gap-2 rounded-xl border border-solid border-black/[0.06] bg-white/75 px-3 py-2 text-[12px]"
        >
          <span class="min-w-0 truncate">
            <span
              class="mr-1.5 inline-block size-1.5 rounded-full align-middle"
              :class="aiHealth.configured ? 'bg-[#34C759]' : 'bg-[#FF9500]'"
            ></span>
            <span class="font-medium text-[#1D1D1F]">
              {{ aiHealth.configured ? (aiHealth.model || '公司 AI 已就绪') : '待管理员接入' }}
            </span>
          </span>
          <span class="shrink-0 text-[11px] text-[#636366]">全员共用</span>
        </div>
      </div>
    </aside>

    <!-- 中间配置主区 -->
    <section class="agent__main">
      <div class="mx-auto max-w-[860px]">
        <AiHealthBanner inline-config @open-config="openModelDrawer" />

        <!-- 成员只读状态条：展示公司统一 AI 引擎接入状态 -->
        <div v-if="!isAiAdmin" class="agent__ready-bar">
          <div class="flex flex-wrap items-center gap-2">
            <span
              class="inline-flex items-center gap-1.5 text-[12px] font-semibold"
              :class="aiHealth.configured ? 'text-[#1E7E34]' : 'text-[#B45309]'"
            >
              <span
                class="inline-block size-2 rounded-full"
                :class="aiHealth.configured ? 'bg-[#34C759]' : 'bg-[#FF9500]'"
              ></span>
              <span>
                {{
                  aiHealth.configured
                    ? `已共用公司 AI 引擎（${aiHealth.model || '已就绪'}${aiHealth.deepModel ? ` · 背调 ${aiHealth.deepModel}` : ''}）`
                    : '公司 AI 引擎尚未配置'
                }}
              </span>
            </span>
            <span class="text-[11.5px] text-[#636366]">
              {{
                aiHealth.configured
                  ? '由管理员统一配置，下方调教内容仅对你自己生效'
                  : '请联系公司管理员在「AI 助手」完成模型接入'
              }}
            </span>
          </div>
        </div>

        <!-- 顶部 AI 上岗状态条（管理员可见）：已正式上岗后自动收起为一行极简运行状态 -->
        <div v-else-if="readyCount === 3 && isLive" class="agent__ready-bar">
          <div class="flex flex-wrap items-center gap-2">
            <span class="inline-flex items-center gap-1.5 text-[12px] font-semibold text-[#1E7E34]">
              <span class="inline-block size-2 rounded-full bg-[#34C759]"></span>
              <span>AI 已正式上岗运行中</span>
            </span>
            <button
              type="button"
              class="cursor-pointer rounded-md border-0 bg-transparent px-1.5 py-0.5 text-[11.5px] text-[#636366] transition hover:bg-black/[0.04] hover:text-[#0071E3]"
              title="点击前往第 3 步统一管理接待开关"
              @click="goStep('safety')"
            >
              WhatsApp / 社媒：{{
                sharedReadiness.waMode === 'auto'
                  ? '自动回复'
                  : sharedReadiness.waMode === 'draft'
                    ? '只起草'
                    : '已关闭'
              }}
              · 外贸邮件：{{
                sharedReadiness.mailMode === 'auto'
                  ? '自动回复'
                  : sharedReadiness.mailMode === 'draft'
                    ? '只起草'
                    : '已关闭'
              }}
              · 调整 ›
            </button>
          </div>
          <button
            type="button"
            class="agent__go-live"
            @click="router.push('/v3/conversation')"
          >
            <span>去会话查看接待 ›</span>
          </button>
        </div>

        <div v-else class="agent__ready-bar">
          <div class="flex flex-wrap items-center gap-2">
            <span class="text-[12px] font-bold text-[#1D1D1F] tabular-nums">
              上岗必检 {{ readyCount }}/3
            </span>
            <button
              type="button"
              class="agent__ready-chip"
              :class="{ ok: hasModelKey && currentModel }"
              @click="openModelDrawer"
            >
              <IconifyIcon
                :icon="hasModelKey && currentModel ? 'lucide:check-circle-2' : 'lucide:circle-alert'"
                class="size-3.5"
              />
              <span>{{ hasModelKey && currentModel ? '引擎已连接' : '待配大模型' }}</span>
            </button>
            <button
              type="button"
              class="agent__ready-chip"
              :class="{ ok: knowledgeCount > 0 }"
              @click="goStep('knowledge')"
            >
              <IconifyIcon
                :icon="knowledgeCount > 0 ? 'lucide:check-circle-2' : 'lucide:circle'"
                class="size-3.5"
              />
              <span>{{ knowledgeCount > 0 ? `已喂 ${knowledgeCount} 份资料` : '待喂企业资料' }}</span>
            </button>
            <button
              type="button"
              class="agent__ready-chip ok"
              @click="goStep('setup')"
            >
              <IconifyIcon icon="lucide:check-circle-2" class="size-3.5" />
              <span class="max-w-[120px] truncate">{{ sharedAgentName }}</span>
            </button>
          </div>
          <button
            type="button"
            class="agent__go-live"
            @click="goStep(readyCount === 3 ? 'safety' : !hasModelKey || !currentModel ? 'setup' : 'knowledge')"
          >
            <span>{{ readyCount === 3 ? '去第 3 步开启上岗 ›' : '去补齐必检项 ›' }}</span>
          </button>
        </div>
      </div>
      <div class="agent__view">
        <div
          v-if="!canUsePersonalAi"
          class="flex h-full min-h-[260px] flex-col items-center justify-center gap-2 rounded-2xl border border-black/[0.06] bg-white/80 p-8 text-center"
        >
          <IconifyIcon icon="lucide:lock" class="size-7 text-[#86868B]" />
          <div class="text-[14px] font-semibold text-[#1D1D1F]">
            当前角色暂未开启 AI 助手权限
          </div>
          <p class="m-0 max-w-sm text-[12.5px] text-[#6E6E73]">
            如需使用个人 AI 调教或对话模拟，请联系公司管理员在「设置 → 成员与角色」中开启对应权限。
          </p>
        </div>
        <Transition v-else name="agent-stage" mode="out-in">
          <KeepAlive :max="5">
            <component :is="step.view" :key="step.key" />
          </KeepAlive>
        </Transition>
      </div>

      <!-- 窄屏悬浮模拟测试按钮 -->
      <button
        v-if="canTestAiReply"
        type="button"
        class="agent__fab"
        @click="mobileTestOpen = true"
      >
        <IconifyIcon icon="lucide:sparkles" class="size-4" />
        <span>模拟测试</span>
      </button>
    </section>

    <!-- 右侧实时对话模拟器 -->
    <aside v-if="canTestAiReply" class="agent__test">
      <TestChat
        :suggestions="SUGGESTIONS[step.key] ?? SUGGESTIONS.knowledge!"
      />
    </aside>

    <Drawer
      v-if="canTestAiReply"
      v-model:open="mobileTestOpen"
      title="实时对话效果预览"
      width="360"
      :body-style="{ padding: 0, height: '100%' }"
    >
      <TestChat
        v-if="mobileTestOpen"
        :suggestions="SUGGESTIONS[step.key] ?? SUGGESTIONS.knowledge!"
      />
    </Drawer>

    <!-- 大模型引擎配置抽屉 -->
    <Drawer
      v-model:open="modelDrawerOpen"
      title="大模型引擎配置"
      width="440"
    >
      <div class="flex flex-col gap-4 text-[13px]">
        <div class="rounded-xl bg-[#F5F5F7] p-3 text-[12px] leading-relaxed text-[#515154]">
          只需填写 <b>1 个服务商 API Key</b>：日常翻译、初筛与输入框润色走<b>极速主模型</b>；官网深度背调、议价策略与经营诊断自动调用<b>深度思考模型</b>，响应更快且大幅节省调用成本。
        </div>

        <div>
          <div class="mb-1.5 font-medium text-[#1D1D1F]">服务商快速识别 / 一键填充</div>
          <Select
            class="w-full"
            :value="matchedProvider"
            placeholder="选择服务商自动填充地址与推荐模型"
            :options="providerSelectOptions"
            @change="(v: any) => useProvider(String(v))"
          />
        </div>

        <div>
          <div class="mb-1.5 font-medium text-[#1D1D1F]">接口地址（OpenAI 兼容）</div>
          <Input v-model:value="modelForm.llmBaseUrl" placeholder="https://api.deepseek.com/v1" />
        </div>

        <div>
          <div class="mb-1.5 font-medium text-[#1D1D1F]">
            {{ modelForm.hasApiKey && !editingKey ? 'API Key（已安全保存）' : 'API Key' }}
          </div>
          <div
            v-if="modelForm.hasApiKey && !editingKey"
            class="flex h-9 items-center justify-between gap-2 rounded-xl border border-solid border-black/[0.08] bg-[#F5F5F7] px-3"
          >
            <span class="min-w-0 flex-1 truncate font-mono text-[12.5px] text-[#1D1D1F]">
              {{ savedKeyDisplay }}
            </span>
            <div class="flex shrink-0 items-center gap-2">
              <Tooltip :title="keyRevealed ? '隐藏密钥' : '查看已保存密钥'">
                <button
                  type="button"
                  class="inline-flex cursor-pointer items-center border-0 bg-transparent p-0.5 text-[#6E6E73] hover:text-[#0071E3]"
                  :disabled="revealingKey"
                  @click="toggleRevealKey"
                >
                  <IconifyIcon :icon="keyRevealed ? 'lucide:eye-off' : 'lucide:eye'" class="size-4" />
                </button>
              </Tooltip>
              <Tooltip title="复制密钥">
                <button
                  type="button"
                  class="inline-flex cursor-pointer items-center border-0 bg-transparent p-0.5 text-[#6E6E73] hover:text-[#0071E3]"
                  @click="copySavedKey"
                >
                  <IconifyIcon icon="lucide:copy" class="size-4" />
                </button>
              </Tooltip>
              <button
                type="button"
                class="cursor-pointer border-0 bg-transparent p-0 text-xs font-medium text-[#0071E3] hover:underline"
                @click="editingKey = true; modelForm.llmApiKey = ''"
              >
                更换
              </button>
            </div>
          </div>
          <div v-else class="flex items-center gap-2">
            <InputPassword
              v-model:value="modelForm.llmApiKey"
              class="flex-1"
              placeholder="粘贴服务商 API Key（如 sk-...）"
              autocomplete="new-password"
            />
            <button
              v-if="modelForm.hasApiKey"
              type="button"
              class="shrink-0 cursor-pointer border-0 bg-transparent px-1 text-xs text-[#6E6E73] hover:text-[#1D1D1F]"
              @click="editingKey = false; modelForm.llmApiKey = ''"
            >
              取消
            </button>
          </div>
        </div>

        <div class="grid grid-cols-2 gap-3">
          <div>
            <div class="mb-1.5 flex items-center gap-1.5 font-medium text-[#1D1D1F]">
              <IconifyIcon icon="lucide:zap" class="size-3.5 text-[#0071E3]" />
              <span>极速主模型</span>
            </div>
            <AutoComplete
              v-model:value="modelForm.llmModel"
              class="w-full"
              :options="mainModelOptions"
              placeholder="下拉选择或手输模型名"
            />
            <div class="mt-1 text-[11.5px] text-[#636366]">秒级翻译、初筛与帮写润色</div>
          </div>
          <div>
            <div class="mb-1.5 flex items-center gap-1.5 font-medium text-[#1D1D1F]">
              <IconifyIcon icon="lucide:brain" class="size-3.5 text-[#5856D6]" />
              <span>深度思考模型（可选）</span>
            </div>
            <AutoComplete
              v-model:value="modelForm.deepModel"
              class="w-full"
              :options="deepModelOptions"
              placeholder="下拉选择，留空复用主模型"
            />
            <div class="mt-1 text-[11.5px] text-[#636366]">留空则默认复用极速主模型</div>
          </div>
        </div>

        <div>
          <div class="mb-1.5 font-medium text-[#1D1D1F]">知识库增强检索模型（可留空）</div>
          <AutoComplete
            v-model:value="modelForm.embeddingModel"
            class="w-full"
            :options="embedModelOptions"
            placeholder="下拉选择或留空"
          />
        </div>

        <div class="rounded-xl border border-solid border-black/[0.07] bg-[#F5F5F7] p-3">
          <div class="mb-2 flex items-center justify-between gap-2">
            <span class="inline-flex items-center gap-1.5 text-[12.5px] font-semibold text-[#1D1D1F]">
              <IconifyIcon icon="lucide:globe" class="size-3.5 text-[#0071E3]" />
              <span>联网搜索密钥（深度背调全网反查必填）</span>
            </span>
            <div class="flex shrink-0 items-center gap-2">
              <button
                type="button"
                class="cursor-pointer border-0 bg-transparent p-0 text-[11.5px] font-semibold text-[#0071E3] hover:underline"
                @click="tavilyGuideOpen = true"
              >
                怎么获取？
              </button>
              <span
                class="rounded-full px-2 py-0.5 text-[11px] font-semibold"
                :class="webSearchForm.hasKey ? 'bg-[#EAF9EE] text-[#1E7E34]' : 'bg-[#FFF4E0] text-[#9A4400]'"
              >
                {{ webSearchForm.hasKey ? '已配置' : '未配置' }}
              </span>
            </div>
          </div>
          <div
            v-if="webSearchForm.hasKey && webSearchForm.apiKeyMasked"
            class="mb-1.5 flex items-center justify-between rounded-lg bg-white/80 px-2.5 py-1 font-mono text-[11.5px] text-[#3A3A3C]"
          >
            <span class="truncate">当前密钥：{{ webSearchForm.apiKeyMasked }}</span>
            <span class="shrink-0 font-sans text-[11px] text-[#1E7E34]">已生效</span>
          </div>
          <InputPassword
            v-model:value="webSearchForm.apiKey"
            :placeholder="webSearchForm.hasKey ? '已安全保存，留空不修改；如需更换请粘贴新 Key' : '粘贴 Tavily API Key（tvly-...，免费版每月 1000 次）'"
            autocomplete="new-password"
          />
          <div class="mt-1.5 text-[11.5px] leading-relaxed text-[#636366]">
            开启后，深度背调遇到无法直接访问的官网、或仅提供电话/邮箱时，AI 将自动全网反查企业背景与海关记录。
          </div>
        </div>

        <div class="mt-2 flex items-center justify-between border-t border-black/[0.06] pt-4">
          <Button :loading="testingModel" @click="handleTestModel">测试连接</Button>
          <div class="flex items-center gap-2">
            <Button @click="modelDrawerOpen = false">关闭</Button>
            <Button type="primary" :loading="savingModel" @click="handleSaveModel">保存生效</Button>
          </div>
        </div>
      </div>
    </Drawer>
    <!-- Tavily 联网搜索密钥获取指引弹窗 -->
    <Modal
      v-model:open="tavilyGuideOpen"
      title="1 分钟免费获取 Tavily 联网搜索密钥"
      :width="480"
      :footer="null"
      wrap-class-name="ap-modal-sheet"
    >
      <div class="flex flex-col gap-3 pt-1 text-[13px] text-[#1D1D1F]">
        <div class="rounded-xl bg-[#F5F9FF] px-3.5 py-2.5 text-[12px] leading-relaxed text-[#3A3A3C]">
          Tavily 是专为 AI 设计的联网搜索引擎，<b>免费版每月赠送 1,000 次全网搜索，无需绑定信用卡</b>，足够中小外贸团队日常背调使用。
        </div>

        <ol class="m-0 flex list-none flex-col gap-2.5 p-0">
          <li class="flex items-start gap-2.5 rounded-xl bg-[#F7F8FB] p-3">
            <span class="grid size-5 shrink-0 place-items-center rounded-full bg-[#0071E3] text-[11px] font-bold text-white">1</span>
            <div class="min-w-0 flex-1">
              <div class="font-semibold">打开 Tavily 官网并免费注册</div>
              <div class="mt-0.5 text-[12px] text-[#636366]">
                点击下方「前往 Tavily 官网」按钮，支持直接使用 Google、GitHub 或任意邮箱注册登录。
              </div>
            </div>
          </li>
          <li class="flex items-start gap-2.5 rounded-xl bg-[#F7F8FB] p-3">
            <span class="grid size-5 shrink-0 place-items-center rounded-full bg-[#0071E3] text-[11px] font-bold text-white">2</span>
            <div class="min-w-0 flex-1">
              <div class="font-semibold">进入控制台 Overview 首页</div>
              <div class="mt-0.5 text-[12px] text-[#636366]">
                登录后页面会自动展示 <b>API Keys</b> 区域，系统已为你自动生成好一条默认密钥（也可以点「+」新建一条）。
              </div>
            </div>
          </li>
          <li class="flex items-start gap-2.5 rounded-xl bg-[#F7F8FB] p-3">
            <span class="grid size-5 shrink-0 place-items-center rounded-full bg-[#0071E3] text-[11px] font-bold text-white">3</span>
            <div class="min-w-0 flex-1">
              <div class="font-semibold">复制以 <code class="rounded bg-white px-1.5 py-0.5 font-mono text-[11.5px] text-[#0071E3]">tvly-</code> 开头的密钥</div>
              <div class="mt-0.5 text-[12px] text-[#636366]">
                点击密钥右侧的复制图标，回到本页面粘贴到「联网搜索密钥」输入框，点底部「保存生效」即可。
              </div>
            </div>
          </li>
        </ol>

        <div class="mt-2 flex items-center justify-end gap-2">
          <Button @click="tavilyGuideOpen = false">我知道了</Button>
          <Button
            type="primary"
            href="https://app.tavily.com/sign-in"
            target="_blank"
            rel="noopener noreferrer"
          >
            前往 Tavily 官网 ↗
          </Button>
        </div>
      </div>
    </Modal>
  </div>
</template>

<style scoped>
.agent {
  display: flex;
  height: 100%;
  min-height: 0;
}

.agent ::selection {
  color: #1d1d1f;
  background: rgb(0 113 227 / 16%);
}

.agent :focus-visible {
  outline: 2px solid rgb(0 113 227 / 45%);
  outline-offset: 2px;
}

.agent-stage-enter-active,
.agent-stage-leave-active {
  transition:
    opacity 160ms cubic-bezier(0.16, 1, 0.3, 1),
    transform 180ms cubic-bezier(0.16, 1, 0.3, 1);
}

.agent-stage-enter-from {
  opacity: 0;
  transform: translateY(6px);
}

.agent-stage-leave-to {
  opacity: 0;
  transform: translateY(-4px);
}

@media (prefers-reduced-motion: reduce) {
  .agent-stage-enter-active,
  .agent-stage-leave-active {
    transition: none;
  }
}

.agent__rail {
  display: flex;
  flex: 0 0 218px;
  width: 218px;
  max-width: 218px;
  min-width: 0;
  flex-direction: column;
  overflow: hidden;
  padding: 16px 12px 14px;
  background: rgb(255 255 255 / 54%);
  border-right: 0.5px solid rgb(0 0 0 / 6.5%);
  backdrop-filter: blur(24px) saturate(165%);
}

.agent__brand {
  display: flex;
  gap: 10px;
  align-items: center;
  padding: 4px 8px 14px;
  margin-bottom: 10px;
  border-bottom: 0.5px solid rgb(0 0 0 / 6%);
}

.agent__orb {
  display: grid;
  flex: none;
  place-items: center;
  width: 34px;
  height: 34px;
  color: #fff;
  background: linear-gradient(135deg, #6d4ce6 0%, #0071e3 100%);
  border-radius: 10px;
  box-shadow:
    inset 0 0.5px 0 rgb(255 255 255 / 35%),
    0 4px 12px rgb(0 113 227 / 24%);
}

.agent__brand-name {
  overflow: hidden;
  font-size: 14.5px;
  font-weight: 700;
  line-height: 1.25;
  color: #1d1d1f;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.agent__brand-sub {
  margin-top: 2px;
  font-size: 11.5px;
  color: #636366;
}

.agent__steps {
  position: relative;
  display: flex;
  flex: 1;
  flex-direction: column;
  gap: 4px;
}

.agent__indicator {
  position: absolute;
  top: 0;
  left: 0;
  z-index: 0;
  pointer-events: none;
  background: #fff;
  border-radius: 12px;
  box-shadow:
    0 2px 8px rgb(15 23 42 / 7%),
    0 0 0 0.5px rgb(0 0 0 / 4%);
}

.agent__group {
  padding: 2px 10px 6px;
  font-size: 11.5px;
  font-weight: 600;
  color: #636366;
  letter-spacing: 0.02em;
}

.agent__step {
  position: relative;
  z-index: 1;
  display: flex;
  gap: 10px;
  align-items: center;
  padding: 9px 10px;
  text-align: left;
  cursor: pointer;
  background: transparent;
  border: 0;
  border-radius: 12px;
  transition:
    background-color 160ms cubic-bezier(0.16, 1, 0.3, 1),
    transform 140ms cubic-bezier(0.16, 1, 0.3, 1);
}

.agent__step:hover:not(.on) {
  background: rgb(0 0 0 / 3.5%);
}

.agent__step:active {
  transform: scale(0.985);
}

.agent__num {
  display: inline-flex;
  flex: 0 0 24px;
  align-items: center;
  justify-content: center;
  height: 24px;
  font-size: 11.5px;
  font-weight: 700;
  color: #636366;
  background: rgb(0 0 0 / 5.5%);
  border-radius: 8px;
  transition:
    background-color 180ms cubic-bezier(0.16, 1, 0.3, 1),
    color 180ms cubic-bezier(0.16, 1, 0.3, 1),
    box-shadow 180ms cubic-bezier(0.16, 1, 0.3, 1);
}

.agent__step.on .agent__num {
  color: #fff;
  background: #0071e3;
  box-shadow: 0 2px 8px rgb(0 113 227 / 26%);
}

.agent__step-text {
  display: flex;
  flex: 1;
  flex-direction: column;
  min-width: 0;
}

.agent__step-text b {
  font-size: 13.5px;
  font-weight: 500;
  line-height: 1.25;
  color: #3a3a3c;
}

.agent__step.on .agent__step-text b {
  font-weight: 600;
  color: #1d1d1f;
}

.agent__step-text small {
  margin-top: 2px;
  overflow: hidden;
  font-size: 11.5px;
  color: #636366;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.agent__step-icon {
  flex: none;
  width: 14px;
  height: 14px;
  color: #636366;
  opacity: 0.7;
  transition:
    color 160ms cubic-bezier(0.16, 1, 0.3, 1),
    opacity 160ms ease;
}

.agent__step.on .agent__step-icon {
  color: #0071e3;
  opacity: 1;
}

.agent__rail-foot {
  padding-top: 12px;
  border-top: 0.5px solid rgb(0 0 0 / 5%);
}

.agent__live-pill {
  display: flex;
  gap: 7px;
  align-items: center;
  padding: 7px 10px;
  font-size: 11px;
  color: #6e6e73;
  background: rgb(255 255 255 / 66%);
  border-radius: 10px;
  box-shadow: inset 0 0 0 0.5px rgb(0 0 0 / 5%);
}

.agent__live-dot {
  flex: none;
  width: 6px;
  height: 6px;
  background: #34c759;
  border-radius: 50%;
  box-shadow: 0 0 0 2.5px rgb(52 199 89 / 18%);
}

.agent__main {
  position: relative;
  flex: 1;
  min-width: 0;
  padding: 22px 28px 36px;
  overflow: auto;
  background: transparent;
}

.agent__view {
  max-width: 860px;
  margin: 0 auto;
  animation: ap-fade-up 200ms var(--ap-ease-out) both;
}

.agent__ready-bar {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  align-items: center;
  justify-content: space-between;
  padding: 9px 13px;
  margin-bottom: 14px;
  background: rgb(255 255 255 / 88%);
  border: 0.5px solid rgb(60 60 67 / 9%);
  border-radius: 14px;
  box-shadow: 0 1px 4px rgb(0 0 0 / 3%);
}

.agent__ready-chip {
  display: inline-flex;
  gap: 4px;
  align-items: center;
  height: 24px;
  padding: 0 9px;
  font-size: 11.5px;
  font-weight: 500;
  color: #9a4400;
  cursor: pointer;
  background: #fff4e0;
  border: 0;
  border-radius: 999px;
  transition:
    background-color 150ms cubic-bezier(0.16, 1, 0.3, 1),
    color 150ms cubic-bezier(0.16, 1, 0.3, 1);
}

.agent__ready-chip.ok {
  color: #1e7e34;
  background: #eaf9ee;
}

.agent__go-live {
  padding: 0;
  font-size: 12px;
  font-weight: 600;
  color: #0071e3;
  cursor: pointer;
  background: transparent;
  border: 0;
}

.agent__go-live:hover {
  text-decoration: underline;
}

.agent__fab {
  position: fixed;
  right: 22px;
  bottom: 22px;
  z-index: 20;
  display: none;
  gap: 6px;
  align-items: center;
  height: 40px;
  padding: 0 16px;
  font-size: 13px;
  font-weight: 600;
  color: #fff;
  cursor: pointer;
  background: #0071e3;
  border: 0;
  border-radius: 999px;
  box-shadow: 0 6px 20px rgb(0 113 227 / 32%);
  transition:
    background-color 160ms cubic-bezier(0.16, 1, 0.3, 1),
    transform 140ms cubic-bezier(0.16, 1, 0.3, 1);
}

.agent__fab:hover {
  background: #0066cc;
}

.agent__fab:active {
  transform: scale(0.96);
}

.agent ::selection {
  color: #1d1d1f;
  background: rgb(0 113 227 / 16%);
}

.agent button:focus-visible {
  outline: 2px solid #0071e3;
  outline-offset: 2px;
}

.agent__main::-webkit-scrollbar {
  width: 6px;
}

.agent__main::-webkit-scrollbar-track {
  background: transparent;
}

.agent__main::-webkit-scrollbar-thumb {
  background: rgb(60 60 67 / 18%);
  border-radius: 999px;
}

.agent__main::-webkit-scrollbar-thumb:hover {
  background: rgb(60 60 67 / 32%);
}

.agent__test {
  flex: 0 0 344px;
  overflow: hidden;
  background: rgb(246 246 250 / 88%);
  border-left: 0.5px solid rgb(0 0 0 / 7%);
  backdrop-filter: blur(24px) saturate(180%);
}

@media (width <= 1280px) {
  .agent__test {
    flex-basis: 304px;
  }
}

@media (width <= 1080px) {
  .agent__test {
    display: none;
  }

  .agent__fab {
    display: inline-flex;
  }
}

@media (width <= 760px) {
  .agent {
    flex-direction: column;
  }

  .agent__rail {
    flex: 0 0 auto;
    width: 100%;
    max-width: 100%;
    padding: 8px 10px;
    border-right: 0;
    border-bottom: 0.5px solid rgb(0 0 0 / 6.5%);
  }

  .agent__brand,
  .agent__group,
  .agent__step-text small,
  .agent__step-icon,
  .agent__rail-foot {
    display: none;
  }

  .agent__steps {
    flex-direction: row;
    overflow-x: auto;
  }

  .agent__step {
    white-space: nowrap;
  }

  .agent__main {
    padding: 16px;
  }
}

@media (prefers-reduced-motion: reduce) {
  .agent__view {
    animation: none;
  }

  .agent__step:active,
  .agent__fab:active {
    transform: none;
  }
}
</style>
