<script lang="ts" setup>
/**
 * 步骤 1 · 知识库：
 * 上方是企业名片卡（名称、行业、官网、简介，Apple Sheet 弹窗编辑）；
 * 下方分段切换「资料文件」与「文字条目」，支持按文件类型胶囊筛选、上传学习及语义状态展示。
 */
import type { AgentApi } from '#/api/channel/agent';

import { computed, defineAsyncComponent, onMounted, reactive, ref } from 'vue';
import { useRouter } from 'vue-router';

import { IconifyIcon } from '@vben/icons';

import {
  Button,
  Dropdown,
  Input,
  Menu,
  MenuItem,
  message,
  Modal,
  Pagination,
  Table,
  Textarea,
  Tooltip,
  Upload,
} from 'ant-design-vue';

import {
  deleteKnowledgeFile,
  getKnowledgeFiles,
  relearnKnowledgeFile,
  uploadKnowledgeFile,
} from '#/api/channel/agent';
import { bootstrapWebsiteKnowledge, saveKnowledge } from '#/api/channel/ai';
import { fmtDateTime } from '#/utils/datetime';

import {
  clone,
  refreshAgentReadiness,
  sharedReadiness,
  useAgentSettings,
} from './use-settings';

const TextKnowledge = defineAsyncComponent(
  () => import('#/views/cgch/agent/knowledge/index.vue'),
);

const router = useRouter();
const { settings, load, save } = useAgentSettings();
const websiteUrl = ref('');
const bootstrappingSite = ref(false);
const siteInputRef = ref<any>();
const insertingTplKey = ref<string | null>(null);

const QUICK_TEMPLATES = [
  {
    key: 'factory',
    label: '工厂实力与认证模板',
    title: '工厂实力与资质认证',
    category: 'certificate',
    content:
      '【公司定位】专业外贸源头工厂，支持 OEM/ODM 定制。\n【产能与认证】月产能 [待填]，通过 ISO9001 / CE / RoHS（按实际修改）。\n【核心优势】自主研发、品控严格、支持验厂与视频看厂。',
  },
  {
    key: 'moq',
    label: '主营产品与 MOQ 模板',
    title: '主营产品与起订量(MOQ)',
    category: 'product',
    content:
      '【主营产品】[填写 2-3 个主打品类]\n【起订量 MOQ】常规款 100 件起订，定制 Logo/包装 500 件起订（按实际修改）。\n【阶梯报价】请提供采购数量与目的港，我们 24 小时内给到正式 FOB/CIF 报价单。',
  },
  {
    key: 'terms',
    label: '样品、交期与付款模板',
    title: '样品、交期与付款条款',
    category: 'price',
    content:
      '【样品政策】支持寄样，样品费 3-5 天发出，大货下单满额可抵扣样品费。\n【生产交期】常规 15-20 个工作日。\n【付款方式】首单 T/T 30% 定金 + 70% 发货前付清，不接 OA 账期。',
  },
  {
    key: 'faq',
    label: '常见异议话术模板',
    title: '海外买家常见问题(FAQ)',
    category: 'other',
    content:
      'Q: 价格太贵能便宜吗？\nA: 价格与采购数量和工艺要求直接相关，请告知您的目标数量与包装需求，我为您核算最优阶梯价。\nQ: 可以先试小单吗？\nA: 欢迎试单，我们支持先发样品确认品质。',
  },
];

async function runWebsiteBootstrap() {
  if (bootstrappingSite.value) return;
  const url = websiteUrl.value.trim();
  if (!url) {
    // AI-02：空值时原来直接 return，用户点了没反应；现在明确提示并聚焦输入框
    message.warning('请先填写公司官网链接（例如 https://yourfactory.com）；没有官网也可以点下方模板先填资料');
    siteInputRef.value?.focus?.();
    return;
  }
  bootstrappingSite.value = true;
  try {
    const res = await bootstrapWebsiteKnowledge(url);
    message.success(
      `已抓取 ${res.pages} 个页面，自动提炼 ${res.created} 份基础资料写入知识库`,
    );
    websiteUrl.value = '';
    await refreshAgentReadiness();
  } finally {
    bootstrappingSite.value = false;
  }
}

