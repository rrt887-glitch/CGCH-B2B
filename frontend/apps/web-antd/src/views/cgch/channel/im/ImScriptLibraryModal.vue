<script lang="ts" setup>
/**
 * 会话页面话术库统一弹窗集合（不跳转页面、不影响当前会话）：
 * 1. 新建 / 编辑话术（支持「☆ 加入话术库」AI 自动提炼标题、推荐分类、通用变量替换、附件自动带入与上传）；
 * 2. 新建 / 重命名话术分类（含重复分类检测）；
 * 3. 修改单条话术所属分类。
 */
import type {
  AiExtractQuickReplyResult,
  QuickReplyApi,
} from '#/api/channel/quick-reply';

import { computed, defineComponent, reactive, ref, watch } from 'vue';

import { useAccess } from '@vben/access';
import { IconifyIcon } from '@vben/icons';

import {
  Button,
  Input,
  message,
  Modal,
  Radio,
  RadioGroup,
  Select,
  Spin,
  Tag,
  Upload,
} from 'ant-design-vue';

import {
  aiExtractQuickReply,
  moveQuickReplyCategory,
  saveQuickReply,
  saveQuickReplyCategory,
  uploadQuickReplyAttachment,
} from '#/api/channel/quick-reply';

const VNodes = defineComponent({
  props: {
    vnodes: {
      type: Object,
      required: true,
    },
  },
  render() {
    return this.vnodes;
  },
});

const props = defineProps<{
  categories: QuickReplyApi.Category[];
}>();

const emit = defineEmits<{
  saved: [];
}>();

const { hasAccessByCodes } = useAccess();
const canManageEnterprise = computed(() =>
  hasAccessByCodes(['channel:quick-reply:manage']),
);

// ==================== 1. 新建 / 编辑话术弹窗 ====================
const itemOpen = ref(false);
const itemSaving = ref(false);
const aiExtracting = ref(false);
const uploading = ref(false);
const rawOriginalContent = ref('');
const aiReplacedContent = ref('');
const collectingFromMessage = ref(false);
const aiVariables = ref<AiExtractQuickReplyResult['variables']>([]);
const usingTemplateVars = ref(true);
let extractSeq = 0;

const itemForm = reactive<{
  attachments: QuickReplyApi.Attachment[];
  categoryId?: number;
  content: string;
  id?: number;
  scope: 'enterprise' | 'personal';
  title: string;
}>({
  id: undefined,
  title: '',
  content: '',
  categoryId: undefined,
  scope: 'personal',
  attachments: [],
});

// 分类下拉框内联新建分类（乐观合并到本地选项，避免等待父级刷新期间下拉框短暂显示数字 ID）
const inlineCatAdding = ref(false);
const inlineCatName = ref('');
const inlineCatSaving = ref(false);
const localCreatedCats = ref<QuickReplyApi.Category[]>([]);
// 父级刷新后带回了该分类，就从本地乐观缓存移除；这样之后分类被删除时不会又被缓存“复活”
watch(
  () => props.categories,
  (list) => {
    if (!localCreatedCats.value.length) return;
    const ids = new Set((list || []).map((c) => c.id));
    localCreatedCats.value = localCreatedCats.value.filter(
      (c) => c.id == null || !ids.has(c.id),
    );
  },
  { deep: true },
);

const mergedCategories = computed(() => {
  const seen = new Set<number>();
  const out: QuickReplyApi.Category[] = [];
  for (const c of [...props.categories, ...localCreatedCats.value]) {
    if (c.id != null && !seen.has(c.id)) {
      seen.add(c.id);
      out.push(c);
    }
  }
  return out;
});

async function handleInlineCreateCategory() {
  const name = inlineCatName.value.trim();
  if (!name) {
    message.warning('请输入分类名称');
    return;
  }
  const dup = mergedCategories.value.find(
    (c) => c.name.trim().toLowerCase() === name.toLowerCase(),
  );
  if (dup?.id) {
    itemForm.categoryId = dup.id;
    inlineCatName.value = '';
    inlineCatAdding.value = false;
    message.info(`分类「${dup.name}」已存在，已自动选中`);
    return;
  }
  inlineCatSaving.value = true;
  try {
    const id = await saveQuickReplyCategory({ name, sort: 0 });
    localCreatedCats.value = [...localCreatedCats.value, { id, name, sort: 0 }];
    itemForm.categoryId = id;
    inlineCatName.value = '';
    inlineCatAdding.value = false;
    message.success(`已创建分类「${name}」`);
    emit('saved');
  } finally {
    inlineCatSaving.value = false;
  }
}

