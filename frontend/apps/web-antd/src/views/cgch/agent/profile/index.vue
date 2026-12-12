<script lang="ts" setup>
/**
 * 数字员工：人设、回复模式、大模型连接，以及最近的 AI 回复记录。
 */
import type { ChannelAiApi } from '#/api/channel/ai';

import { computed, onMounted, reactive, ref } from 'vue';

import { IconifyIcon } from '@vben/icons';
import { Page } from '@vben/common-ui';

import {
  Alert,
  Button,
  Card,
  Col,
  Form,
  FormItem,
  Input,
  InputNumber,
  InputPassword,
  message,
  RadioGroup,
  Row,
  Select,
  Switch,
  Table,
  Tag,
  Textarea,
  Tooltip,
} from 'ant-design-vue';

import {
  DRAFT_REASON,
  getAiConfig,
  getDraftPage,
  revealAiApiKey,
  saveAiConfig,
  testAiConfig,
} from '#/api/channel/ai';
import { refreshTenantAiHealth } from '#/components/apple/AiHealthBanner.vue';
import { fmtDateTime } from '#/utils/datetime';

defineOptions({ name: 'CgchAgentProfile' });

const PERSONALITIES = [
  { value: 'professional', label: '专业严谨', desc: '用词准确、条理清楚' },
  { value: 'concise', label: '高效简洁', desc: '直奔主题、少寒暄' },
  { value: 'friendly', label: '温和友好', desc: '语气亲切' },
  { value: 'proactive', label: '积极推进', desc: '主动提出寄样、报价等下一步' },
  { value: 'calm', label: '冷静专业', desc: '客户情绪激动时保持克制' },
];
const LANGUAGES = ['English', 'Español', 'Français', 'Deutsch', 'Português', 'Русский', 'العربية', '日本語', '한국어', '中文'].map(
  (v) => ({ value: v, label: v }),
);
/** 常见服务商的接口地址与双档模型（极速轻量主模型 + 可选深度思考模型），自动根据当前接口地址反向匹配并回显 */
const PROVIDERS = [
  { label: 'DeepSeek', base: 'https://api.deepseek.com/v1', model: 'deepseek-chat', deep: 'deepseek-reasoner', embed: '' },
  { label: '通义千问（兼容模式）', base: 'https://dashscope.aliyuncs.com/compatible-mode/v1', model: 'qwen-plus', deep: 'qwen-max', embed: 'text-embedding-v3' },
  { label: '硅基流动（SiliconFlow）', base: 'https://api.siliconflow.cn/v1', model: 'deepseek-ai/DeepSeek-V3', deep: 'deepseek-ai/DeepSeek-R1', embed: 'BAAI/bge-m3' },
  { label: '豆包 / 火山方舟', base: 'https://ark.cn-beijing.volces.com/api/v3', model: 'doubao-1-5-pro-32k-250115', deep: '', embed: '' },
  { label: '智谱 GLM', base: 'https://open.bigmodel.cn/api/paas/v4', model: 'glm-4-flash', deep: 'glm-4-plus', embed: 'embedding-3' },
  { label: 'Kimi（月之暗面）', base: 'https://api.moonshot.cn/v1', model: 'moonshot-v1-8k', deep: 'moonshot-v1-32k', embed: '' },
  { label: 'OpenAI', base: 'https://api.openai.com/v1', model: 'gpt-4o-mini', deep: 'gpt-4o', embed: 'text-embedding-3-small' },
  { label: 'OpenRouter', base: 'https://openrouter.ai/api/v1', model: 'openai/gpt-4o-mini', deep: 'openai/gpt-4o', embed: '' },
];
const CUSTOM_PROVIDER_LABEL = '自定义 OpenAI 兼容服务';
const MODES = [
  { value: 'off', label: '关闭' },
  { value: 'draft', label: '只起草' },
  { value: 'auto', label: '自动回复' },
];

const form = reactive<ChannelAiApi.Config>({});
const saving = ref(false);
const testing = ref(false);
const editingKey = ref(false);
const keyRevealed = ref(false);
const revealedPlainKey = ref('');
const revealingKey = ref(false);

const normalizeBase = (u?: string) => (u || '').trim().replace(/\/+$/, '').toLowerCase();

const matchedProvider = computed(() => {
  const cur = normalizeBase(form.llmBaseUrl);
  if (!cur) return undefined;
  const hit = PROVIDERS.find((p) => normalizeBase(p.base) === cur);
  if (hit) return hit.label;
  // 按域名关键字宽松识别同一服务商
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
  if (keyRevealed.value && revealedPlainKey.value) {
    return revealedPlainKey.value;
  }
  if (form.llmApiKeyMasked) {
    return form.llmApiKeyMasked;
  }
  return 'sk-••••••••••••••••（已安全保存有效密钥）';
});

