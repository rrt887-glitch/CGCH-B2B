<script lang="ts" setup>
/**
 * 平台超管专用 · AI 出厂话术配置（V2.0 外贸工厂业务员）：
 * 1. 平台统一维护默认基础指令（TXT）与 24+ 条结构化销售话术规则（JSON），与企业知识库严格解耦；
 * 2. 支持在草稿区自由修改基础指令、增删改/启停规则、JSON 批量导入导出；
 * 3. 支持交互式「模拟客户试跑」（内置 Word 验收自检场景，展示命中规则、报价核算、阶段保护与提示词预览）；
 * 4. 支持「审核并发布新版本」全平台生效，以及历史版本「查看明细 / 一键回滚」（不覆盖任何租户自定义知识与记忆）。
 */
import type { PlatformAiPolicyApi } from '#/api/channel/platform-policy';

import { computed, onMounted, reactive, ref } from 'vue';

import { IconifyIcon } from '@vben/icons';

import {
  Alert,
  Button,
  Form,
  FormItem,
  Input,
  message,
  Modal,
  Popconfirm,
  Select,
  Switch,
  Table,
  Tag,
  Textarea,
  Tooltip,
} from 'ant-design-vue';

import {
  dryRunPlatformPolicy,
  getPlatformPolicyOverview,
  getPlatformPolicyVersionDetail,
  publishPlatformPolicyDraft,
  resetPlatformPolicyDraft,
  rollbackPlatformPolicy,
  savePlatformPolicyDraft,
} from '#/api/channel/platform-policy';
import { fmtDateTime } from '#/utils/datetime';

import {
  cloneRule,
  DRY_RUN_ACCEPTANCE_PRESETS,
  filterSalesRules,
  nextSalesRuleId,
  parseImportedRulesJson,
  RULE_GROUP_OPTIONS,
} from './ai-policy-helpers';

defineOptions({ name: 'CgchV3PlatformAiPolicy' });

type TabKey = 'base' | 'dryrun' | 'history' | 'rules';

const activeTab = ref<TabKey>('rules');
const loading = ref(false);
const savingDraft = ref(false);
const publishing = ref(false);
const resetting = ref(false);
const rollingBackId = ref<null | number>(null);

const activePolicy = ref<null | PlatformAiPolicyApi.PolicyVersion>(null);
const draftInfo = ref<null | PlatformAiPolicyApi.PolicyVersion>(null);
const historyList = ref<PlatformAiPolicyApi.PolicyVersion[]>([]);

const draftDirty = ref(false);
const draftForm = reactive<{
  baseInstruction: string;
  remark: string;
  rules: PlatformAiPolicyApi.SalesRule[];
  versionTag: string;
}>({
  versionTag: '2.1',
  remark: '',
  baseInstruction: '',
  rules: [],
});

const ruleGroupFilter = ref('ALL');
const ruleKeyword = ref('');

const groupFilterOptions = computed(() => {
  const groups = new Set<string>(RULE_GROUP_OPTIONS);
  for (const r of draftForm.rules) {
    if (r.group) groups.add(r.group);
  }
  return [
    { label: `全部分组（${draftForm.rules.length}）`, value: 'ALL' },
    ...[...groups].map((g) => ({
      label: `${g}（${draftForm.rules.filter((r) => r.group === g).length}）`,
      value: g,
    })),
  ];
});

const filteredRules = computed(() =>
  filterSalesRules(draftForm.rules, ruleGroupFilter.value, ruleKeyword.value),
);

const enabledDraftRuleCount = computed(
  () => draftForm.rules.filter((r) => r.enabled !== false).length,
);

function suggestNextTag(tag?: string) {
  const cur = (tag || '2.0').trim();
  const dot = cur.lastIndexOf('.');
  if (dot > 0 && dot + 1 < cur.length) {
    const prefix = cur.slice(0, dot);
    const minor = Number.parseInt(cur.slice(dot + 1).replace(/\D/g, ''), 10);
    if (!Number.isNaN(minor)) return `${prefix}.${minor + 1}`;
  }
  return `${cur}.1`;
}

function hydrateEditorFromSource(src: PlatformAiPolicyApi.PolicyVersion, isDraft: boolean) {
  draftForm.versionTag = isDraft ? src.versionTag || '2.1' : suggestNextTag(src.versionTag);
  draftForm.remark = isDraft ? src.remark || '' : '';
  draftForm.baseInstruction = src.baseInstruction || '';
  draftForm.rules = (src.rules ?? []).map((r) => ({
    ...r,
    enabled: r.enabled !== false,
  }));
  draftDirty.value = false;
}

async function loadOverview(preserveUnsaved = false) {
  loading.value = true;
  try {
    const res = await getPlatformPolicyOverview();
    activePolicy.value = res.active;
    draftInfo.value = res.draft;
    historyList.value = res.history ?? [];
    if (!preserveUnsaved || !draftDirty.value) {
      if (res.draft) {
        hydrateEditorFromSource(res.draft, true);
      } else if (res.active) {
        hydrateEditorFromSource(res.active, false);
      }
    }
  } finally {
    loading.value = false;
  }
}

function markDirty() {
  draftDirty.value = true;
}

async function handleResetDraft(source: 'active' | 'factory') {
  resetting.value = true;
  try {
    const draft = await resetPlatformPolicyDraft(source);
    draftInfo.value = draft;
    hydrateEditorFromSource(draft, true);
    message.success(
      source === 'factory'
        ? '草稿区已恢复为 V2.0 出厂默认配置'
        : `已基于当前生效版 v${activePolicy.value?.versionTag || '2.0'} 重置草稿区`,
    );
  } finally {
    resetting.value = false;
  }
}