async function insertQuickTemplate(tpl: (typeof QUICK_TEMPLATES)[number]) {
  if (insertingTplKey.value) return;
  insertingTplKey.value = tpl.key;
  try {
    await saveKnowledge({
      type: 'company',
      category: tpl.category,
      title: tpl.title,
      content: tpl.content,
      enabled: true,
    });
    message.success(`已写入「${tpl.title}」，可在下方「文字条目」随时补充数字`);
    await refreshAgentReadiness();
  } finally {
    insertingTplKey.value = null;
  }
}
const view = ref<'files' | 'text'>('files');
const files = ref<AgentApi.KnowledgeFile[]>([]);
const loading = ref(true);
const loadFailed = ref(false);
let fileLoadVersion = 0;
const uploading = ref(0);
const draggingFile = ref(false);
const keyword = ref('');
const kind = ref('');
const page = reactive({ no: 1, size: 20 });

const KINDS = [
  { value: '', label: '全部' },
  { value: 'pdf', label: 'PDF', ext: ['pdf'] },
  { value: 'word', label: 'Word', ext: ['doc', 'docx', 'rtf'] },
  { value: 'excel', label: '表格', ext: ['xls', 'xlsx', 'csv'] },
  { value: 'ppt', label: '演示', ext: ['ppt', 'pptx'] },
  { value: 'text', label: '文本', ext: ['txt', 'md', 'html', 'htm'] },
];

const ICON: Record<string, { bg: string; color: string; letter: string }> = {
  pdf: { bg: '#FFF1EC', color: '#EA580C', letter: 'PDF' },
  word: { bg: '#E8F2FF', color: '#007AFF', letter: 'DOC' },
  excel: { bg: '#EAF9EE', color: '#1F9D4C', letter: 'XLS' },
  ppt: { bg: '#FFF4E0', color: '#D97706', letter: 'PPT' },
  text: { bg: '#F2F3F7', color: '#6E6E73', letter: 'TXT' },
};

const kindOf = (ext: string) =>
  KINDS.find((k) => k.ext?.includes((ext || '').toLowerCase()))?.value ||
  'text';

const filtered = computed(() =>
  files.value.filter(
    (f) =>
      (!keyword.value ||
        f.name.toLowerCase().includes(keyword.value.toLowerCase())) &&
      (!kind.value || kindOf(f.fileType) === kind.value),
  ),
);
const paged = computed(() =>
  filtered.value.slice((page.no - 1) * page.size, page.no * page.size),
);

const columns = [
  { title: '资料文件', key: 'name' },
  { title: '上传日期', key: 'createTime', width: 125 },
  { title: 'AI 学习状态', key: 'status', width: 155 },
  { title: '操作', key: 'action', width: 68, align: 'right' as const },
];

async function loadFiles() {
  const version = ++fileLoadVersion;
  loading.value = true;
  loadFailed.value = false;
  try {
    const result = await getKnowledgeFiles();
    if (version !== fileLoadVersion) return;
    files.value = result;
    page.no = Math.min(
      page.no,
      Math.max(1, Math.ceil(filtered.value.length / page.size)),
    );
  } catch {
    if (version === fileLoadVersion) loadFailed.value = true;
  } finally {
    if (version === fileLoadVersion) loading.value = false;
  }
}

function onDropFiles(e: DragEvent) {
  draggingFile.value = false;
  const dropped = [...(e.dataTransfer?.files ?? [])];
  for (const f of dropped) {
    void beforeUpload(f);
  }
}

async function beforeUpload(file: File) {
  if (file.size === 0) {
    message.warning(`${file.name} 是空文件，请选择有内容的资料`);
    return false;
  }
  if (file.size > 20 * 1024 * 1024) {
    message.warning(`${file.name} 超过 20MB，请拆分后上传`);
    return false;
  }
  uploading.value++;
  try {
    const f = await uploadKnowledgeFile(file);
    if (f.status === 'failed')
      message.warning(`${f.name}：${f.errorMsg || '学习失败'}`);
    else if (f.status === 'done')
      message.success(`${f.name} 学习完成，拆成 ${f.chunks} 段资料`);
    else message.info(`${f.name} 正在学习`);
    await loadFiles();
    await refreshAgentReadiness();
  } catch {
    // 请求层已提示上传失败
  } finally {
    uploading.value--;
  }
  return false;
}