function openCreateItem(defaultCategoryId?: number) {
  extractSeq++;
  aiExtracting.value = false;
  Object.assign(itemForm, {
    id: undefined,
    title: '',
    content: '',
    categoryId: defaultCategoryId,
    scope: 'personal',
    attachments: [],
  });
  rawOriginalContent.value = '';
  aiReplacedContent.value = '';
  collectingFromMessage.value = false;
  aiVariables.value = [];
  usingTemplateVars.value = false;
  inlineCatAdding.value = false;
  itemOpen.value = true;
}

function openEditItem(item: QuickReplyApi.Item) {
  extractSeq++;
  aiExtracting.value = false;
  Object.assign(itemForm, {
    id: item.id,
    title: item.title || '',
    content: item.content || '',
    categoryId: item.categoryId ?? undefined,
    scope: item.scope || 'personal',
    attachments: (item.attachments || []).map((a) => ({ ...a })),
  });
  rawOriginalContent.value = '';
  aiReplacedContent.value = '';
  collectingFromMessage.value = false;
  aiVariables.value = [];
  usingTemplateVars.value = false;
  inlineCatAdding.value = false;
  itemOpen.value = true;
}

async function openCollectFromMessage(params: {
  attachments?: QuickReplyApi.Attachment[];
  companyName?: string;
  context?: string;
  customerName?: string;
  defaultCategoryId?: number;
  productName?: string;
  text: string;
}) {
  const seq = ++extractSeq;
  const cleanText = (params.text || '').trim();
  Object.assign(itemForm, {
    id: undefined,
    title: '',
    content: cleanText,
    categoryId: params.defaultCategoryId,
    scope: 'personal',
    attachments: (params.attachments || []).map((a) => ({ ...a })),
  });
  rawOriginalContent.value = cleanText;
  aiReplacedContent.value = '';
  collectingFromMessage.value = true;
  aiVariables.value = [];
  usingTemplateVars.value = true;
  inlineCatAdding.value = false;
  itemOpen.value = true;

  if (!cleanText) {
    itemForm.title = params.attachments?.[0]?.name?.slice(0, 24) || '图片/附件话术';
    return;
  }
  aiExtracting.value = true;
  try {
    const res = await aiExtractQuickReply({
      text: cleanText,
      context: params.context,
      customerName: params.customerName,
      companyName: params.companyName,
      productName: params.productName,
    });
    if (seq !== extractSeq || !itemOpen.value) return;
    if (res?.title && !itemForm.title.trim()) {
      itemForm.title = res.title;
    }
    if (res?.categoryId && !itemForm.categoryId) {
      itemForm.categoryId = res.categoryId;
    }
    if (res?.variables?.length) {
      aiVariables.value = res.variables;
      aiReplacedContent.value = res.replacedContent || '';
      if (res.replacedContent && usingTemplateVars.value && itemForm.content === cleanText) {
        itemForm.content = res.replacedContent;
      }
    }
  } catch {
    if (seq !== extractSeq || !itemOpen.value) return;
    if (!itemForm.title.trim()) {
      itemForm.title = cleanText.split(/[\r\n。.!?！？]+/)[0]?.slice(0, 20) || '快捷话术';
    }
  } finally {
    if (seq === extractSeq) aiExtracting.value = false;
  }
}

function toggleVariableMode(useVars: boolean) {
  usingTemplateVars.value = useVars;
  if (!useVars) {
    itemForm.content = rawOriginalContent.value;
    return;
  }
  if (aiReplacedContent.value) {
    itemForm.content = aiReplacedContent.value;
    return;
  }
  let next = rawOriginalContent.value;
  for (const v of aiVariables.value) {
    if (v.original && v.placeholder) {
      next = next.split(v.original).join(v.placeholder);
    }
  }
  itemForm.content = next;
}