async function handleSaveDraft(silent = false) {
  if (!draftForm.baseInstruction.trim()) {
    message.warning('默认基础指令（TXT）不能为空');
    activeTab.value = 'base';
    return false;
  }
  if (draftForm.rules.length === 0) {
    message.warning('请至少保留 1 条销售话术规则');
    activeTab.value = 'rules';
    return false;
  }
  savingDraft.value = true;
  try {
    const saved = await savePlatformPolicyDraft({
      versionTag: draftForm.versionTag.trim() || undefined,
      remark: draftForm.remark.trim() || undefined,
      baseInstruction: draftForm.baseInstruction,
      rules: draftForm.rules,
    });
    draftInfo.value = saved;
    hydrateEditorFromSource(saved, true);
    if (!silent) {
      message.success(`草稿 v${saved.versionTag} 已保存（尚未发布，不影响线上租户）`);
    }
    return true;
  } finally {
    savingDraft.value = false;
  }
}

// ===== 审核并发布弹窗 =====
const publishModalOpen = ref(false);
const publishForm = reactive({
  versionTag: '',
  remark: '',
});

function openPublishModal() {
  if (enabledDraftRuleCount.value === 0) {
    message.warning('请至少启用 1 条销售话术规则后再发布');
    return;
  }
  publishForm.versionTag =
    draftForm.versionTag.trim() || suggestNextTag(activePolicy.value?.versionTag);
  publishForm.remark =
    draftForm.remark.trim() || `发布 v${publishForm.versionTag} 平台销售策略`;
  publishModalOpen.value = true;
}

async function confirmPublish() {
  publishing.value = true;
  try {
    const ok = await handleSaveDraft(true);
    if (!ok) return;
    const published = await publishPlatformPolicyDraft({
      versionTag: publishForm.versionTag.trim() || undefined,
      remark: publishForm.remark.trim() || undefined,
    });
    publishModalOpen.value = false;
    message.success(
      `已正式发布 v${published.versionTag}！全平台租户立即生效，各企业自有知识库与个性化配置完整保留`,
    );
    await loadOverview(false);
  } finally {
    publishing.value = false;
  }
}

// ===== 单条规则新增 / 编辑弹窗 =====
const ruleModalOpen = ref(false);
const editingRuleIndex = ref<number>(-1);
const ruleModalForm = reactive<{
  enabled: boolean;
  goal: string;
  group: string;
  guard: string;
  id: string;
  reference: string;
  scene: string;
  source: string;
  trigger: string;
}>({
  id: '',
  enabled: true,
  group: '开场与需求',
  scene: '',
  trigger: '',
  goal: '',
  reference: '',
  guard: '',
  source: '平台维护',
});

function openCreateRule() {
  editingRuleIndex.value = -1;
  Object.assign(ruleModalForm, {
    id: nextSalesRuleId(draftForm.rules),
    enabled: true,
    group:
      ruleGroupFilter.value !== 'ALL' ? ruleGroupFilter.value : RULE_GROUP_OPTIONS[0],
    scene: '',
    trigger: '',
    goal: '',
    reference: '',
    guard: '',
    source: '平台新增',
  });
  ruleModalOpen.value = true;
}

function openEditRule(rule: PlatformAiPolicyApi.SalesRule) {
  const idx = draftForm.rules.findIndex((r) => r.id === rule.id);
  if (idx < 0) return;
  editingRuleIndex.value = idx;
  const copy = cloneRule(draftForm.rules[idx]!);
  Object.assign(ruleModalForm, {
    ...copy,
    reference: copy.reference ?? '',
  });
  ruleModalOpen.value = true;
}

function confirmRuleModal() {
  const id = ruleModalForm.id.trim().toUpperCase();
  const scene = ruleModalForm.scene.trim();
  const goal = ruleModalForm.goal.trim();
  if (!id || !scene || !goal) {
    message.warning('请填写规则编号、场景名称与本轮销售目标');
    return;
  }
  const duplicateIdx = draftForm.rules.findIndex(
    (r, idx) => idx !== editingRuleIndex.value && r.id.toUpperCase() === id,
  );
  if (duplicateIdx >= 0) {
    message.warning(`规则编号 ${id} 已存在，请换一个编号`);
    return;
  }
  const normalized: PlatformAiPolicyApi.SalesRule = {
    id,
    enabled: ruleModalForm.enabled !== false,
    group: ruleModalForm.group.trim() || '自定义规则',
    scene,
    trigger: (ruleModalForm.trigger || '').trim(),
    goal,
    reference: (ruleModalForm.reference || '').trim() || null,
    guard: (ruleModalForm.guard || '').trim(),
    source: (ruleModalForm.source || '').trim() || '平台维护',
  };
  if (editingRuleIndex.value >= 0) {
    draftForm.rules.splice(editingRuleIndex.value, 1, normalized);
  } else {
    draftForm.rules.push(normalized);
  }
  markDirty();
  ruleModalOpen.value = false;
}

function toggleRuleEnabled(rule: PlatformAiPolicyApi.SalesRule, checked: boolean) {
  const target = draftForm.rules.find((r) => r.id === rule.id);
  if (!target) return;
  target.enabled = checked;
  markDirty();
}

function removeRule(rule: PlatformAiPolicyApi.SalesRule) {
  if (draftForm.rules.length <= 1) {
    message.warning('至少需保留 1 条销售规则；如暂不使用可将其关闭');
    return;
  }
  draftForm.rules = draftForm.rules.filter((r) => r.id !== rule.id);
  markDirty();
}

// ===== JSON 批量导入 / 导出弹窗 =====
const jsonModalOpen = ref(false);
const jsonModalText = ref('');

function openJsonModal() {
  jsonModalText.value = JSON.stringify(
    {
      version: draftForm.versionTag || '2.0',
      role: '外贸工厂业务员',
      rules: draftForm.rules,
    },
    null,
    2,
  );
  jsonModalOpen.value = true;
}

async function copyExportedJson() {
  await navigator.clipboard?.writeText(jsonModalText.value);
  message.success('规则 JSON 已复制到剪贴板');
}

function applyImportedJson() {
  try {
    const parsed = parseImportedRulesJson(jsonModalText.value);
    draftForm.rules = parsed;
    markDirty();
    jsonModalOpen.value = false;
    message.success(`已导入 ${parsed.length} 条销售话术规则到草稿区，确认无误后请点「保存草稿」`);
  } catch (error: any) {
    message.error(error?.message || 'JSON 格式校验未通过');
  }
}