const uploadRef = ref<InstanceType<typeof Upload>>();
function pickFiles() {
  const root = uploadRef.value?.$el as HTMLElement | undefined;
  root?.querySelector<HTMLInputElement>('input[type="file"]')?.click();
}

async function onMenu(f: AgentApi.KnowledgeFile, key: string) {
  if (key === 'download') window.open(f.url, '_blank');
  if (key === 'relearn') {
    const r = await relearnKnowledgeFile(f.id);
    if (r.status === 'failed') message.warning(r.errorMsg || '学习失败');
    else message.success('已重新解析学习');
    await loadFiles();
    await refreshAgentReadiness();
  }
  if (key === 'delete') {
    Modal.confirm({
      title: `删除「${f.name}」？`,
      content: '删除后 AI 不再使用这份资料回答客户。',
      okType: 'danger',
      okText: '删除',
      cancelText: '取消',
      onOk: async () => {
        await deleteKnowledgeFile(f.id);
        message.success('已删除');
        await loadFiles();
    await refreshAgentReadiness();
      },
    });
  }
}

// ===== 企业信息 =====
const companyOpen = ref(false);
const companyForm = ref<AgentApi.Company>({
  name: '',
  industry: '',
  website: '',
  intro: '',
});
const company = computed(() => settings.value?.company);

function editCompany() {
  companyForm.value = clone(
    company.value ?? { name: '', industry: '', website: '', intro: '' },
  );
  companyOpen.value = true;
}

async function saveCompany() {
  await save({ company: companyForm.value });
  companyOpen.value = false;
}

onMounted(() => {
  load().catch(() => {});
  loadFiles();
});
</script>