function insertPlaceholder(ph: string) {
  itemForm.content = itemForm.content
    ? `${itemForm.content}${itemForm.content.endsWith(' ') ? '' : ' '}${ph}`
    : ph;
}

async function handleUploadAttachment(file: File) {
  if (itemForm.attachments.length >= 5) {
    message.warning('单条话术最多上传 5 个附件');
    return false;
  }
  uploading.value = true;
  try {
    const att = await uploadQuickReplyAttachment(file);
    if (att?.url) {
      itemForm.attachments.push(att);
      message.success(`已上传「${att.name}」`);
    }
  } finally {
    uploading.value = false;
  }
  return false;
}

async function handleSaveItem() {
  if (!itemForm.title.trim()) {
    message.warning('请填写话术标题');
    return;
  }
  if (!itemForm.categoryId) {
    message.warning('请选择所属话术分类（可直接在下拉框底部新建分类）');
    return;
  }
  if (!itemForm.content.trim() && itemForm.attachments.length === 0) {
    message.warning('请填写话术正文或上传附件');
    return;
  }
  itemSaving.value = true;
  try {
    await saveQuickReply({
      id: itemForm.id,
      title: itemForm.title.trim(),
      content: itemForm.content.trim() || `[附件] ${itemForm.attachments[0]?.name || ''}`,
      categoryId: itemForm.categoryId,
      scope: canManageEnterprise.value ? itemForm.scope : 'personal',
      attachments: itemForm.attachments,
    });
    message.success(itemForm.id ? '话术已更新' : '已保存到话术库');
    itemOpen.value = false;
    emit('saved');
  } finally {
    itemSaving.value = false;
  }
}

// ==================== 2. 新建 / 重命名分类弹窗 ====================
const catOpen = ref(false);
const catSaving = ref(false);
const catForm = reactive<{ description: string; id?: number; name: string }>({
  id: undefined,
  name: '',
  description: '',
});

function openCreateCategory() {
  catForm.id = undefined;
  catForm.name = '';
  catForm.description = '';
  catOpen.value = true;
}

function openRenameCategory(cat: QuickReplyApi.Category) {
  catForm.id = cat.id;
  catForm.name = cat.name || '';
  catForm.description = cat.description || '';
  catOpen.value = true;
}

async function handleSaveCategory() {
  const name = catForm.name.trim();
  if (!name) {
    message.warning('请填写分类名称');
    return;
  }
  const dup = props.categories.find(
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
    await saveQuickReplyCategory({
      id: catForm.id,
      name,
      description: catForm.description.trim(),
      sort: 0,
    });
    message.success(catForm.id ? '分类已重命名' : `已创建分类「${name}」`);
    catOpen.value = false;
    emit('saved');
  } finally {
    catSaving.value = false;
  }
}

// ==================== 3. 修改所属分类弹窗 ====================
const moveOpen = ref(false);
const moveSaving = ref(false);
const moveItemId = ref<number>();
const moveTargetCatId = ref<number>();

function openMoveCategory(item: QuickReplyApi.Item) {
  moveItemId.value = item.id;
  moveTargetCatId.value = item.categoryId ?? undefined;
  moveOpen.value = true;
}

async function handleSaveMoveCategory() {
  if (!moveItemId.value || !moveTargetCatId.value) {
    message.warning('请选择目标分类');
    return;
  }
  moveSaving.value = true;
  try {
    await moveQuickReplyCategory([moveItemId.value], moveTargetCatId.value);
    message.success('已修改所属分类');
    moveOpen.value = false;
    emit('saved');
  } finally {
    moveSaving.value = false;
  }
}

defineExpose({
  openCollectFromMessage,
  openCreateCategory,
  openCreateItem,
  openEditItem,
  openMoveCategory,
  openRenameCategory,
});
</script>

