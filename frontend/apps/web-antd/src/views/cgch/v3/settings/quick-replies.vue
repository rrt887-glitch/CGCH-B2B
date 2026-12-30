<script lang="ts" setup>
/**
 * 设置 → 话术库（原快捷回复升级版）：
 * 左侧分类导航（全部话术、各分类及计数、未分类、新建/重命名/删除分类），
 * 右侧话术模板列表（支持按标题/正文搜索、批量移动到分类、配套多附件上传/更换/移除、个人与全员可见范围）。
 */
import type { QuickReplyApi } from '#/api/channel/quick-reply';

import { computed, onMounted, reactive, ref } from 'vue';
import { useRoute } from 'vue-router';

import OutreachTemplates from './outreach-templates.vue';

import { useAccess } from '@vben/access';
import { IconifyIcon } from '@vben/icons';

import {
  Button,
  Dropdown,
  Input,
  InputNumber,
  Menu,
  MenuItem,
  message,
  Modal,
  Popconfirm,
  Radio,
  RadioGroup,
  Select,
  Spin,
  Table,
  Tag,
  Textarea,
  Tooltip,
} from 'ant-design-vue';

import { assistGenerateTemplate } from '#/api/channel/ai';
import {
  deleteQuickReply,
  deleteQuickReplyCategory,
  getQuickReplies,
  getQuickReplyCategories,
  moveQuickReplyCategory,
  saveQuickReply,
  saveQuickReplyCategory,
  uploadQuickReplyAttachment,
} from '#/api/channel/quick-reply';
import {
  refreshTenantAiHealth,
  useTenantAiStatus,
} from '#/components/apple/AiHealthBanner.vue';
import { useEscapeToClose } from '#/utils/modal-escape';
import {
  fileBadgeMeta,
  formatFileSize,
  MAX_SCRIPT_ATTACHMENTS,
  MAX_UPLOAD_ATTACHMENT_BYTES,
} from '#/views/cgch/channel/im/script-library-helper';

const { aiHealth } = useTenantAiStatus();
const route = useRoute();
const activeLibTab = ref<'outreach' | 'quick'>(
  route.query.tab === 'outreach' ? 'outreach' : 'quick',
);
const { hasAccessByCodes } = useAccess();
const canManage = computed(() =>
  hasAccessByCodes(['channel:quick-reply:manage']),
);
const canEdit = (r: QuickReplyApi.Item) =>
  r.scope === 'personal' || canManage.value;

type CategoryFilter = 'all' | 'uncategorized' | number;
const activeCat = ref<CategoryFilter>('all');
const scopeFilter = ref<'all' | 'enterprise' | 'personal'>('all');

const categories = ref<QuickReplyApi.Category[]>([]);
const totalCount = ref(0);
const uncategorizedCount = ref(0);

const rows = ref<QuickReplyApi.Item[]>([]);
const loading = ref(false);
const keyword = ref('');
const appliedKeyword = ref('');
const selectedIds = ref<number[]>([]);

const categoryNameMap = computed(() => {
  const m = new Map<number, string>();
  for (const c of categories.value) {
    if (c.id != null) m.set(c.id, c.name);
  }
  return m;
});

function categoryLabelOf(categoryId?: null | number) {
  if (!categoryId) return '未分类';
  return categoryNameMap.value.get(categoryId) || '未分类';
}

const filteredRows = computed(() => {
  if (scopeFilter.value === 'all') return rows.value;
  return rows.value.filter((r) => r.scope === scopeFilter.value);
});

const columns = computed(() => [
  { title: '标题', dataIndex: 'title', key: 'title', width: 210 },
  { title: '话术内容', dataIndex: 'content', key: 'content' },
  { title: '附件', key: 'attachments', width: 210 },
  { title: '可见范围', key: 'scope', width: 96 },
  { title: '操作', key: 'action', width: 165 },
]);

async function loadCategories() {
  try {
    const res = await getQuickReplyCategories();
    categories.value = res?.categories ?? [];
    totalCount.value = res?.totalCount ?? 0;
    uncategorizedCount.value = res?.uncategorizedCount ?? 0;
  } catch {
    // 后端尚未部署分类表时平滑回退：根据当前列表本地聚合未分类数量
    categories.value = [];
    totalCount.value = rows.value.length;
    uncategorizedCount.value = rows.value.filter((r) => !r.categoryId).length;
  }
}

async function loadList() {
  loading.value = true;
  try {
    const kw = keyword.value.trim() || undefined;
    const query: QuickReplyApi.ListQuery = { keyword: kw };
    if (activeCat.value === 'uncategorized') {
      query.uncategorized = true;
    } else if (typeof activeCat.value === 'number') {
      query.categoryId = activeCat.value;
    }
    rows.value = await getQuickReplies(query);
    appliedKeyword.value = keyword.value.trim();
    selectedIds.value = selectedIds.value.filter((id) =>
      rows.value.some((r) => r.id === id && canEdit(r)),
    );
  } finally {
    loading.value = false;
  }
}