<template>
  <div class="kb">
    <header class="kb__head">
      <div>
        <h2 class="kb__title">第 2 步 · 喂企业资料</h2>
        <p class="kb__sub">
          贴入公司官网 30 秒自动建库，或一键填入模板 / 拖拽上传 PDF 目录与报价单，让「{{ sharedReadiness.activeRoleTitle }}」真正懂你的业务
        </p>
      </div>
    </header>

    <!-- 小白极速建库卡：30 秒官网抓取 + 4 份外贸模板一键填 -->
    <section class="rounded-2xl bg-white p-4 shadow-[0_1px_2px_rgba(0,0,0,0.03)] ring-1 ring-black/[0.06]">
      <div class="mb-2.5 flex flex-wrap items-center justify-between gap-2">
        <span class="inline-flex items-center gap-1.5 text-[13px] font-bold text-[#1D1D1F]">
          <IconifyIcon icon="lucide:sparkles" class="size-4 text-[#0071E3]" />
          <span>小白极速喂资料（推荐）</span>
        </span>
        <span class="text-[11.5px] text-[#636366] tabular-nums">
          当前已有 {{ sharedReadiness.knowledgeCount }} 份资料生效
        </span>
      </div>
      <div class="kb__site-bar">
        <IconifyIcon icon="lucide:globe" class="size-4 shrink-0 text-[#0071E3]" />
        <Input
          ref="siteInputRef"
          v-model:value="websiteUrl"
          :bordered="false"
          size="small"
          class="min-w-[160px] flex-1 !px-1 text-[12.5px]"
          placeholder="贴入公司官网 / 独立站链接（如 https://yourfactory.com），30 秒自动提取 4 份资料"
          :disabled="bootstrappingSite"
          @press-enter="runWebsiteBootstrap"
        />
        <button
          type="button"
          class="kb__site-btn shrink-0"
          :disabled="bootstrappingSite"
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
      <div class="mt-2.5 flex flex-wrap items-center gap-1.5">
        <span class="text-[11.5px] text-[#636366]">没有官网？点一下先填模板：</span>
        <button
          v-for="tpl in QUICK_TEMPLATES"
          :key="tpl.key"
          type="button"
          class="kb__tpl-pill"
          :disabled="insertingTplKey === tpl.key"
          @click="insertQuickTemplate(tpl)"
        >
          <IconifyIcon icon="lucide:file-plus-2" class="size-3" />
          <span>{{ insertingTplKey === tpl.key ? '写入中…' : tpl.label }}</span>
        </button>
      </div>
    </section>

    <!-- 企业基础信息名片 -->
    <div class="kb__company">
      <div class="kb__company-icon">
        <IconifyIcon icon="lucide:building-2" class="size-5" />
      </div>
      <div class="min-w-0 flex-1">
        <template v-if="company?.name || company?.intro">
          <div class="flex flex-wrap items-center justify-between gap-2">
            <div class="flex flex-wrap items-center gap-2">
              <span class="text-[15.5px] font-bold text-[#1D1D1F]">
                {{ company.name || '未填写公司名称' }}
              </span>
              <span v-if="company.industry" class="ap-crm-pill ap-crm-pill--blue">
                {{ company.industry }}
              </span>
              <a
                v-if="company.website"
                :href="company.website"
                target="_blank"
                rel="noopener noreferrer"
                class="kb__web-chip"
              >
                <IconifyIcon icon="lucide:globe" class="size-3" />
                <span>{{ company.website }}</span>
                <IconifyIcon icon="lucide:arrow-up-right" class="size-3" />
              </a>
            </div>
            <button type="button" class="kb__edit" @click="editCompany">
              <IconifyIcon icon="lucide:pencil" class="size-3" />
              <span>编辑企业资料</span>
            </button>
          </div>
          <Tooltip
            v-if="company.intro"
            :title="company.intro"
            placement="bottomLeft"
            :overlay-style="{ maxWidth: '560px' }"
          >
            <p class="kb__intro">{{ company.intro }}</p>
          </Tooltip>
        </template>

        <div v-else class="flex flex-wrap items-center justify-between gap-3">
          <div>
            <div class="text-[14.5px] font-semibold text-[#1D1D1F]">
              完善企业基础信息
            </div>
            <div class="mt-0.5 text-xs text-[#6E6E73]">
              填写公司名称、所属行业、官网与主营优势简介，AI 将以企业代表身份自然介绍
            </div>
          </div>
          <Button type="primary" shape="round" size="small" @click="editCompany">
            填写企业信息
          </Button>
        </div>
      </div>
    </div>

    <!-- 资料文件 / 文字条目主面板 -->
    <div class="kb__panel">
      <div class="kb__bar">
        <div class="kb__seg">
          <button
            type="button"
            :class="{ on: view === 'files' }"
            @click="view = 'files'"
          >
            <IconifyIcon icon="lucide:files" class="size-3.5" />
            <span>资料文件</span>
            <small v-if="files.length">{{ files.length }}</small>
          </button>
          <button
            type="button"
            :class="{ on: view === 'text' }"
            @click="view = 'text'"
          >
            <IconifyIcon icon="lucide:file-text" class="size-3.5" />
            <span>文字条目</span>
          </button>
        </div>

        <template v-if="view === 'files'">
          <div class="kb__search-wrap">
            <IconifyIcon icon="lucide:search" class="size-3.5 text-[#8E8E93]" />
            <input
              v-model="keyword"
              type="text"
              placeholder="搜索文件名称…"
              @input="page.no = 1"
            />
            <button
              v-if="keyword"
              type="button"
              class="kb__clear"
              @click="
                keyword = '';
                page.no = 1;
              "
            >
              <IconifyIcon icon="lucide:x" class="size-3" />
            </button>
          </div>

          <div class="flex-1"></div>

          <div class="kb__kinds">
            <button
              v-for="k in KINDS"
              :key="k.value"
              type="button"
              :class="{ on: kind === k.value }"
              @click="
                kind = k.value;
                page.no = 1;
              "
            >
              {{ k.label }}
            </button>
          </div>

          <Upload
            ref="uploadRef"
            class="kb__upload-hidden"
            :show-upload-list="false"
            :open-file-dialog-on-click="false"
            multiple
            :before-upload="beforeUpload"
            accept=".pdf,.doc,.docx,.xls,.xlsx,.csv,.ppt,.pptx,.txt,.md,.html,.htm,.rtf"
          />
          <button
            type="button"
            class="kb__upload-btn"
            :disabled="uploading > 0"
            @click="pickFiles"
          >
            <IconifyIcon
              :icon="uploading > 0 ? 'lucide:loader-2' : 'lucide:upload'"
              class="size-4"
              :class="{ 'animate-spin': uploading > 0 }"
            />
            <span>{{ uploading > 0 ? '正在学习…' : '上传资料' }}</span>
          </button>
        </template>
      </div>

      <template v-if="view === 'files'">
        <div v-if="loadFailed" class="kb__err">
          <span>资料列表加载失败</span>
          <Button size="small" @click="loadFiles">重试</Button>
        </div>

        <!-- 空状态上传引导卡（支持点击或真实拖拽上传） -->
        <button
          v-if="!loading && paged.length === 0 && !keyword.trim() && !kind"
          type="button"
          class="kb__dropzone"
          :class="{ 'is-dragging': draggingFile }"
          @click="pickFiles"
          @dragover.prevent="draggingFile = true"
          @dragleave.prevent="draggingFile = false"
          @drop.prevent="onDropFiles"
        >
          <div class="kb__drop-orb">
            <IconifyIcon icon="lucide:cloud-upload" class="size-6" />
          </div>
          <div class="text-[14.5px] font-semibold text-[#1D1D1F]">
            点击或直接拖拽产品目录、报价表或 FAQ 文档到此
          </div>
          <div class="mt-1 text-xs text-[#636366]">
            支持 PDF、Word、Excel、CSV、PPT、Markdown、TXT（单文件不超过 20MB，上传后自动切片学习）
          </div>
        </button>

        <template v-else>
          <Table
            :columns="columns"
            :data-source="paged"
            :loading="loading"
            :pagination="false"
            row-key="id"
            size="middle"
          >
            <template #bodyCell="{ column, record }">
              <div
                v-if="column.key === 'name'"
                class="flex min-w-0 items-center gap-3"
              >
                <span
                  class="kb__icon"
                  :style="{
                    background: ICON[kindOf(record.fileType)]!.bg,
                    color: ICON[kindOf(record.fileType)]!.color,
                  }"
                >
                  {{ ICON[kindOf(record.fileType)]!.letter }}
                </span>
                <div class="min-w-0">
                  <div class="truncate font-medium text-[#1D1D1F]">
                    {{ record.name }}
                  </div>
                  <div
                    v-if="record.chunks"
                    class="text-[11px] text-[#8E8E93]"
                  >
                    已切分 {{ record.chunks }} 段知识切片
                  </div>
                </div>
              </div>

              <template v-else-if="column.key === 'createTime'">
                <span class="text-xs text-[#6E6E73]">
                  {{ fmtDateTime(record.createTime, 'YYYY-MM-DD') }}
                </span>
              </template>

              <template v-else-if="column.key === 'status'">
                <span
                  v-if="record.status === 'done'"
                  class="ap-crm-pill ap-crm-pill--green"
                >
                  ● 学习完成
                </span>
                <Tooltip
                  v-else-if="record.status === 'failed'"
                  :title="record.errorMsg || '文件解析失败'"
                >
                  <span class="ap-crm-pill ap-crm-pill--red cursor-help">
                    ● 学习失败
                  </span>
                </Tooltip>
                <span v-else class="ap-crm-pill ap-crm-pill--amber">
                  ● 解析学习中
                </span>
              </template>

              <template v-else-if="column.key === 'action'">
                <Dropdown :trigger="['click']" placement="bottomRight">
                  <button type="button" class="kb__more-btn" aria-label="更多操作">
                    <IconifyIcon icon="lucide:ellipsis" class="size-4" />
                  </button>
                  <template #overlay>
                    <Menu
                      @click="({ key }: any) => onMenu(record as any, String(key))"
                    >
                      <MenuItem key="download">下载原文件</MenuItem>
                      <MenuItem key="relearn">重新解析学习</MenuItem>
                      <MenuItem key="delete" danger>删除资料</MenuItem>
                    </Menu>
                  </template>
                </Dropdown>
              </template>
            </template>
            <template #emptyText>
              {{
                loading
                  ? '正在加载资料…'
                  : loadFailed
                    ? '资料列表加载失败，请刷新重试'
                    : keyword.trim()
                      ? `没有找到与“${keyword.trim()}”匹配的资料`
                      : kind
                        ? '当前类型下还没有资料'
                        : '还没有资料，上传产品目录、FAQ、报价规则等文件，AI 就能据此回答客户'
              }}
            </template>
          </Table>

          <div
            v-if="filtered.length > 0"
            class="mt-4 flex flex-wrap items-center justify-between gap-2 text-xs text-[#86868B]"
          >
            <span>共 {{ filtered.length }} 份资料文件</span>
            <Pagination
              v-model:current="page.no"
              v-model:page-size="page.size"
              :total="filtered.length"
              show-size-changer
              size="small"
            />
          </div>
        </template>
      </template>

      <div v-else class="kb__text">
        <TextKnowledge />
      </div>
    </div>

    <!-- 底部向导流转 -->
    <div class="flex items-center justify-between rounded-2xl bg-white px-4 py-3 shadow-[0_1px_2px_rgba(0,0,0,0.03)] ring-1 ring-black/[0.05]">
      <span class="text-[12.5px] text-[#636366]">
        {{
          sharedReadiness.knowledgeCount > 0
            ? `已喂入 ${sharedReadiness.knowledgeCount} 份资料，可以进入最后一步设安全底线并正式上岗`
            : '请先通过官网建库、模板或上传至少 1 份资料，再进入上岗步骤'
        }}
      </span>
      <button
        type="button"
        class="kb__site-btn shrink-0"
        @click="router.replace({ query: { tab: 'safety' } })"
      >
        <span>下一步：设底线并上岗</span>
        <IconifyIcon icon="lucide:arrow-right" class="size-3.5" />
      </button>
    </div>

    <!-- 企业信息弹窗（Apple Sheet） -->
    <Modal
      v-model:open="companyOpen"
      title="编辑企业信息"
      :width="560"
      ok-text="保存信息"
      cancel-text="取消"
      wrap-class-name="ap-modal-sheet"
      @ok="saveCompany"
    >
      <div class="ap-sheet-lead">
        <span class="ap-sheet-icon">
          <IconifyIcon icon="lucide:building-2" class="size-5" />
        </span>
        <div class="ap-sheet-subtitle">
          企业名称与简介将作为常驻背景上下文注入每次对话，建议用英文准确描述主营优势。
        </div>
      </div>

      <div class="ap-sheet-body">
        <div class="ap-sheet-field">
          <div class="ap-sheet-label"><span>公司名称</span></div>
          <Input
            v-model:value="companyForm.name"
            :maxlength="200"
            placeholder="例如：Dongguan CGCH Technology Co., Ltd."
          />
        </div>
        <div class="grid grid-cols-1 gap-3 sm:grid-cols-2">
          <div class="ap-sheet-field">
            <div class="ap-sheet-label"><span>所属行业</span></div>
            <Input
              v-model:value="companyForm.industry"
              :maxlength="100"
              placeholder="例如：消费电子 (Consumer Electronics)"
            />
          </div>
          <div class="ap-sheet-field">
            <div class="ap-sheet-label">
              <span>企业官网</span>
              <span class="ap-sheet-optional">选填</span>
            </div>
            <Input
              v-model:value="companyForm.website"
              :maxlength="300"
              placeholder="https://"
            />
          </div>
        </div>
        <div class="ap-sheet-field">
          <div class="ap-sheet-label">
            <span>企业简介与核心优势</span>
            <span class="ap-sheet-optional">推荐英文</span>
          </div>
          <Textarea
            v-model:value="companyForm.intro"
            :rows="5"
            :maxlength="3000"
            show-count
            placeholder="主营产品、工厂规模、认证体系、主要出口市场等，AI 会直接引用回应买家…"
          />
        </div>
      </div>
    </Modal>
  </div>