<template>
  <!-- 1. 新建 / 编辑 / 收藏话术弹窗 -->
  <Modal
    v-model:open="itemOpen"
    :title="itemForm.id ? '编辑话术' : collectingFromMessage ? '☆ 加入话术库' : '添加话术'"
    :width="560"
    centered
    :confirm-loading="itemSaving"
    ok-text="保存话术"
    cancel-text="取消"
    @ok="handleSaveItem"
  >
    <Spin :spinning="aiExtracting" tip="AI 正在提炼标题、推荐分类与通用变量…">
      <div class="flex flex-col gap-3 pt-2 text-xs">
        <div>
          <div class="mb-1 flex items-center justify-between font-semibold text-[#1D1D1F]">
            <span>话术标题 <span class="text-[#FF3B30]">*</span></span>
            <span v-if="rawOriginalContent" class="text-[11px] font-normal text-[#7C3AED]">
              ✨ 已由 AI 自动提炼，可直接修改
            </span>
          </div>
          <Input
            v-model:value="itemForm.title"
            :maxlength="80"
            placeholder="例如：首次询盘欢迎与发目录"
          />
        </div>

        <div class="grid grid-cols-1 gap-3 sm:grid-cols-2">
          <div>
            <div class="mb-1 font-semibold text-[#1D1D1F]">
              所属分类 <span class="text-[#FF3B30]">*</span>
            </div>
            <Select
              v-model:value="itemForm.categoryId"
              show-search
              option-filter-prop="label"
              placeholder="选择或新建分类"
              class="w-full"
              :options="
                mergedCategories
                  .filter((c) => c.id != null)
                  .map((c) => ({ label: c.name, value: c.id! }))
              "
            >
              <template #dropdownRender="{ menuNode: menu }">
                <VNodes :vnodes="menu" />
                <div
                  class="mt-1 border-t border-black/[0.06] px-2 pb-1 pt-2"
                  @mousedown.prevent
                >
                  <div v-if="inlineCatAdding" class="flex items-center gap-1.5">
                    <Input
                      v-model:value="inlineCatName"
                      size="small"
                      :maxlength="30"
                      placeholder="输入新分类名称"
                      class="flex-1"
                      @mousedown.stop
                      @press-enter="handleInlineCreateCategory"
                    />
                    <Button
                      size="small"
                      type="primary"
                      :loading="inlineCatSaving"
                      @click="handleInlineCreateCategory"
                    >
                      创建
                    </Button>
                  </div>
                  <button
                    v-else
                    type="button"
                    class="flex w-full cursor-pointer items-center gap-1 rounded border-0 bg-transparent px-1 py-1 text-left text-xs font-medium text-[#0071E3] hover:bg-[#F0F7FF]"
                    @click="inlineCatAdding = true"
                  >
                    <IconifyIcon icon="lucide:plus" class="size-3.5" />
                    <span>新建分类</span>
                  </button>
                </div>
              </template>
            </Select>
          </div>

          <div>
            <div class="mb-1 font-semibold text-[#1D1D1F]">保存归属</div>
            <RadioGroup v-model:value="itemForm.scope" size="small">
              <Radio value="personal">个人话术库</Radio>
              <Radio value="enterprise" :disabled="!canManageEnterprise">
                企业话术库
              </Radio>
            </RadioGroup>
          </div>
        </div>

        <!-- AI 通用变量替换提示条 -->
        <div
          v-if="aiVariables.length"
          class="flex flex-wrap items-center justify-between gap-2 rounded-xl bg-[#F5F3FF] px-3 py-2 text-[11.5px] text-[#5B21B6]"
        >
          <div class="flex flex-wrap items-center gap-1.5">
            <span>✨ 识别到客户信息：</span>
            <Tag
              v-for="(v, idx) in aiVariables"
              :key="idx"
              color="purple"
              class="m-0"
            >
              {{ v.original }} → {{ v.placeholder }}
            </Tag>
          </div>
          <Button
            size="small"
            type="link"
            class="px-0 text-[11.5px]"
            @click="toggleVariableMode(!usingTemplateVars)"
          >
            {{ usingTemplateVars ? '还原原文' : '一键替换为变量' }}
          </Button>
        </div>

        <div>
          <div class="mb-1 flex flex-wrap items-center justify-between gap-1">
            <span class="font-semibold text-[#1D1D1F]">
              话术正文 <span class="text-[#FF3B30]">*</span>
            </span>
            <div class="flex items-center gap-1 text-[11px] text-[#6E6E73]">
              <span>插入变量：</span>
              <button
                type="button"
                class="cursor-pointer rounded border border-black/10 bg-[#F5F5F7] px-1.5 py-0.5 text-[11px] hover:bg-[#E5E5EA]"
                @click="insertPlaceholder('{name}')"
              >
                {name} 客户名
              </button>
              <button
                type="button"
                class="cursor-pointer rounded border border-black/10 bg-[#F5F5F7] px-1.5 py-0.5 text-[11px] hover:bg-[#E5E5EA]"
                @click="insertPlaceholder('{company}')"
              >
                {company} 公司
              </button>
              <button
                type="button"
                class="cursor-pointer rounded border border-black/10 bg-[#F5F5F7] px-1.5 py-0.5 text-[11px] hover:bg-[#E5E5EA]"
                @click="insertPlaceholder('{product}')"
              >
                {product} 产品
              </button>
            </div>
          </div>
          <Input.TextArea
            v-model:value="itemForm.content"
            :rows="5"
            :maxlength="4000"
            placeholder="输入常用回复话术正文，插入会话时会自动替换通用变量…"
          />
        </div>

        <div>
          <div class="mb-1 flex items-center justify-between">
            <span class="font-semibold text-[#1D1D1F]">
              配套附件（图片 / 视频 / PDF 等，最多 5 个）
            </span>
            <Upload
              :show-upload-list="false"
              :before-upload="handleUploadAttachment"
            >
              <Button size="small" :loading="uploading">
                + 上传图片 / 视频 / 附件
              </Button>
            </Upload>
          </div>
          <div v-if="itemForm.attachments.length" class="flex flex-col gap-1.5">
            <div
              v-for="(att, idx) in itemForm.attachments"
              :key="`${att.url}-${idx}`"
              class="flex items-center justify-between gap-2 rounded-lg bg-[#F5F5F7] px-2.5 py-1.5"
            >
              <span class="min-w-0 flex-1 truncate text-[#1D1D1F]">{{ att.name }}</span>
              <button
                type="button"
                class="cursor-pointer border-0 bg-transparent text-[#86868B] hover:text-[#FF3B30]"
                @click="itemForm.attachments.splice(idx, 1)"
              >
                移除
              </button>
            </div>
          </div>
        </div>
      </div>
    </Spin>
  </Modal>

  <!-- 2. 新建 / 重命名话术分类弹窗 -->
  <Modal
    v-model:open="catOpen"
    :title="catForm.id ? '重命名话术分类' : '新建话术分类'"
    :width="400"
    centered
    :confirm-loading="catSaving"
    ok-text="保存"
    cancel-text="取消"
    @ok="handleSaveCategory"
  >
    <div class="flex flex-col gap-3 pt-2 text-xs">
      <div>
        <div class="mb-1 font-semibold text-[#1D1D1F]">
          分类名称 <span class="text-[#FF3B30]">*</span>
        </div>
        <Input
          v-model:value="catForm.name"
          :maxlength="40"
          placeholder="例如：首轮破冰 / 报价与起订量 / 样品跟进"
          @press-enter="handleSaveCategory"
        />
      </div>
      <div>
        <div class="mb-1 font-semibold text-[#1D1D1F]">分类说明（选填）</div>
        <Input
          v-model:value="catForm.description"
          :maxlength="120"
          placeholder="简述该分类适用场景"
        />
      </div>
    </div>
  </Modal>

  <!-- 3. 修改所属分类弹窗 -->
  <Modal
    v-model:open="moveOpen"
    title="修改话术所属分类"
    :width="380"
    centered
    :confirm-loading="moveSaving"
    ok-text="确认移动"
    cancel-text="取消"
    @ok="handleSaveMoveCategory"
  >
    <div class="pt-2">
      <Select
        v-model:value="moveTargetCatId"
        show-search
        option-filter-prop="label"
        placeholder="请选择目标分类"
        class="w-full"
        :options="
          categories
            .filter((c) => c.id != null)
            .map((c) => ({ label: c.name, value: c.id! }))
        "
      />
    </div>
  </Modal>
</template>