async function reloadAll() {
  await Promise.all([loadList(), loadCategories()]);
}

function selectCategory(cat: CategoryFilter) {
  activeCat.value = cat;
  selectedIds.value = [];
  void loadList();
}

// ===== 分类新建 / 重命名 / 删除 =====
const catModalOpen = ref(false);
const catSaving = ref(false);
useEscapeToClose(catModalOpen, () => (catModalOpen.value = false));
const catForm = reactive<QuickReplyApi.Category>({
  id: undefined,
  name: '',
  description: '',
  sort: 0,
});

function openCatModal(cat?: QuickReplyApi.Category) {
  Object.assign(
    catForm,
    cat
      ? {
          id: cat.id,
          name: cat.name,
          description: cat.description || '',
          sort: cat.sort ?? 0,
        }
      : { id: undefined, name: '', description: '', sort: categories.value.length },
  );
  catModalOpen.value = true;
}

async function saveCategory() {
  const name = catForm.name.trim();
  if (!name) {
    message.warning('请填写分类名称');
    return;
  }
  const dup = categories.value.find(
    (c) =>
      c.name.trim().toLowerCase() === name.toLowerCase() &&
      c.id !== catForm.id,
  );
  if (dup) {
    message.warning(`分类「${name}」已存在`);
    return;
  }
  catSaving.value = true;
  try {
    const savedId = await saveQuickReplyCategory({
      id: catForm.id,
      name,
      description: catForm.description?.trim() || '',
      sort: catForm.sort ?? 0,
    });
    message.success(catForm.id ? '分类已更新' : '已新建分类');
    catModalOpen.value = false;
    await reloadAll();
    if (open.value && !form.categoryId && savedId) {
      form.categoryId = savedId;
    }
  } finally {
    catSaving.value = false;
  }
}

function confirmDeleteCategory(cat: QuickReplyApi.Category) {
  if (!cat.id) return;
  Modal.confirm({
    title: `删除分类「${cat.name}」？`,
    content: '删除分类不会删除里面的话术模板，原分类下的话术将自动归入「未分类」。',
    okText: '确认删除',
    okButtonProps: { danger: true },
    cancelText: '取消',
    onOk: async () => {
      await deleteQuickReplyCategory(cat.id!);
      if (activeCat.value === cat.id) {
        activeCat.value = 'all';
      }
      message.success('分类已删除，原话术已归入「未分类」');
      await reloadAll();
    },
  });
}

// ===== 移动分类（单条 / 批量） =====
async function handleMoveCategory(
  ids: number[],
  targetCategoryId: null | number,
) {
  if (!ids.length) return;
  await moveQuickReplyCategory(ids, targetCategoryId);
  const targetName = targetCategoryId
    ? categoryLabelOf(targetCategoryId)
    : '未分类';
  message.success(`已移动至「${targetName}」`);
  selectedIds.value = [];
  await reloadAll();
}

// ===== 新建 / 编辑话术模板（含配套多附件上传、更换、移除） =====
const open = ref(false);
const saving = ref(false);
useEscapeToClose(open, () => (open.value = false));

const form = reactive<{
  attachments: QuickReplyApi.Attachment[];
  categoryId: null | number;
  content: string;
  id?: number;
  scope: 'enterprise' | 'personal';
  sort?: number;
  title: string;
}>({
  id: undefined,
  categoryId: null,
  scope: 'personal',
  title: '',
  content: '',
  attachments: [],
  sort: 0,
});

const aiPrompt = ref('');
const aiGenerating = ref(false);
const uploadingCount = ref(0);
const dragOver = ref(false);
const fileInputRef = ref<HTMLInputElement>();
const replaceIndex = ref<null | number>(null);

function edit(r?: QuickReplyApi.Item) {
  const defaultScope = canManage.value ? 'enterprise' : 'personal';
  const defaultCat =
    typeof activeCat.value === 'number' ? activeCat.value : null;
  if (r) {
    form.id = r.id;
    form.categoryId =
      r.categoryId && categoryNameMap.value.has(r.categoryId)
        ? r.categoryId
        : null;
    form.scope = r.scope;
    form.title = r.title;
    form.content = r.content;
    form.attachments = (r.attachments || []).map((a) => ({ ...a }));
    form.sort = r.sort ?? 0;
  } else {
    form.id = undefined;
    form.categoryId = defaultCat;
    form.scope = defaultScope;
    form.title = '';
    form.content = '';
    form.attachments = [];
    form.sort = 0;
  }
  aiPrompt.value = '';
  open.value = true;
}