async function load() {
  const cfg = await getAiConfig();
  Object.assign(form, cfg, { llmApiKey: '' });
  editingKey.value = !cfg.hasApiKey;
  keyRevealed.value = false;
  revealedPlainKey.value = '';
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
    } else {
      message.info('当前尚未保存 API Key');
    }
  } catch {
    message.info('已保存有效密钥（安全保护中，可点「测试连接」验证连通性，或点「更换」重新填写）');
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
    message.warning('线上新接口合并发布后即可复制完整密钥，当前可点「更换」重新输入');
    return;
  }
  await navigator.clipboard.writeText(plain);
  message.success('API Key 已复制到剪贴板');
}

function startReplaceKey() {
  form.llmApiKey = '';
  editingKey.value = true;
}

function cancelReplaceKey() {
  form.llmApiKey = '';
  editingKey.value = false;
}

async function save() {
  saving.value = true;
  try {
    const payload = { ...form };
    if (!editingKey.value) {
      payload.llmApiKey = ''; // 未处于更换状态时留空，后端保留原密钥
    }
    await saveAiConfig(payload);
    message.success('已保存');
    await load();
    refreshTenantAiHealth(true);
  } finally {
    saving.value = false;
  }
}

async function test() {
  testing.value = true;
  try {
    const payload = { ...form };
    if (!editingKey.value) {
      payload.llmApiKey = ''; // 使用已保存的密钥测试连接
    }
    const answer = await testAiConfig(payload);
    message.success(`连接成功，模型（${form.llmModel || '默认'}）回复：${answer}`);
    refreshTenantAiHealth(true);
  } finally {
    testing.value = false;
  }
}

function useProvider(label: string) {
  if (label === CUSTOM_PROVIDER_LABEL) return;
  const p = PROVIDERS.find((x) => x.label === label);
  if (p) {
    form.llmBaseUrl = p.base;
    form.llmModel = p.model;
    form.deepModel = p.deep;
    form.embeddingModel = p.embed;
  }
}

// ===== AI 回复记录 =====
const logs = ref<ChannelAiApi.Draft[]>([]);
const logTotal = ref(0);
const logPage = ref(1);
const logLoading = ref(false);
async function loadLogs() {
  logLoading.value = true;
  try {
    const res = await getDraftPage({ pageNo: logPage.value, pageSize: 10 });
    logs.value = res.list;
    logTotal.value = res.total;
  } finally {
    logLoading.value = false;
  }
}
const STATUS: Record<string, { color: string; label: string }> = {
  sent: { color: 'green', label: '已发出' },
  pending: { color: 'orange', label: '待处理' },
  discarded: { color: 'default', label: '已放弃' },
};
const logColumns = [
  { title: '时间', dataIndex: 'createTime', key: 'time', width: 170 },
  { title: '渠道', key: 'channel', width: 100 },
  { title: '状态', key: 'status', width: 90 },
  { title: '原因', key: 'reason', width: 220 },
  { title: '回复内容', key: 'content' },
  { title: 'Token', key: 'tokens', width: 100 },
];

onMounted(() => {
  load();
  loadLogs();
});
</script>