// ===== 模拟客户试跑 & 14 项验收自检 =====
const dryRunning = ref(false);
const showPromptPreview = ref(false);
const dryRunSource = ref<'active' | 'editor'>('editor');
const dryRunResult = ref<null | PlatformAiPolicyApi.DryRunResp>(null);

const dryForm = reactive<PlatformAiPolicyApi.DryRunReq>({
  channel: 'whatsapp',
  stage: 1,
  customerName: 'Marco',
  companyName: '',
  demandProduct: 'ES-008 Eye Massager',
  formSource: '',
  remark: '',
  lastOutboundText: '',
  customerMessage: 'Hi, how much for 2,000 pcs?',
  hasUploadedDrawingOrFile: false,
  quoteEnabled: true,
  hasSendableCatalog: true,
  simulatedKnowledge:
    'ES-008 美眼仪有效授权报价：FOB 深圳单价 $2.00 / pcs（起订量 500 件），运费另计。',
  simulatedExtraInstructions: '',
  useLlm: true,
});

function applyDryPreset(key: string) {
  const preset = DRY_RUN_ACCEPTANCE_PRESETS.find((p) => p.key === key);
  if (!preset) return;
  Object.assign(dryForm, {
    channel: 'whatsapp',
    stage: 1,
    customerName: '',
    companyName: '',
    demandProduct: '',
    formSource: '',
    remark: '',
    lastOutboundText: '',
    hasUploadedDrawingOrFile: false,
    quoteEnabled: true,
    hasSendableCatalog: false,
    simulatedKnowledge: '',
    simulatedExtraInstructions: '',
    useLlm: true,
    ...preset.req,
  });
  dryRunResult.value = null;
}

async function runDrySimulation() {
  if (!dryForm.customerMessage.trim()) {
    message.warning('请输入模拟买家发送的消息内容');
    return;
  }
  dryRunning.value = true;
  try {
    const payload: PlatformAiPolicyApi.DryRunReq = {
      ...dryForm,
      target: dryRunSource.value === 'active' ? 'active' : 'draft',
      overrideBaseInstruction:
        dryRunSource.value === 'editor' ? draftForm.baseInstruction : undefined,
      overrideRules: dryRunSource.value === 'editor' ? draftForm.rules : undefined,
    };
    dryRunResult.value = await dryRunPlatformPolicy(payload);
  } finally {
    dryRunning.value = false;
  }
}

// ===== 历史版本查看明细 & 一键回滚 =====
const detailModalOpen = ref(false);
const detailLoading = ref(false);
const detailVersion = ref<null | PlatformAiPolicyApi.PolicyVersion>(null);

async function openVersionDetail(row: PlatformAiPolicyApi.PolicyVersion) {
  if (!row.id) return;
  detailModalOpen.value = true;
  detailLoading.value = true;
  try {
    detailVersion.value = await getPlatformPolicyVersionDetail(row.id);
  } finally {
    detailLoading.value = false;
  }
}

async function handleRollback(row: PlatformAiPolicyApi.PolicyVersion) {
  if (!row.id) return;
  rollingBackId.value = row.id;
  try {
    const res = await rollbackPlatformPolicy({
      targetVersionId: row.id,
      remark: `平台超管回滚至 v${row.versionTag}`,
    });
    message.success(
      `已回滚至 v${res.versionTag}！全平台立即生效，后续 AI 草稿与日志自动记录为 v${res.versionTag}`,
    );
    await loadOverview(true);
  } finally {
    rollingBackId.value = null;
  }
}

const STAGE_OPTIONS = [
  { value: 1, label: '1. 新询盘' },
  { value: 2, label: '2. 明确需求' },
  { value: 3, label: '3. 已报价' },
  { value: 4, label: '4. 寄样测款' },
  { value: 5, label: '5. 升单跟进' },
  { value: 6, label: '6. 已成交' },
  { value: 7, label: '7. 复购维护' },
];

const ruleColumns = [
  { title: '编号', dataIndex: 'id', key: 'id', width: 76 },
  { title: '分组 / 场景', key: 'scene', width: 210 },
  { title: '触发条件', dataIndex: 'trigger', key: 'trigger', width: 220 },
  { title: '本轮销售目标（AI 学习意图）', dataIndex: 'goal', key: 'goal' },
  { title: '防呆护栏', dataIndex: 'guard', key: 'guard', width: 220 },
  { title: '启用', key: 'enabled', width: 74 },
  { title: '操作', key: 'actions', width: 115 },
];

const historyColumns = [
  { title: '版本号', key: 'versionTag', width: 150 },
  { title: '状态', key: 'status', width: 120 },
  { title: '启用规则数', key: 'rules', width: 130 },
  { title: '版本说明', dataIndex: 'remark', key: 'remark' },
  { title: '发布 / 回滚时间', key: 'publishedTime', width: 175 },
  { title: '操作', key: 'actions', width: 210 },
];

onMounted(() => {
  void loadOverview(false);
});
</script>