function duplicateAsPersonal(r: QuickReplyApi.Item) {
  form.id = undefined;
  form.categoryId =
    r.categoryId && categoryNameMap.value.has(r.categoryId)
      ? r.categoryId
      : null;
  form.scope = 'personal';
  form.title = `${r.title}（个人）`;
  form.content = r.content;
  form.attachments = (r.attachments || []).map((a) => ({ ...a }));
  form.sort = r.sort ?? 0;
  aiPrompt.value = '';
  open.value = true;
}

function insertVarToken(token: string) {
  if (!form.content && token === '{name}') {
    form.content = '您好，{name}！';
    return;
  }
  form.content = form.content
    ? `${form.content}${form.content.endsWith(' ') ? '' : ' '}${token}`
    : token;
}

async function generateByAi() {
  const hint = aiPrompt.value.trim() || form.title.trim();
  if (!hint) {
    message.warning('请先输入一句用途说明或填写标题');
    return;
  }
  aiGenerating.value = true;
  try {
    const res = await assistGenerateTemplate({
      kind: 'quick_reply',
      prompt: hint,
    });
    if (res.title && !form.title.trim()) form.title = res.title;
    if (res.content) form.content = res.content;
    message.success('✦ AI 已生成外贸话术（含 {name} 称呼变量）');
  } catch (e) {
    refreshTenantAiHealth(true);
    throw e;
  } finally {
    aiGenerating.value = false;
  }
}

function triggerPickFiles(idx: null | number = null) {
  replaceIndex.value = idx;
  if (fileInputRef.value) {
    fileInputRef.value.value = '';
    fileInputRef.value.multiple = idx === null;
    fileInputRef.value.click();
  }
}

async function handleSelectedFiles(fileList: File[]) {
  if (!fileList.length) return;
  const isReplace = replaceIndex.value !== null;
  const targetIdx = replaceIndex.value;
  replaceIndex.value = null;

  if (!isReplace && form.attachments.length >= MAX_SCRIPT_ATTACHMENTS) {
    message.warning(`单条话术最多添加 ${MAX_SCRIPT_ATTACHMENTS} 个附件`);
    return;
  }

  const slotsLeft = isReplace
    ? 1
    : MAX_SCRIPT_ATTACHMENTS - form.attachments.length;
  const toUpload = fileList.slice(0, slotsLeft);
  if (!isReplace && fileList.length > slotsLeft) {
    message.warning(
      `最多可添加 ${MAX_SCRIPT_ATTACHMENTS} 个附件，已截取前 ${slotsLeft} 个文件`,
    );
  }

  for (const file of toUpload) {
    if (file.size > MAX_UPLOAD_ATTACHMENT_BYTES) {
      message.warning(`「${file.name}」超过 25MB 上限，已跳过`);
      continue;
    }
    uploadingCount.value++;
    try {
      const uploaded = await uploadQuickReplyAttachment(file);
      if (isReplace && targetIdx !== null && form.attachments[targetIdx]) {
        form.attachments.splice(targetIdx, 1, uploaded);
        message.success(`已更换为「${uploaded.name}」`);
      } else {
        form.attachments.push(uploaded);
      }
    } finally {
      uploadingCount.value--;
    }
  }
}

function onFileInputChange(e: Event) {
  const input = e.target as HTMLInputElement;
  const files = [...(input.files ?? [])];
  void handleSelectedFiles(files);
}

function onDropFiles(e: DragEvent) {
  dragOver.value = false;
  const files = [...(e.dataTransfer?.files ?? [])];
  replaceIndex.value = null;
  void handleSelectedFiles(files);
}

function removeAttachment(idx: number) {
  form.attachments.splice(idx, 1);
}

async function save() {
  if (!form.title.trim() || !form.content.trim()) {
    message.warning('请填写话术标题和话术内容');
    return;
  }
  if (!form.categoryId) {
    message.warning('请选择所属话术分类（可点击上方「+ 新建分类」直接创建）');
    return;
  }
  if (uploadingCount.value > 0) {
    message.warning('附件正在上传中，请稍候保存');
    return;
  }
  saving.value = true;
  try {
    await saveQuickReply({
      id: form.id,
      categoryId: form.categoryId,
      scope: form.scope,
      title: form.title.trim(),
      content: form.content.trim(),
      attachments: form.attachments,
      sort: form.sort ?? 0,
    });
    message.success('话术已保存');
    open.value = false;
    await reloadAll();
  } finally {
    saving.value = false;
  }
}

async function remove(r: QuickReplyApi.Item) {
  await deleteQuickReply(r.id!);
  message.success('话术已删除');
  await reloadAll();
}

const categorySelectOptions = computed(() =>
  categories.value
    .filter((c) => c.id != null)
    .map((c) => ({ label: c.name, value: c.id! })),
);