<template>
  <Page auto-content-height>
    <Card title="数字员工" :bordered="false">
      <template #extra>
        <Button type="primary" :loading="saving" @click="save">保存</Button>
      </template>
      <Form layout="vertical">
        <Row :gutter="24">
          <Col :xs="24" :lg="12">
            <h4 class="mb-3 font-medium">人设</h4>
            <Row :gutter="16">
              <Col :span="12"><FormItem label="名称（回复时的自称）"><Input v-model:value="form.agentName" :maxlength="64" /></FormItem></Col>
              <Col :span="12">
                <FormItem label="默认答复语种" help="仅在无法判断客户语种时使用">
                  <Select v-model:value="form.defaultLanguage" :options="LANGUAGES" />
                </FormItem>
              </Col>
            </Row>
            <FormItem label="个性">
              <div class="flex flex-wrap gap-2">
                <Tooltip v-for="p in PERSONALITIES" :key="p.value" :title="p.desc">
                  <button
                    type="button"
                    class="ap-chip"
                    :class="{ on: form.personality === p.value }"
                    @click="form.personality = p.value"
                  >
                    {{ p.label }}
                  </button>
                </Tooltip>
              </div>
            </FormItem>
            <FormItem label="补充要求" help="例如：报价统一用美元；不主动提及竞品">
              <Textarea v-model:value="form.extraInstructions" :rows="3" :maxlength="1000" />
            </FormItem>
            <FormItem label="邮件签名"><Textarea v-model:value="form.mailSignature" :rows="3" :maxlength="1000" /></FormItem>
          </Col>

          <Col :xs="24" :lg="12">
            <h4 class="mb-3 font-medium">回复模式</h4>
            <FormItem label="邮件">
              <RadioGroup v-model:value="form.mailMode" :options="MODES" option-type="button" button-style="solid" />
            </FormItem>
            <FormItem label="WhatsApp">
              <RadioGroup v-model:value="form.waMode" :options="MODES" option-type="button" button-style="solid" />
            </FormItem>
            <Alert
              class="mb-4"
              type="info"
              show-icon
              message="自动回复时，以下情况不会发出，只留草稿给业务员确认：AI 判断需要人工（投诉、退款、合同等）、回复含违禁词、业务员近期人工回复过、客户档案未开启「AI 托管」。新询盘（还没有客户档案）默认由 AI 接待。"
            />
            <FormItem label="业务员人工回复后，AI 暂停自动回复（小时）">
              <InputNumber v-model:value="form.humanPauseHours" :min="0" :max="720" class="w-40" />
            </FormItem>

            <h4 class="mb-3 mt-6 font-medium">线索自动建档</h4>
            <FormItem label="新询盘自动建线索" extra="陌生人发来邮件或 WhatsApp 时，自动在 CRM 线索里建档，负责人为这个会话的接待人（设置了接待成员时按轮流分配的结果）；同一联系人不会重复建。">
              <Switch v-model:checked="form.leadAutoCreate" aria-label="新询盘自动建线索" />
            </FormItem>
            <FormItem label="AI 提取公司、国家和需求" extra="用大模型从询盘内容里识别公司名、国家、联系人、产品和数量，每次会调用一次大模型；关闭时只按邮箱域名和电话区号推断。">
              <Switch v-model:checked="form.leadAiExtract" :disabled="!form.leadAutoCreate" aria-label="AI 提取公司、国家和需求" />
            </FormItem>
          </Col>
        </Row>

        <div class="mt-4 border-t border-black/10 pt-5">
          <div class="mb-3 flex flex-wrap items-center justify-between gap-2">
            <div class="flex flex-wrap items-center gap-2.5">
              <h4 class="m-0 font-medium">大模型连接</h4>
              <span
                v-if="form.hasApiKey && form.llmModel"
                class="inline-flex items-center gap-1.5 rounded-full bg-[#EAF9EE] px-2.5 py-0.5 text-xs font-medium text-[#15803D]"
              >
                <span class="size-1.5 rounded-full bg-[#22C55E]"></span>
                已生效：{{ matchedProvider || '自定义服务商' }} · {{ form.llmModel }}
              </span>
              <span
                v-else
                class="inline-flex items-center gap-1.5 rounded-full bg-black/[0.05] px-2.5 py-0.5 text-xs text-[#6E6E73]"
              >
                尚未配置 API Key
              </span>
            </div>
            <Button :loading="testing" @click="test">测试连接</Button>
          </div>
          <Row :gutter="24">
            <Col :xs="24" :lg="12">
              <FormItem label="服务商（快速填写 / 当前识别）">
                <Select
                  :value="matchedProvider"
                  placeholder="选择服务商自动填写地址与模型"
                  :options="providerSelectOptions"
                  @change="(v: any) => useProvider(String(v))"
                />
              </FormItem>
              <FormItem label="接口地址（OpenAI 兼容）"><Input v-model:value="form.llmBaseUrl" placeholder="https://api.deepseek.com/v1" /></FormItem>
            </Col>
            <Col :xs="24" :lg="12">
              <Row :gutter="16">
                <Col :span="12"><FormItem label="模型名称"><Input v-model:value="form.llmModel" placeholder="deepseek-chat" /></FormItem></Col>
                <Col :span="12">
                  <FormItem :label="form.hasApiKey && !editingKey ? 'API Key（已保存）' : 'API Key'">
                    <!-- 已保存密钥时直观回显脱敏串，支持一键查看明文、复制或切换为更换模式 -->
                    <div
                      v-if="form.hasApiKey && !editingKey"
                      class="flex h-8 items-center justify-between gap-1.5 rounded-[6px] border border-solid border-[#D9D9D9] bg-[#FAFAFA] px-2.5 text-[13px]"
                    >
                      <span class="min-w-0 flex-1 truncate font-mono text-[12.5px] text-[#1D1D1F]">
                        {{ savedKeyDisplay }}
                      </span>
                      <div class="flex shrink-0 items-center gap-1.5">
                        <Tooltip :title="keyRevealed ? '隐藏密钥' : '查看已保存的密钥'">
                          <button
                            type="button"
                            class="inline-flex cursor-pointer items-center border-0 bg-transparent p-0.5 text-[#6E6E73] hover:text-[#0071E3]"
                            :disabled="revealingKey"
                            @click="toggleRevealKey"
                          >
                            <IconifyIcon
                              :icon="keyRevealed ? 'lucide:eye-off' : 'lucide:eye'"
                              class="size-3.5"
                            />
                          </button>
                        </Tooltip>
                        <Tooltip title="复制密钥">
                          <button
                            type="button"
                            class="inline-flex cursor-pointer items-center border-0 bg-transparent p-0.5 text-[#6E6E73] hover:text-[#0071E3]"
                            @click="copySavedKey"
                          >
                            <IconifyIcon icon="lucide:copy" class="size-3.5" />
                          </button>
                        </Tooltip>
                        <button
                          type="button"
                          class="cursor-pointer border-0 bg-transparent p-0 text-xs font-medium text-[#0071E3] hover:underline"
                          @click="startReplaceKey"
                        >
                          更换
                        </button>
                      </div>
                    </div>

                    <div v-else class="flex items-center gap-1.5">
                      <InputPassword
                        v-model:value="form.llmApiKey"
                        class="flex-1"
                        placeholder="粘贴服务商 API Key（如 sk-...）"
                        autocomplete="new-password"
                      />
                      <button
                        v-if="form.hasApiKey"
                        type="button"
                        class="shrink-0 cursor-pointer border-0 bg-transparent px-1 text-xs text-[#6E6E73] hover:text-[#1D1D1F]"
                        @click="cancelReplaceKey"
                      >
                        取消
                      </button>
                    </div>
                  </FormItem>
                </Col>
              </Row>
              <Row :gutter="16">
                <Col :span="12">
                  <FormItem
                    label="深度思考模型（可选，同 Key 双档）"
                    extra="用于官网背调、护价议价与经营诊断；留空默认复用主模型。"
                  >
                    <Input v-model:value="form.deepModel" placeholder="如 deepseek-reasoner / qwen-max" />
                  </FormItem>
                </Col>
                <Col :span="12">
                  <FormItem
                    label="向量模型（语义检索，可留空）"
                    extra="填写后支持换说法命中知识库，改后去知识库点「建立语义索引」。"
                  >
                    <Input v-model:value="form.embeddingModel" placeholder="text-embedding-v3" />
                  </FormItem>
                </Col>
              </Row>
            </Col>
          </Row>
        </div>
      </Form>
    </Card>

    <Card title="AI 回复记录" :bordered="false" class="mt-4">
      <template #extra><Button size="small" @click="loadLogs">刷新</Button></template>
      <Table
        :columns="logColumns"
        :data-source="logs"
        :loading="logLoading"
        row-key="id"
        size="small"
        :pagination="{ current: logPage, pageSize: 10, total: logTotal, onChange: (p: number) => { logPage = p; loadLogs(); } }"
      >
        <template #bodyCell="{ column, record }">
          <template v-if="column.key === 'time'">{{ fmtDateTime(record.createTime) }}</template>
          <template v-else-if="column.key === 'channel'">{{ record.channel === 'mail' ? '邮件' : 'WhatsApp' }}</template>
          <template v-else-if="column.key === 'status'">
            <Tag :color="STATUS[record.status]?.color">{{ STATUS[record.status]?.label }}</Tag>
          </template>
          <template v-else-if="column.key === 'reason'">
            <span v-if="record.reason">{{ DRAFT_REASON[record.reason] ?? record.reason }}</span>
            <span v-if="record.reasonDetail" class="text-gray-500">（{{ record.reasonDetail }}）</span>
          </template>
          <template v-else-if="column.key === 'content'">
            <div class="line-clamp-2 whitespace-pre-wrap text-sm">{{ record.content || '—' }}</div>
          </template>
          <template v-else-if="column.key === 'tokens'">
            <span class="text-xs text-gray-500">{{ (record.promptTokens || 0) + (record.completionTokens || 0) }}</span>
          </template>
        </template>
        <template #emptyText>还没有 AI 回复记录</template>
      </Table>
    </Card>
  </Page>
</template>