<template>
  <div class="flex h-full flex-col gap-4 overflow-auto rounded-xl bg-white p-3 sm:p-5">
    <!-- 顶部标题与全平台生效状态卡 -->
    <div class="flex flex-wrap items-start justify-between gap-3">
      <div class="min-w-0 flex-1 basis-[280px]">
        <div class="flex flex-wrap items-center gap-2">
          <h2 class="m-0 text-lg font-semibold text-[#1D1D1F]">
            AI 出厂话术配置
          </h2>
          <Tag color="blue">仅平台超管可见</Tag>
          <Tag v-if="activePolicy" color="green">
            当前线上生效：v{{ activePolicy.versionTag }} · {{ activePolicy.roleName }}（{{
              activePolicy.enabledRuleCount
            }}/{{ activePolicy.ruleCount }} 条规则启用）
          </Tag>
        </div>
        <p class="m-0 mt-1 text-[13px] text-[#6E6E73]">
          平台统一维护「外贸工厂业务员」底层真人化指令与动态销售话术规则；新企业开户自动加载，升级或回滚版本不会覆盖任何企业已上传的产品知识库、接待开关与补充要求。
        </p>
      </div>

      <div class="flex flex-wrap items-center gap-2">
        <Popconfirm
          title="确定用当前线上正式版覆盖下方草稿编辑区吗？"
          ok-text="确定同步"
          cancel-text="取消"
          @confirm="handleResetDraft('active')"
        >
          <Button :loading="resetting">基于线上版重置草稿</Button>
        </Popconfirm>
        <Popconfirm
          title="确定将草稿区恢复为 V2.0 出厂默认指令与 24 条规则吗？（未发布前不影响线上）"
          ok-text="恢复出厂草稿"
          cancel-text="取消"
          @confirm="handleResetDraft('factory')"
        >
          <Button :loading="resetting">恢复出厂默认到草稿</Button>
        </Popconfirm>
        <Button :loading="savingDraft" @click="handleSaveDraft(false)">
          {{ draftDirty ? '保存草稿 *' : '保存草稿' }}
        </Button>
        <Button type="primary" :loading="publishing" @click="openPublishModal">
          审核并发布新版本
        </Button>
      </div>
    </div>

    <!-- 草稿工作区元信息条 -->
    <div class="flex flex-wrap items-center justify-between gap-3 rounded-xl border border-solid border-black/[0.07] bg-[#F7F8FB] px-3.5 py-2.5 text-[12.5px]">
      <div class="flex flex-wrap items-center gap-2.5">
        <span class="inline-flex items-center gap-1.5 font-semibold text-[#1D1D1F]">
          <IconifyIcon icon="lucide:file-pen-line" class="size-4 text-[#0071E3]" />
          <span>草稿工作区</span>
        </span>
        <span class="text-[#636366]">拟发布版本号：</span>
        <Input
          v-model:value="draftForm.versionTag"
          size="small"
          class="!w-24 font-mono"
          :maxlength="32"
          placeholder="如 2.1"
          @change="markDirty"
        />
        <span class="text-[#636366]">变更备注：</span>
        <Input
          v-model:value="draftForm.remark"
          size="small"
          class="!w-64"
          :maxlength="200"
          placeholder="选填，记录本次规则调整说明"
          @change="markDirty"
        />
      </div>
      <div class="flex items-center gap-2 text-[12px]">
        <span v-if="draftDirty" class="font-medium text-[#D97706]">
          ● 有未保存的草稿改动
        </span>
        <span v-else-if="draftInfo" class="text-[#1E7E34]">
          ✓ 草稿已保存（{{ fmtDateTime(draftInfo.updateTime) || '刚刚' }}）
        </span>
        <span v-else class="text-[#636366]">
          当前展示线上 v{{ activePolicy?.versionTag || '2.0' }} 副本，编辑后点「保存草稿」
        </span>
      </div>
    </div>

    <!-- 苹果胶囊分段导航 -->
    <div class="flex flex-wrap items-center justify-between gap-2 border-b border-solid border-black/[0.06] pb-2.5">
      <div class="inline-flex flex-wrap gap-1 rounded-xl bg-[#F2F3F7] p-1">
        <button
          type="button"
          class="ap-pol-tab"
          :class="{ on: activeTab === 'rules' }"
          @click="activeTab = 'rules'"
        >
          <IconifyIcon icon="lucide:list-checks" class="size-3.5" />
          <span>销售话术规则（{{ enabledDraftRuleCount }}/{{ draftForm.rules.length }}）</span>
        </button>
        <button
          type="button"
          class="ap-pol-tab"
          :class="{ on: activeTab === 'base' }"
          @click="activeTab = 'base'"
        >
          <IconifyIcon icon="lucide:file-text" class="size-3.5" />
          <span>默认人设及真人化指令（TXT）</span>
        </button>
        <button
          type="button"
          class="ap-pol-tab"
          :class="{ on: activeTab === 'dryrun' }"
          @click="activeTab = 'dryrun'"
        >
          <IconifyIcon icon="lucide:flask-conical" class="size-3.5" />
          <span>模拟客户试跑 & 验收自检</span>
        </button>
        <button
          type="button"
          class="ap-pol-tab"
          :class="{ on: activeTab === 'history' }"
          @click="activeTab = 'history'"
        >
          <IconifyIcon icon="lucide:history" class="size-3.5" />
          <span>历史版本与回滚（{{ historyList.length }}）</span>
        </button>
      </div>
    </div>

    <!-- 页签 1：结构化销售话术规则（JSON 可视化增删改启停） -->
    <div v-if="activeTab === 'rules'" class="flex flex-col gap-3">
      <div class="flex flex-wrap items-center justify-between gap-2">
        <div class="flex flex-wrap items-center gap-2">
          <Select
            v-model:value="ruleGroupFilter"
            class="w-48"
            :options="groupFilterOptions"
          />
          <Input.Search
            v-model:value="ruleKeyword"
            allow-clear
            placeholder="搜索规则编号、场景、触发词、目标…"
            class="w-64"
          />
        </div>
        <div class="flex items-center gap-2">
          <Button @click="openJsonModal">JSON 导入 / 导出</Button>
          <Button type="primary" ghost @click="openCreateRule">+ 新增销售规则</Button>
        </div>
      </div>

      <Table
        :columns="ruleColumns"
        :data-source="filteredRules"
        :loading="loading"
        row-key="id"
        size="small"
        :pagination="{ pageSize: 12, showSizeChanger: true }"
      >
        <template #bodyCell="{ column, record }">
          <template v-if="column.key === 'id'">
            <span class="rounded bg-[#E8F2FF] px-2 py-0.5 font-mono text-[12px] font-bold text-[#0071E3]">
              {{ record.id }}
            </span>
          </template>
          <template v-else-if="column.key === 'scene'">
            <div class="font-semibold text-[#1D1D1F]">{{ record.scene }}</div>
            <div class="mt-0.5 text-[11.5px] text-[#636366]">
              {{ record.group }}
              <span v-if="record.source" class="text-[#8E8E93]">· {{ record.source }}</span>
            </div>
          </template>
          <template v-else-if="column.key === 'trigger'">
            <div class="text-[12.5px] leading-relaxed text-[#3A3A3C]">
              {{ record.trigger || '—' }}
            </div>
          </template>
          <template v-else-if="column.key === 'goal'">
            <div class="text-[12.5px] font-medium leading-relaxed text-[#1D1D1F]">
              {{ record.goal }}
            </div>
            <div
              v-if="record.reference"
              class="mt-1 rounded bg-[#F7F8FB] px-2 py-1 text-[11.5px] text-[#636366]"
            >
              参考推进思路：{{ record.reference }}
            </div>
          </template>
          <template v-else-if="column.key === 'guard'">
            <div class="text-[12px] leading-relaxed text-[#B45309]">
              {{ record.guard || '—' }}
            </div>
          </template>
          <template v-else-if="column.key === 'enabled'">
            <Switch
              size="small"
              :aria-label="`启用规则 ${record.id}`"
              :checked="record.enabled !== false"
              @change="(v: any) => toggleRuleEnabled(record as PlatformAiPolicyApi.SalesRule, Boolean(v))"
            />
          </template>
          <template v-else-if="column.key === 'actions'">
            <div class="flex items-center gap-2">
              <Button
                type="link"
                size="small"
                class="!px-1"
                @click="openEditRule(record as PlatformAiPolicyApi.SalesRule)"
              >
                编辑
              </Button>
              <Popconfirm
                :title="`确定从草稿中删除规则 ${record.id} 吗？`"
                ok-text="删除"
                cancel-text="取消"
                @confirm="removeRule(record as PlatformAiPolicyApi.SalesRule)"
              >
                <Button type="link" danger size="small" class="!px-1">删除</Button>
              </Popconfirm>
            </div>
          </template>
        </template>
      </Table>
    </div>

    <!-- 页签 2：默认人设及真人化基础指令（TXT） -->
    <div v-else-if="activeTab === 'base'" class="flex flex-col gap-3">
      <Alert
        type="info"
        show-icon
        message="底层提示词优先级说明：平台默认基础指令 + 硬护栏优先级高于租户自定义补充要求；企业产品事实仅从各租户自己的知识库动态读取，不同租户严格隔离。"
      />
      <div class="flex items-center justify-between text-[12px] text-[#636366]">
        <span>固定唯一角色：<b>外贸工厂业务员</b>（TXT 原文将注入系统提示词最顶层）</span>
        <span>当前字数：{{ draftForm.baseInstruction.length }} 字</span>
      </div>
      <Textarea
        v-model:value="draftForm.baseInstruction"
        :rows="22"
        class="!rounded-xl !font-mono !text-[13px] !leading-relaxed"
        placeholder="输入外贸工厂业务员默认人设及真人化指令…"
        @change="markDirty"
      />
    </div>

    <!-- 页签 3：模拟客户试跑 & 14 项验收自检 -->
    <div v-else-if="activeTab === 'dryrun'" class="grid grid-cols-1 gap-4 lg:grid-cols-12">
      <div class="flex flex-col gap-3 rounded-xl border border-solid border-black/[0.08] bg-[#FAFAFC] p-3.5 lg:col-span-6">
        <div class="flex flex-wrap items-center justify-between gap-2">
          <div class="text-[14px] font-bold text-[#1D1D1F]">1. 构造模拟对话上下文</div>
          <Select
            v-model:value="dryRunSource"
            size="small"
            class="w-48"
            :options="[
              { value: 'editor', label: '测试当前草稿编辑区' },
              { value: 'active', label: `测试线上生效版 v${activePolicy?.versionTag || '2.0'}` },
            ]"
          />
        </div>

        <!-- 一键填入验收场景 -->
        <div>
          <div class="mb-1.5 text-[11.5px] font-semibold text-[#636366]">
            一键填入 Word 验收自检场景：
          </div>
          <div class="flex flex-wrap gap-1.5">
            <button
              v-for="p in DRY_RUN_ACCEPTANCE_PRESETS"
              :key="p.key"
              type="button"
              class="cursor-pointer rounded-lg border border-solid border-black/[0.08] bg-white px-2.5 py-1 text-left text-[11.5px] text-[#1D1D1F] transition hover:border-[#0071E3] hover:text-[#0071E3]"
              @click="applyDryPreset(p.key)"
            >
              <b class="text-[#0071E3]">{{ p.badge }}</b> · {{ p.title }}
            </button>
          </div>
        </div>

        <div class="grid grid-cols-2 gap-2.5 sm:grid-cols-3">
          <div>
            <div class="mb-1 text-[11.5px] text-[#636366]">模拟渠道</div>
            <Select
              v-model:value="dryForm.channel"
              size="small"
              class="w-full"
              :options="[
                { value: 'whatsapp', label: 'WhatsApp / IM 短句' },
                { value: 'mail', label: '外贸邮件分段' },
              ]"
            />
          </div>
          <div>
            <div class="mb-1 text-[11.5px] text-[#636366]">当前 CRM 阶段</div>
            <Select
              v-model:value="dryForm.stage"
              size="small"
              class="w-full"
              :options="STAGE_OPTIONS"
            />
          </div>
          <div>
            <div class="mb-1 text-[11.5px] text-[#636366]">需求产品（已知档案）</div>
            <Input
              v-model:value="dryForm.demandProduct"
              size="small"
              placeholder="如 ES-008 美眼仪"
            />
          </div>
        </div>

        <div class="grid grid-cols-1 gap-2.5 sm:grid-cols-2">
          <div>
            <div class="mb-1 text-[11.5px] text-[#636366]">表单来源 / 已知用途备注</div>
            <Input
              v-model:value="dryForm.remark"
              size="small"
              placeholder="如：表单已填用途：户外传感器外壳"
            />
          </div>
          <div>
            <div class="mb-1 text-[11.5px] text-[#636366]">上一条我方发出的消息（可选）</div>
            <Input
              v-model:value="dryForm.lastOutboundText"
              size="small"
              placeholder="如：方便的话我先把产品目录发您看看？"
            />
          </div>
        </div>

        <div class="flex flex-wrap items-center gap-4 rounded-lg bg-white px-3 py-2 text-[12px]">
          <div class="inline-flex items-center gap-1.5">
            <Switch v-model:checked="dryForm.quoteEnabled" size="small" aria-label="允许参考报价" />
            <span>允许参考报价</span>
          </div>
          <div class="inline-flex items-center gap-1.5">
            <Switch
              v-model:checked="dryForm.hasUploadedDrawingOrFile"
              size="small"
              aria-label="买家已上传图纸或文件"
            />
            <span>买家已上传图纸/文件</span>
          </div>
          <div class="inline-flex items-center gap-1.5">
            <Switch
              v-model:checked="dryForm.hasSendableCatalog"
              size="small"
              aria-label="有可发送目录附件"
            />
            <span>有可发送目录附件</span>
          </div>
        </div>

        <div>
          <div class="mb-1 text-[11.5px] text-[#636366]">
            模拟企业知识库片段（产品参数 / 有效或过期报价政策）
          </div>
          <Textarea
            v-model:value="dryForm.simulatedKnowledge"
            :rows="2"
            placeholder="输入模拟租户知识库里的真实参数、MOQ 或单价政策…"
          />
        </div>

        <div>
          <div class="mb-1 text-[11.5px] font-semibold text-[#1D1D1F]">
            模拟买家本轮发来的消息 *
          </div>
          <Textarea
            v-model:value="dryForm.customerMessage"
            :rows="3"
            placeholder="输入买家本轮消息，例如：How much for 2,000 pcs?"
          />
        </div>

        <div class="flex justify-end">
          <Button type="primary" :loading="dryRunning" @click="runDrySimulation">
            开始模拟试跑（不外发 · 不入库）
          </Button>
        </div>
      </div>

      <!-- 右侧：试跑诊断结果 -->
      <div class="flex flex-col gap-3 rounded-xl border border-solid border-black/[0.08] bg-white p-3.5 lg:col-span-6">
        <div class="text-[14px] font-bold text-[#1D1D1F]">
          2. 规则命中、护栏校验与回复预览
        </div>

        <div
          v-if="!dryRunResult"
          class="grid flex-1 place-items-center rounded-xl bg-[#F7F8FB] p-8 text-center text-[13px] text-[#6E6E73]"
        >
          点左侧任一「验收自检场景」再点「开始模拟试跑」，即可查看动态规则匹配、授权价格计算、阶段上限保护与实际回复效果。
        </div>

        <template v-else>
          <div class="flex flex-wrap items-center gap-1.5">
            <Tag color="blue">策略版本：{{ dryRunResult.policyVersion }}</Tag>
            <Tag
              :color="
                dryRunResult.preAction === 'OPT_OUT'
                  ? 'red'
                  : dryRunResult.preAction === 'SILENT_NO_REPLY'
                    ? 'default'
                    : 'green'
              "
            >
              前置动作：{{
                dryRunResult.preAction === 'OPT_OUT'
                  ? 'OPT_OUT（拒联熔断 + 取消待发跟进）'
                  : dryRunResult.preAction === 'SILENT_NO_REPLY'
                    ? 'SILENT_NO_REPLY（纯结束语静默不回）'
                    : 'REPLY（正常推进）'
              }}
            </Tag>
            <Tag v-if="dryRunResult.primaryRuleCode" color="processing">
              主命中规则：{{ dryRunResult.primaryRuleCode }}
            </Tag>
            <Tag v-if="dryRunResult.suggestedStage" color="purple">
              阶段建议上限：{{ dryRunResult.suggestedStage }}（防误判已成交）
            </Tag>
            <Tag v-if="dryRunResult.handoff" color="warning">
              已触发转人工 / 出站拦截
            </Tag>
          </div>

          <div
            v-if="dryRunResult.verifiedQuote"
            class="rounded-xl border border-solid border-[#0071E3]/25 bg-[#F5F9FF] px-3 py-2 text-[12.5px] text-[#1D1D1F]"
          >
            <b class="text-[#0071E3]">确定性报价核算：</b>{{ dryRunResult.verifiedQuote }}
          </div>

          <div
            v-if="dryRunResult.evidenceSummary"
            class="rounded-xl bg-[#F7F8FB] px-3 py-2 text-[12px] text-[#3A3A3C]"
          >
            <b>内部依据快照（落库至草稿日志，买家不可见）：</b>{{ dryRunResult.evidenceSummary }}
          </div>

          <div
            v-if="dryRunResult.matchedRules?.length"
            class="flex flex-col gap-1.5"
          >
            <div class="text-[12px] font-semibold text-[#636366]">
              本轮注入提示词的动态规则（{{ dryRunResult.matchedRules.length }} 条）：
            </div>
            <div
              v-for="mr in dryRunResult.matchedRules"
              :key="mr.id"
              class="rounded-lg border border-solid border-black/[0.06] bg-[#FAFAFC] px-3 py-2 text-[12px]"
            >
              <div class="font-semibold text-[#1D1D1F]">
                <span class="text-[#0071E3]">{{ mr.id }}</span> · {{ mr.scene }}
              </div>
              <div class="mt-0.5 text-[#3A3A3C]">目标：{{ mr.goal }}</div>
              <div v-if="mr.guard" class="mt-0.5 text-[#B45309]">防呆：{{ mr.guard }}</div>
            </div>
          </div>

          <div class="rounded-xl border border-solid border-black/[0.08] bg-[#F7F8FB] p-3">
            <div class="mb-1 flex items-center justify-between text-[12px] font-semibold text-[#1D1D1F]">
              <span>买家端实际可见回复预览</span>
              <span class="text-[11px] font-normal text-[#636366]">
                {{ dryRunResult.llmUsed ? '大模型实时生成 + 出站硬护栏校验' : '规则引擎确定性判定' }}
              </span>
            </div>
            <div
              v-if="dryRunResult.outboundBlocked || dryRunResult.handoff"
              class="rounded-lg bg-[#FFF4E5] px-3 py-2 text-[12.5px] font-medium text-[#B45309]"
            >
              已拦截自动外发并转交人工核实
              <span v-if="dryRunResult.blockReason">（原因：{{ dryRunResult.blockReason }}）</span>
            </div>
            <div
              v-else-if="!dryRunResult.reply"
              class="text-[12.5px] italic text-[#6E6E73]"
            >
              （无外发正文：本轮执行静默收尾或拒联熔断保护）
            </div>
            <div v-else class="whitespace-pre-wrap text-[13.5px] leading-relaxed text-[#1D1D1F]">
              {{ dryRunResult.reply }}
            </div>
          </div>

          <div v-if="dryRunResult.systemPromptPreview">
            <button
              type="button"
              class="cursor-pointer border-0 bg-transparent p-0 text-[12px] font-semibold text-[#0071E3] hover:underline"
              @click="showPromptPreview = !showPromptPreview"
            >
              {{ showPromptPreview ? '收起完整底层 System Prompt 预览 ▲' : '展开查看组装后的完整底层 System Prompt ▼' }}
            </button>
            <pre
              v-if="showPromptPreview"
              class="mt-2 max-h-64 overflow-auto whitespace-pre-wrap rounded-xl bg-[#1D1D1F] p-3 font-mono text-[11.5px] leading-relaxed text-[#F5F5F7]"
            >{{ dryRunResult.systemPromptPreview }}</pre>
          </div>
        </template>
      </div>
    </div>

    <!-- 页签 4：历史版本与一键回滚 -->
    <div v-else-if="activeTab === 'history'" class="flex flex-col gap-3">
      <Alert
        type="info"
        show-icon
        message="安全回滚机制：回滚任一历史版本后，全平台立即切换至该版本的默认指令与规则集合；所有企业已上传的知识库、个性化补充说明、会话记忆与接待模式开关均 100% 保留不受影响。"
      />
      <Table
        :columns="historyColumns"
        :data-source="historyList"
        :loading="loading"
        row-key="id"
        size="small"
        :pagination="{ pageSize: 10 }"
      >
        <template #bodyCell="{ column, record }">
          <template v-if="column.key === 'versionTag'">
            <span class="font-mono font-bold text-[#1D1D1F]">
              v{{ record.versionTag }}
            </span>
            <span v-if="record.versionNo" class="ml-1.5 text-[11.5px] text-[#8E8E93]">
              (#{{ record.versionNo }})
            </span>
          </template>
          <template v-else-if="column.key === 'status'">
            <Tag v-if="record.isActive" color="green">当前线上生效</Tag>
            <Tag v-else-if="record.status === 'rolled_back'" color="orange">已回滚归档</Tag>
            <Tag v-else color="default">历史已发布</Tag>
          </template>
          <template v-else-if="column.key === 'rules'">
            <span class="tabular-nums text-[12.5px] text-[#3A3A3C]">
              {{ record.enabledRuleCount }} / {{ record.ruleCount }} 条
            </span>
          </template>
          <template v-else-if="column.key === 'publishedTime'">
            {{ fmtDateTime(record.publishedTime || record.updateTime) || '—' }}
          </template>
          <template v-else-if="column.key === 'actions'">
            <div class="flex items-center gap-2">
              <Button
                type="link"
                size="small"
                class="!px-1"
                @click="openVersionDetail(record as PlatformAiPolicyApi.PolicyVersion)"
              >
                查看明细
              </Button>
              <Popconfirm
                v-if="!record.isActive"
                :title="`确定将全平台 AI 出厂话术回滚至 v${record.versionTag} 吗？`"
                ok-text="立即回滚"
                cancel-text="取消"
                @confirm="handleRollback(record as PlatformAiPolicyApi.PolicyVersion)"
              >
                <Button
                  type="link"
                  size="small"
                  class="!px-1"
                  :loading="rollingBackId === record.id"
                >
                  回滚至此版本
                </Button>
              </Popconfirm>
            </div>
          </template>
        </template>
      </Table>
    </div>

    <!-- 弹窗 1：新增 / 编辑单条结构化销售规则 -->
    <Modal
      v-model:open="ruleModalOpen"
      :title="editingRuleIndex >= 0 ? `编辑销售规则 · ${ruleModalForm.id}` : '新增销售话术规则'"
      width="640px"
      ok-text="写入草稿"
      cancel-text="取消"
      @ok="confirmRuleModal"
    >
      <Form layout="vertical" class="mt-2">
        <div class="grid grid-cols-1 gap-3 sm:grid-cols-3">
          <FormItem label="规则编号 *" class="!mb-2">
            <Input v-model:value="ruleModalForm.id" :maxlength="16" placeholder="如 R25" />
          </FormItem>
          <FormItem label="所属分组 *" class="!mb-2">
            <Select
              v-model:value="ruleModalForm.group"
              :options="RULE_GROUP_OPTIONS.map((g) => ({ label: g, value: g }))"
            />
          </FormItem>
          <FormItem label="规则状态" class="!mb-2">
            <div class="flex h-8 items-center gap-2">
              <Switch v-model:checked="ruleModalForm.enabled" aria-label="规则启用状态" />
              <span class="text-[12.5px] text-[#3A3A3C]">
                {{ ruleModalForm.enabled ? '启用中' : '已停用' }}
              </span>
            </div>
          </FormItem>
        </div>
        <FormItem label="场景名称 *" class="!mb-2.5">
          <Input
            v-model:value="ruleModalForm.scene"
            :maxlength="100"
            placeholder="例如：客户询问模具排他保护与保密协议"
          />
        </FormItem>
        <FormItem label="触发条件（客户意图 / 上下文特征）" class="!mb-2.5">
          <Input
            v-model:value="ruleModalForm.trigger"
            :maxlength="250"
            placeholder="例如：客户提到 NDA、私模保护、担心设计外泄"
          />
        </FormItem>
        <FormItem
          label="本轮销售目标 *（AI 学习背后的销售思维，按客户语言自然转写）"
          class="!mb-2.5"
        >
          <Textarea
            v-model:value="ruleModalForm.goal"
            :rows="2"
            :maxlength="250"
            placeholder="例如：先确认支持在收图前签署 NDA，再询问图纸格式或预计开模量级"
          />
        </FormItem>
        <FormItem
          label="参考推进表达（选填，严禁机械照抄，仅供 AI 理解语气节奏）"
          class="!mb-2.5"
        >
          <Textarea
            v-model:value="ruleModalForm.reference"
            :rows="2"
            :maxlength="500"
            placeholder="选填；纯行为控制规则（如客户忙线简短收尾）可留空"
          />
        </FormItem>
        <div class="grid grid-cols-1 gap-3 sm:grid-cols-2">
          <FormItem label="防呆护栏（禁止踩线动作）" class="!mb-1">
            <Input
              v-model:value="ruleModalForm.guard"
              :maxlength="250"
              placeholder="例如：未核实法务条款前不擅自承诺赔偿金额"
            />
          </FormItem>
          <FormItem label="需要的企业资料来源" class="!mb-1">
            <Input
              v-model:value="ruleModalForm.source"
              :maxlength="100"
              placeholder="例如：企业保密协议模板与定制政策"
            />
          </FormItem>
        </div>
      </Form>
    </Modal>

    <!-- 弹窗 2：JSON 批量导入 / 导出 -->
    <Modal
      v-model:open="jsonModalOpen"
      title="销售话术规则 JSON 导入 / 导出"
      width="720px"
      ok-text="校验并导入到草稿区"
      cancel-text="关闭"
      @ok="applyImportedJson"
    >
      <div class="mb-2 flex items-center justify-between text-[12px] text-[#636366]">
        <span>支持直接粘贴交付包中的标准 JSON（含 rules 数组）或纯规则数组</span>
        <Button size="small" @click="copyExportedJson">复制当前 JSON</Button>
      </div>
      <Textarea
        v-model:value="jsonModalText"
        :rows="18"
        class="!font-mono !text-[12px]"
      />
    </Modal>

    <!-- 弹窗 3：审核并发布确认 -->
    <Modal
      v-model:open="publishModalOpen"
      title="审核并发布平台 AI 销售策略"
      :confirm-loading="publishing"
      ok-text="确认发布并全平台生效"
      cancel-text="取消"
      @ok="confirmPublish"
    >
      <div class="flex flex-col gap-3 py-2">
        <Alert
          type="warning"
          show-icon
          :message="`即将发布 ${enabledDraftRuleCount} 条启用规则至全平台租户；各企业自有知识库、接待开关与个性化补充说明均完整保留。`"
        />
        <Form layout="vertical">
          <FormItem label="正式版本号 *" class="!mb-2.5">
            <Input v-model:value="publishForm.versionTag" :maxlength="32" placeholder="如 2.1" />
          </FormItem>
          <FormItem label="发布说明" class="!mb-0">
            <Textarea
              v-model:value="publishForm.remark"
              :rows="2"
              :maxlength="250"
              placeholder="记录本次发布新增或调整的销售规则要点…"
            />
          </FormItem>
        </Form>
      </div>
    </Modal>

    <!-- 弹窗 4：历史版本完整明细查看 -->
    <Modal
      v-model:open="detailModalOpen"
      :title="`版本明细 · v${detailVersion?.versionTag || ''}`"
      width="760px"
      :footer="null"
    >
      <div v-if="detailLoading" class="py-8 text-center text-[#6E6E73]">加载中…</div>
      <div v-else-if="detailVersion" class="flex max-h-[70vh] flex-col gap-3 overflow-auto">
        <div class="flex flex-wrap items-center gap-2 text-[12.5px] text-[#636366]">
          <Tag :color="detailVersion.isActive ? 'green' : 'default'">
            {{ detailVersion.isActive ? '当前生效中' : '历史归档' }}
          </Tag>
          <span>启用规则：{{ detailVersion.enabledRuleCount }}/{{ detailVersion.ruleCount }}</span>
          <span v-if="detailVersion.remark">· 备注：{{ detailVersion.remark }}</span>
        </div>
        <div>
          <div class="mb-1 text-[12.5px] font-bold text-[#1D1D1F]">默认人设及真人化指令（TXT）</div>
          <pre class="max-h-44 overflow-auto whitespace-pre-wrap rounded-xl bg-[#F7F8FB] p-3 font-mono text-[12px] leading-relaxed text-[#1D1D1F]">{{ detailVersion.baseInstruction }}</pre>
        </div>
        <div>
          <div class="mb-1 text-[12.5px] font-bold text-[#1D1D1F]">
            销售话术规则快照（{{ detailVersion.rules?.length || 0 }} 条）
          </div>
          <div class="flex flex-col gap-1.5">
            <div
              v-for="r in detailVersion.rules"
              :key="r.id"
              class="rounded-lg border border-solid border-black/[0.06] px-3 py-2 text-[12px]"
            >
              <div class="flex items-center justify-between">
                <span class="font-semibold text-[#1D1D1F]">
                  <span class="text-[#0071E3]">{{ r.id }}</span> · {{ r.group }} · {{ r.scene }}
                </span>
                <Tooltip :title="r.source || ''">
                  <Tag :color="r.enabled !== false ? 'blue' : 'default'">
                    {{ r.enabled !== false ? '启用' : '停用' }}
                  </Tag>
                </Tooltip>
              </div>
              <div class="mt-0.5 text-[#3A3A3C]">目标：{{ r.goal }}</div>
            </div>
          </div>
        </div>
      </div>
    </Modal>
  </div>
</template>

<style scoped>
.ap-pol-tab {
  display: inline-flex;
  gap: 6px;
  align-items: center;
  height: 32px;
  padding: 0 13px;
  font-size: 12.5px;
  font-weight: 500;
  color: #636366;
  cursor: pointer;
  background: transparent;
  border: 0;
  border-radius: 9px;
  transition:
    background-color 150ms ease,
    color 150ms ease,
    box-shadow 150ms ease;
}

.ap-pol-tab:hover:not(.on) {
  color: #1d1d1f;
}

.ap-pol-tab.on {
  font-weight: 600;
  color: #1d1d1f;
  background: #fff;
  box-shadow: 0 1px 3px rgb(0 0 0 / 8%);
}
</style>