const rowSelection = computed(() => ({
  selectedRowKeys: selectedIds.value,
  onChange: (keys: (number | string)[]) => {
    selectedIds.value = keys.map(Number);
  },
  getCheckboxProps: (record: QuickReplyApi.Item) => ({
    disabled: !canEdit(record),
  }),
}));

onMounted(reloadAll);
</script>

<template>
  <div class="sl-page rounded-2xl bg-white p-6">
    <!-- 顶部标题栏 -->
    <div class="mb-5 flex flex-wrap items-start justify-between gap-3">
      <div>
        <h2 class="m-0 text-[20px] font-bold tracking-tight text-[#1D1D1F]">
          话术库
        </h2>
        <p class="m-0 mt-1 text-[13px] text-[#6E6E73]">
          管理对外沟通的常用话术与配套文件，按场景分类组织；会话中支持按分类选用或输入
          <code class="rounded bg-[#F2F2F7] px-1.5 py-0.5 text-[12px] text-[#1D1D1F]">/关键词</code>
          调用，自动替换
          <code class="rounded bg-[#F2F2F7] px-1.5 py-0.5 text-[12px] text-[#1D1D1F]">{name}</code>
          客户称呼。
        </p>
      </div>
      <div class="flex items-center gap-2">
        <div
          class="inline-flex rounded-full border border-[#E5E5EA] bg-[#F5F5F7] p-0.5 text-[13px]"
        >
          <button
            type="button"
            class="cursor-pointer rounded-full border-0 px-3.5 py-1 font-medium transition"
            :class="
              activeLibTab === 'quick'
                ? 'bg-white text-[#1D1D1F] shadow-xs'
                : 'bg-transparent text-[#6E6E73] hover:text-[#1D1D1F]'
            "
            @click="activeLibTab = 'quick'"
          >
            常用话术
          </button>
          <button
            type="button"
            class="cursor-pointer rounded-full border-0 px-3.5 py-1 font-medium transition"
            :class="
              activeLibTab === 'outreach'
                ? 'bg-white text-[#0071E3] shadow-xs'
                : 'bg-transparent text-[#6E6E73] hover:text-[#1D1D1F]'
            "
            @click="activeLibTab = 'outreach'"
          >
            智能触达话术（7 轮）
          </button>
        </div>
        <Button v-if="activeLibTab === 'quick'" type="primary" shape="round" @click="edit()">
          <IconifyIcon icon="lucide:plus" class="mr-1 inline size-4 align-[-3px]" />
          添加话术
        </Button>
      </div>
    </div>

    <OutreachTemplates v-if="activeLibTab === 'outreach'" />

    <div v-else class="flex flex-col gap-5 lg:flex-row">
      <!-- 左侧：话术分类导航栏 -->
      <aside
        class="w-full shrink-0 rounded-2xl border border-solid border-[#E5E5EA] bg-[#F9F9FB] p-3 lg:w-56"
      >
        <div class="mb-2 flex items-center justify-between px-2">
          <span class="text-[12px] font-semibold text-[#6E6E73]">话术分类</span>
        </div>

        <div class="flex flex-col gap-0.5">
          <button
            type="button"
            class="sl-cat-item"
            :class="{ 'is-active': activeCat === 'all' }"
            @click="selectCategory('all')"
          >
            <IconifyIcon icon="lucide:layers" class="size-4 shrink-0 opacity-75" />
            <span class="min-w-0 flex-1 truncate text-left">全部话术</span>
            <span class="sl-cat-count">{{ totalCount }}</span>
          </button>

          <div
            v-for="cat in categories"
            :key="cat.id"
            class="group relative flex items-center"
          >
            <Tooltip :title="cat.description || undefined" placement="right">
              <button
                type="button"
                class="sl-cat-item w-full pr-7"
                :class="{ 'is-active': activeCat === cat.id }"
                @click="selectCategory(cat.id!)"
              >
                <IconifyIcon icon="lucide:folder" class="size-4 shrink-0 text-[#007AFF]/80" />
                <span class="min-w-0 flex-1 truncate text-left">{{ cat.name }}</span>
                <span class="sl-cat-count">{{ cat.count ?? 0 }}</span>
              </button>
            </Tooltip>
            <Dropdown v-if="canManage" :trigger="['click']">
              <button
                type="button"
                class="absolute right-1.5 grid size-5 cursor-pointer place-items-center rounded border-0 bg-transparent p-0 text-[#86868B] opacity-0 transition group-hover:opacity-100 focus:opacity-100 hover:bg-black/[0.06] hover:text-[#1D1D1F]"
                :aria-label="`管理分类 ${cat.name}`"
                @click.stop
              >
                <IconifyIcon icon="lucide:ellipsis" class="size-3.5" />
              </button>
              <template #overlay>
                <Menu>
                  <MenuItem key="rename" @click="openCatModal(cat)">
                    重命名 / 编辑描述
                  </MenuItem>
                  <MenuItem
                    key="delete"
                    danger
                    @click="confirmDeleteCategory(cat)"
                  >
                    删除分类
                  </MenuItem>
                </Menu>
              </template>
            </Dropdown>
          </div>

          <button
            type="button"
            class="sl-cat-item"
            :class="{ 'is-active': activeCat === 'uncategorized' }"
            @click="selectCategory('uncategorized')"
          >
            <IconifyIcon icon="lucide:inbox" class="size-4 shrink-0 opacity-65" />
            <span class="min-w-0 flex-1 truncate text-left">未分类</span>
            <span class="sl-cat-count">{{ uncategorizedCount }}</span>
          </button>
        </div>

        <div class="mt-3 border-0 border-t border-solid border-black/[0.06] pt-2.5">
          <button
            type="button"
            class="flex w-full cursor-pointer items-center gap-1.5 rounded-lg border-0 bg-transparent px-2.5 py-1.5 text-[13px] font-medium text-[#0071E3] transition hover:bg-[#007AFF]/10"
            @click="openCatModal()"
          >
            <IconifyIcon icon="lucide:plus" class="size-4" />
            <span>新建分类</span>
          </button>
        </div>
      </aside>

      <!-- 右侧：搜索筛选栏 + 话术模板表格 -->
      <div class="min-w-0 flex-1">
        <div class="mb-3 flex flex-wrap items-center justify-between gap-2.5">
          <div class="flex flex-wrap items-center gap-2">
            <Input
              v-model:value="keyword"
              allow-clear
              class="w-64"
              placeholder="搜索话术标题或内容"
              @press-enter="loadList"
              @change="(e: any) => !e.target.value && loadList()"
            >
              <template #prefix>
                <IconifyIcon icon="lucide:search" class="size-3.5 text-[#8E8E93]" />
              </template>
            </Input>

            <div class="inline-flex rounded-lg bg-[#F2F2F7] p-0.5 text-[12px]">
              <button
                v-for="opt in [
                  { key: 'all', label: '全部' },
                  { key: 'enterprise', label: '全员' },
                  { key: 'personal', label: '个人' },
                ]"
                :key="opt.key"
                type="button"
                class="cursor-pointer rounded-md border-0 px-2.5 py-1 text-[12px] font-medium transition"
                :class="
                  scopeFilter === opt.key
                    ? 'bg-white text-[#1D1D1F] shadow-sm'
                    : 'bg-transparent text-[#6E6E73] hover:text-[#1D1D1F]'
                "
                @click="scopeFilter = opt.key as any"
              >
                {{ opt.label }}
              </button>
            </div>
          </div>

          <div v-if="selectedIds.length > 0" class="flex items-center gap-2">
            <span class="text-[12.5px] text-[#6E6E73]">
              已选 <b>{{ selectedIds.length }}</b> 条
            </span>
            <Dropdown :trigger="['click']">
              <Button size="small">
                移动到分类
                <IconifyIcon icon="lucide:chevron-down" class="ml-1 inline size-3.5" />
              </Button>
              <template #overlay>
                <Menu>
                  <MenuItem
                    v-for="cat in categories"
                    :key="cat.id"
                    @click="handleMoveCategory(selectedIds, cat.id!)"
                  >
                    {{ cat.name }}
                  </MenuItem>
                  <MenuItem
                    key="uncat"
                    @click="handleMoveCategory(selectedIds, null)"
                  >
                    未分类
                  </MenuItem>
                </Menu>
              </template>
            </Dropdown>
          </div>
        </div>

        <Table
          :columns="columns"
          :data-source="filteredRows"
          :loading="loading"
          :row-selection="rowSelection"
          row-key="id"
          size="middle"
          :pagination="{ pageSize: 20, hideOnSinglePage: true, showTotal: (t: number) => `共 ${t} 条` }"
        >
          <template #bodyCell="{ column, record }">
            <template v-if="column.key === 'title'">
              <div class="font-semibold text-[#1D1D1F]">{{ record.title }}</div>
              <div class="mt-0.5 flex flex-wrap items-center gap-1 text-[11px] text-[#86868B]">
                <span>{{ categoryLabelOf(record.categoryId) }}</span>
                <span v-if="record.useCount">· 使用 {{ record.useCount }} 次</span>
              </div>
            </template>

            <template v-else-if="column.key === 'content'">
              <span class="line-clamp-2 whitespace-pre-wrap text-[13px] text-[#3A3A3C]">{{
                record.content
              }}</span>
            </template>

            <template v-else-if="column.key === 'attachments'">
              <div
                v-if="record.attachments?.length"
                class="flex items-center gap-1.5"
              >
                <span
                  class="inline-flex max-w-[156px] items-center gap-1.5 rounded-lg bg-[#F5F5F7] px-2 py-1 text-[12px] text-[#1D1D1F]"
                  :title="record.attachments.map((a: any) => a.name).join('、')"
                >
                  <span
                    class="rounded px-1 py-0.5 text-[10px] font-bold leading-none"
                    :style="{
                      background: fileBadgeMeta(
                        record.attachments[0].name,
                        record.attachments[0].mimeType,
                      ).bg,
                      color: fileBadgeMeta(
                        record.attachments[0].name,
                        record.attachments[0].mimeType,
                      ).color,
                    }"
                  >
                    {{
                      fileBadgeMeta(
                        record.attachments[0].name,
                        record.attachments[0].mimeType,
                      ).label
                    }}
                  </span>
                  <span class="truncate">{{ record.attachments[0].name }}</span>
                </span>
                <span
                  v-if="record.attachments.length > 1"
                  class="shrink-0 rounded-full bg-[#E8F2FF] px-1.5 py-0.5 text-[11px] font-semibold text-[#007AFF]"
                >
                  +{{ record.attachments.length - 1 }}
                </span>
              </div>
              <span v-else class="text-[#C7C7CC]">—</span>
            </template>

            <template v-else-if="column.key === 'scope'">
              <Tag :color="record.scope === 'enterprise' ? 'blue' : 'default'">
                {{ record.scope === 'enterprise' ? '全员' : '个人' }}
              </Tag>
            </template>

            <template v-else-if="column.key === 'action'">
              <div class="flex items-center gap-2.5">
                <template v-if="canEdit(record as any)">
                  <button
                    type="button"
                    class="cursor-pointer border-0 bg-transparent p-0 text-[13px] text-[#0071E3] hover:underline"
                    @click="edit(record as any)"
                  >
                    编辑
                  </button>
                  <Dropdown :trigger="['click']">
                    <button
                      type="button"
                      class="cursor-pointer border-0 bg-transparent p-0 text-[13px] text-[#6E6E73] hover:text-[#1D1D1F]"
                    >
                      移动
                    </button>
                    <template #overlay>
                      <Menu>
                        <MenuItem
                          v-for="cat in categories"
                          :key="cat.id"
                          @click="handleMoveCategory([record.id], cat.id!)"
                        >
                          移至「{{ cat.name }}」
                        </MenuItem>
                        <MenuItem
                          key="uncat"
                          @click="handleMoveCategory([record.id], null)"
                        >
                          移至「未分类」
                        </MenuItem>
                      </Menu>
                    </template>
                  </Dropdown>
                  <Popconfirm
                    title="删除这条话术模板？"
                    @confirm="remove(record as any)"
                  >
                    <button
                      type="button"
                      class="cursor-pointer border-0 bg-transparent p-0 text-[13px] text-[#FF3B30] hover:underline"
                    >
                      删除
                    </button>
                  </Popconfirm>
                </template>
                <template v-else>
                  <button
                    type="button"
                    class="cursor-pointer border-0 bg-transparent p-0 text-[12.5px] text-[#0071E3] hover:underline"
                    title="复制一份到个人话术中自行修改"
                    @click="duplicateAsPersonal(record as any)"
                  >
                    存为个人副本
                  </button>
                </template>
              </div>
            </template>
          </template>
          <template #emptyText>
            {{
              appliedKeyword
                ? `没有找到与“${appliedKeyword}”匹配的话术，可清空搜索查看全部`
                : '当前分类下还没有话术模板，点击右上角「添加话术」创建'
            }}
          </template>
        </Table>
      </div>
    </div>

    <!-- 新建 / 重命名分类弹窗 -->
    <Modal
      v-model:open="catModalOpen"
      :mask-closable="true"
      :title="catForm.id ? '编辑话术分类' : '新建话术分类'"
      ok-text="保存"
      :confirm-loading="catSaving"
      :width="440"
      wrap-class-name="ap-modal-sheet"
      @ok="saveCategory"
    >
      <div class="ap-sheet-body">
        <div class="ap-sheet-field">
          <label class="ap-sheet-label">
            <span>分类名称 <span class="text-[#FF3B30]">*</span></span>
          </label>
          <Input
            v-model:value="catForm.name"
            :maxlength="50"
            placeholder="例如：产品介绍、报价跟进、售后服务"
            @press-enter="saveCategory"
          />
        </div>
        <div class="ap-sheet-field">
          <label class="ap-sheet-label">
            <span>分类描述</span>
            <span class="ap-sheet-optional">选填</span>
          </label>
          <Textarea
            v-model:value="catForm.description"
            :auto-size="{ minRows: 2, maxRows: 4 }"
            :maxlength="200"
            placeholder="简述该分类适用沟通场景，方便团队成员选用"
          />
        </div>
        <div class="ap-sheet-field">
          <label class="ap-sheet-label">
            <span>排序权重</span>
            <span class="ap-sheet-optional">数字越小越靠前</span>
          </label>
          <InputNumber v-model:value="catForm.sort" :min="0" class="w-28" />
        </div>
      </div>
    </Modal>

    <!-- 新建 / 编辑话术模板弹窗（含分类、可见范围、正文变量与多附件拖拽上传） -->
    <Modal
      v-model:open="open"
      :mask-closable="true"
      :title="form.id ? '编辑话术' : '新建话术'"
      ok-text="保存"
      :confirm-loading="saving"
      :width="620"
      wrap-class-name="ap-modal-sheet"
      @ok="save"
    >
      <input
        ref="fileInputRef"
        type="file"
        class="hidden"
        accept=".pdf,.doc,.docx,.xls,.xlsx,.ppt,.pptx,.csv,.txt,.zip,.rar,image/*,video/*,audio/*"
        @change="onFileInputChange"
      />
      <div class="flex flex-col gap-3.5">
        <!-- 租户自配 AI 辅助起草栏 -->
        <div
          v-if="aiHealth.configured"
          class="flex items-center gap-2 rounded-xl bg-[#FAF8FF] p-2.5"
        >
          <Input
            v-model:value="aiPrompt"
            size="small"
            allow-clear
            class="flex-1"
            placeholder="输入场景一句话让 AI 起草话术，如：发送产品目录并礼貌询问目标款式与采购量"
            @press-enter="generateByAi"
          />
          <Button
            size="small"
            class="!border-[#8B5CF6]/30 !bg-white !text-[#7C3AED]"
            :loading="aiGenerating"
            @click="generateByAi"
          >
            <IconifyIcon icon="lucide:sparkles" class="mr-1 inline size-3.5" />AI 生成
          </Button>
        </div>

        <div class="grid grid-cols-1 gap-3 sm:grid-cols-2">
          <div class="ap-sheet-field">
            <label class="ap-sheet-label">
              <span>所属分类 <span class="text-[#FF3B30]">*</span></span>
              <button
                type="button"
                class="cursor-pointer border-0 bg-transparent p-0 text-[12px] font-medium text-[#0071E3] hover:underline"
                @click="openCatModal()"
              >
                + 新建分类
              </button>
            </label>
            <Select
              :value="form.categoryId ?? undefined"
              show-search
              option-filter-prop="label"
              :options="categorySelectOptions"
              placeholder="请选择所属分类"
              @change="(v: any) => (form.categoryId = Number(v) > 0 ? Number(v) : null)"
            />
          </div>

          <div class="ap-sheet-field">
            <label class="ap-sheet-label">
              <span>可见范围</span>
            </label>
            <div class="flex h-10 items-center">
              <RadioGroup v-model:value="form.scope">
                <Radio value="enterprise" :disabled="!canManage">全员可用</Radio>
                <Radio value="personal">仅自己可见</Radio>
              </RadioGroup>
            </div>
          </div>
        </div>
        <div v-if="!canManage" class="-mt-2 text-xs text-[#86868B]">
          注：全员话术由管理员维护，普通成员可创建个人专属话术。
        </div>

        <div class="ap-sheet-field">
          <label class="ap-sheet-label">
            <span>标题 <span class="text-[#FF3B30]">*</span></span>
          </label>
          <Input
            v-model:value="form.title"
            :maxlength="100"
            placeholder="例如：发送产品目录"
          />
        </div>

        <div class="ap-sheet-field">
          <label class="ap-sheet-label">
            <span>话术内容 <span class="text-[#FF3B30]">*</span></span>
            <div class="flex flex-wrap items-center gap-1.5">
              <button
                type="button"
                class="cursor-pointer rounded-full border-0 bg-[#E8F2FF] px-2 py-0.5 text-[11px] font-medium text-[#0071E3] hover:bg-[#D8E9FF]"
                @click="insertVarToken('{name}')"
              >
                + {name} 客户名
              </button>
              <button
                type="button"
                class="cursor-pointer rounded-full border-0 bg-[#E8F2FF] px-2 py-0.5 text-[11px] font-medium text-[#0071E3] hover:bg-[#D8E9FF]"
                @click="insertVarToken('{company}')"
              >
                + {company} 公司
              </button>
              <button
                type="button"
                class="cursor-pointer rounded-full border-0 bg-[#E8F2FF] px-2 py-0.5 text-[11px] font-medium text-[#0071E3] hover:bg-[#D8E9FF]"
                @click="insertVarToken('{product}')"
              >
                + {product} 产品
              </button>
            </div>
          </label>
          <Textarea
            v-model:value="form.content"
            :auto-size="{ minRows: 4, maxRows: 8 }"
            :maxlength="4000"
            placeholder="您好，{name}！这是我们的产品目录，包含产品系列、主要参数以及应用场景，供您参考。"
          />
        </div>

        <!-- 配套附件上传与管理区 -->
        <div class="ap-sheet-field">
          <label class="ap-sheet-label">
            <span>附件（选填）</span>
            <span class="ap-sheet-optional">
              已添加 {{ form.attachments.length }} / {{ MAX_SCRIPT_ATTACHMENTS }} 个
            </span>
          </label>

          <Spin :spinning="uploadingCount > 0" tip="正在上传附件…">
            <div
              class="flex cursor-pointer flex-col items-center justify-center gap-1.5 rounded-xl border border-dashed px-4 py-4 text-center transition"
              :class="
                dragOver
                  ? 'border-[#007AFF] bg-[#E8F2FF]/50'
                  : 'border-[#D2D2D7] bg-[#F9F9FB] hover:border-[#007AFF]/70 hover:bg-[#F2F6FF]'
              "
              role="button"
              tabindex="0"
              @click="triggerPickFiles(null)"
              @keydown.enter.prevent="triggerPickFiles(null)"
              @dragover.prevent="dragOver = true"
              @dragleave.prevent="dragOver = false"
              @drop.prevent="onDropFiles"
            >
              <IconifyIcon icon="lucide:cloud-upload" class="size-6 text-[#007AFF]" />
              <div class="text-[13px] text-[#3A3A3C]">
                将文件拖拽到此处，或 <span class="font-semibold text-[#0071E3]">点击上传</span>
              </div>
              <div class="text-[11.5px] text-[#86868B]">
                支持 PDF、Word、Excel、PPT、图片、音视频等（WhatsApp 单文件上限 16MB、图片 5MB；其他渠道上限 25MB）
              </div>
            </div>
          </Spin>

          <!-- 已上传附件列表：支持查看、更换、移除 -->
          <div
            v-if="form.attachments.length > 0"
            class="mt-2 flex flex-col gap-1.5"
          >
            <div
              v-for="(att, idx) in form.attachments"
              :key="`${att.url}-${idx}`"
              class="flex items-center justify-between gap-2 rounded-xl border border-solid border-black/[0.06] bg-white px-3 py-2"
            >
              <div class="flex min-w-0 flex-1 items-center gap-2.5">
                <span
                  class="shrink-0 rounded-md px-1.5 py-0.5 text-[10.5px] font-bold"
                  :style="{
                    background: fileBadgeMeta(att.name, att.mimeType).bg,
                    color: fileBadgeMeta(att.name, att.mimeType).color,
                  }"
                >
                  {{ fileBadgeMeta(att.name, att.mimeType).label }}
                </span>
                <a
                  :href="att.url"
                  target="_blank"
                  rel="noopener"
                  class="truncate text-[13px] font-medium text-[#1D1D1F] hover:text-[#0071E3] hover:underline"
                  :title="att.name"
                >
                  {{ att.name }}
                </a>
                <span
                  v-if="att.size"
                  class="shrink-0 text-[12px] tabular-nums text-[#86868B]"
                >
                  ({{ formatFileSize(att.size) }})
                </span>
              </div>
              <div class="flex shrink-0 items-center gap-2">
                <button
                  type="button"
                  class="cursor-pointer border-0 bg-transparent p-0 text-[12px] text-[#0071E3] hover:underline"
                  @click="triggerPickFiles(idx)"
                >
                  更换
                </button>
                <button
                  type="button"
                  class="grid size-6 cursor-pointer place-items-center rounded-full border-0 bg-transparent p-0 text-[#86868B] hover:bg-black/[0.06] hover:text-[#FF3B30]"
                  :aria-label="`移除附件 ${att.name}`"
                  title="移除附件"
                  @click="removeAttachment(idx)"
                >
                  <IconifyIcon icon="lucide:x" class="size-3.5" />
                </button>
              </div>
            </div>
          </div>
        </div>
      </div>
    </Modal>
  </div>
</template>

<style scoped>
.sl-cat-item {
  display: flex;
  gap: 8px;
  align-items: center;
  height: 34px;
  padding: 0 10px;
  font-size: 13px;
  font-weight: 500;
  color: #3a3a3c;
  cursor: pointer;
  background: transparent;
  border: 0;
  border-radius: 9px;
  transition:
    background-color 140ms ease,
    color 140ms ease;
}

.sl-cat-item:hover:not(.is-active) {
  color: #1d1d1f;
  background: rgb(0 0 0 / 4%);
}

.sl-cat-item.is-active {
  font-weight: 600;
  color: #0071e3;
  background: #e8f2ff;
}

.sl-cat-count {
  font-size: 11.5px;
  font-variant-numeric: tabular-nums;
  color: #86868b;
}

.sl-cat-item.is-active .sl-cat-count {
  color: #0071e3;
}
</style>