</template>

<style scoped>
.kb {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.kb__head {
  padding: 2px 2px 0;
}

.kb__title {
  margin: 0;
  font-size: 22px;
  font-weight: 700;
  color: #1d1d1f;
  letter-spacing: -0.015em;
}

.kb__sub {
  margin: 4px 0 0;
  font-size: 13px;
  color: #6e6e73;
}

.kb__company {
  display: flex;
  gap: 14px;
  align-items: flex-start;
  padding: 18px 20px;
  background: #fff;
  border-radius: 18px;
  box-shadow: var(--ap-shadow-rest);
}

.kb__company-icon {
  display: grid;
  flex: none;
  place-items: center;
  width: 44px;
  height: 44px;
  color: #007aff;
  background: linear-gradient(180deg, #eef6ff 0%, #dfeeff 100%);
  border-radius: 13px;
  box-shadow: inset 0 0 0 0.5px rgb(0 122 255 / 14%);
}

.kb__web-chip {
  display: inline-flex;
  gap: 4px;
  align-items: center;
  height: 22px;
  padding: 0 8px;
  font-size: 11.5px;
  color: #007aff;
  text-decoration: none;
  background: #f2f7ff;
  border-radius: 999px;
}

.kb__edit {
  display: inline-flex;
  gap: 5px;
  align-items: center;
  height: 28px;
  padding: 0 11px;
  font-size: 12px;
  font-weight: 600;
  color: #3a3a3c;
  cursor: pointer;
  background: #f2f3f7;
  border: 0;
  border-radius: 999px;
  transition:
    background-color var(--ap-dur-fast),
    color var(--ap-dur-fast);
}

.kb__edit:hover {
  color: #007aff;
  background: #e8f2ff;
}

.kb__intro {
  display: -webkit-box;
  margin: 6px 0 0;
  overflow: hidden;
  -webkit-line-clamp: 2;
  font-size: 12.5px;
  line-height: 1.55;
  color: #6e6e73;
  -webkit-box-orient: vertical;
}

.kb__panel {
  padding: 18px 20px;
  background: #fff;
  border-radius: 18px;
  box-shadow: var(--ap-shadow-rest);
}

.kb__bar {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
  align-items: center;
  margin-bottom: 14px;
}

.kb__seg {
  display: inline-flex;
  gap: 2px;
  padding: 3px;
  background: #f2f3f7;
  border-radius: 10px;
}

.kb__seg button {
  display: inline-flex;
  gap: 5px;
  align-items: center;
  height: 30px;
  padding: 0 12px;
  font-size: 12.5px;
  font-weight: 500;
  color: #6e6e73;
  cursor: pointer;
  background: transparent;
  border: 0;
  border-radius: 8px;
  transition: all var(--ap-dur-fast);
}

.kb__seg button small {
  padding: 0 5px;
  font-size: 11px;
  font-variant-numeric: tabular-nums;
  background: rgb(0 0 0 / 6%);
  border-radius: 999px;
}

.kb__seg button.on {
  font-weight: 600;
  color: #1d1d1f;
  background: #fff;
  box-shadow: 0 1px 4px rgb(0 0 0 / 8%);
}

.kb__search-wrap {
  display: flex;
  gap: 6px;
  align-items: center;
  width: 200px;
  height: 34px;
  padding: 0 11px;
  background: #f2f3f7;
  border-radius: 10px;
}

.kb__search-wrap input {
  flex: 1;
  min-width: 0;
  font-size: 12.5px;
  color: #1d1d1f;
  background: transparent;
  border: 0;
  outline: none;
}

.kb__clear {
  display: grid;
  place-items: center;
  width: 16px;
  height: 16px;
  color: #fff;
  cursor: pointer;
  background: #c7c7cc;
  border: 0;
  border-radius: 50%;
}

.kb__kinds {
  display: inline-flex;
  flex-wrap: wrap;
  gap: 4px;
}

.kb__kinds button {
  height: 28px;
  padding: 0 10px;
  font-size: 12px;
  font-weight: 500;
  color: #6e6e73;
  cursor: pointer;
  background: #f5f6fa;
  border: 0;
  border-radius: 999px;
  transition: all var(--ap-dur-fast);
}

.kb__kinds button:hover:not(.on) {
  color: #1d1d1f;
  background: #ebedf3;
}

.kb__kinds button.on {
  font-weight: 600;
  color: #007aff;
  background: #e8f2ff;
}

.kb__upload-hidden {
  display: none;
}

.kb__upload-btn {
  display: inline-flex;
  gap: 6px;
  align-items: center;
  height: 34px;
  padding: 0 15px;
  font-size: 13px;
  font-weight: 600;
  color: #fff;
  cursor: pointer;
  background: #0071e3;
  border: 0;
  border-radius: 999px;
  box-shadow: 0 2px 8px rgb(0 113 227 / 24%);
  transition:
    background-color 160ms cubic-bezier(0.16, 1, 0.3, 1),
    transform 140ms cubic-bezier(0.16, 1, 0.3, 1);
}

.kb__upload-btn:hover:not(:disabled) {
  background: #0066cc;
}

.kb__upload-btn:active:not(:disabled) {
  transform: scale(0.97);
}

.kb__err {
  display: flex;
  gap: 10px;
  align-items: center;
  padding: 10px 14px;
  margin-bottom: 12px;
  font-size: 13px;
  color: #d70015;
  background: #ffeceb;
  border-radius: 12px;
}

.kb__dropzone {
  display: flex;
  flex-direction: column;
  align-items: center;
  width: 100%;
  padding: 40px 24px;
  text-align: center;
  cursor: pointer;
  background: #f8f9fc;
  border: 1.5px dashed #d1d5db;
  border-radius: 16px;
  transition:
    border-color 160ms cubic-bezier(0.16, 1, 0.3, 1),
    background-color 160ms cubic-bezier(0.16, 1, 0.3, 1);
}

.kb__dropzone.is-dragging {
  background: #eef5ff;
  border-color: #0071e3;
}

.kb__dropzone:hover {
  background: #f2f7ff;
  border-color: #0071e3;
}

.kb__drop-orb {
  display: grid;
  place-items: center;
  width: 48px;
  height: 48px;
  margin-bottom: 12px;
  color: #007aff;
  background: #e8f2ff;
  border-radius: 14px;
}

.kb__icon {
  display: inline-flex;
  flex: 0 0 34px;
  align-items: center;
  justify-content: center;
  height: 30px;
  font-size: 10px;
  font-weight: 800;
  letter-spacing: 0.02em;
  border-radius: 8px;
}

.kb__more-btn {
  display: inline-grid;
  place-items: center;
  width: 28px;
  height: 28px;
  color: #8e8e93;
  cursor: pointer;
  background: transparent;
  border: 0;
  border-radius: 8px;
  transition:
    background-color var(--ap-dur-fast),
    color var(--ap-dur-fast);
}

.kb__more-btn:hover {
  color: #1d1d1f;
  background: #f2f3f7;
}

.kb__site-bar {
  display: flex;
  gap: 8px;
  align-items: center;
  padding: 5px 5px 5px 12px;
  background: #f7f8fb;
  border: 0.5px solid rgb(60 60 67 / 12%);
  border-radius: 999px;
  transition:
    background-color 160ms ease,
    border-color 160ms ease,
    box-shadow 160ms ease;
}

.kb__site-bar:focus-within {
  background: #fff;
  border-color: #0071e3;
  box-shadow: 0 0 0 3px rgb(0 113 227 / 12%);
}

.kb__site-btn {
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

.kb__site-btn:hover:not(:disabled) {
  background: #0066cc;
}

.kb__site-btn:disabled {
  cursor: not-allowed;
  opacity: 0.45;
}

.kb__tpl-pill {
  display: inline-flex;
  gap: 4px;
  align-items: center;
  height: 26px;
  padding: 0 10px;
  font-size: 11.5px;
  font-weight: 500;
  color: #0071e3;
  white-space: nowrap;
  cursor: pointer;
  background: #eef5ff;
  border: 0;
  border-radius: 999px;
  transition: background-color 140ms ease;
}

.kb__tpl-pill:hover:not(:disabled) {
  background: #dbeafe;
}

.kb__tpl-pill:disabled {
  cursor: not-allowed;
  opacity: 0.5;
}
</style>
