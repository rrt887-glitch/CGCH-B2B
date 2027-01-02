<script lang="ts" setup>
/**
 * CRM 分流、标签与公海规则设置面板（三合一真实可用版）：
 * 1. 🔀 询盘自动分流：直接按「来源渠道 + 买家国家」配置新询盘自动轮流分配给哪些业务员（直连 /channel/routing-rule）
 * 2. 🏷️ 彩色客户标签：点选色点 + 输入回车 1 秒创建扁平标签墙
 * 3. 🌊 公海自动回收：超期未跟进/未成交自动释放规则
 */
import type { RoutingApi } from '#/api/channel/routing';
import type { CgchCrmApi } from '#/api/crm/cgch';

import { computed, defineAsyncComponent, onMounted, reactive, ref } from 'vue';

import { IconifyIcon } from '@vben/icons';

import {
  Empty,
  Input,
  message,
  Modal,
  Popconfirm,
  Select,
  Spin,
  Switch,
} from 'ant-design-vue';

import {
  deleteRoutingRule,
  getRoutingRules,
  ROUTING_SOURCES,
  saveRoutingRule,
  setRoutingRuleEnabled,
} from '#/api/channel/routing';
import {
  createCustomerNature,
  createTreeNode,
  deleteCustomerNature,
  deleteTreeNode,
  getCustomerNatureList,
  getTagList,
  updateCustomerNature,
  updateTreeNode,
} from '#/api/crm/cgch';
import { getSimpleUserList, getUserList } from '#/api/system/user';
import { COUNTRY_OPTIONS } from '#/views/cgch/crm/shared/countries';
import DemandProductSelect, {
  refreshDemandProducts,
  resolveDemandProductNames,
  sharedDemandProducts,
} from '#/views/cgch/v3/crm/components/DemandProductSelect.vue';
import {
  hasTagSeparator,
  splitTagInput,
  TAG_INPUT_MAX_LENGTH,
  TAG_NAME_MAX_LENGTH,
} from '#/views/cgch/v3/crm/components/tag-input';

const PoolConfig = defineAsyncComponent(
  () => import('#/views/crm/customer/poolConfig/index.vue'),
);

const emit = defineEmits<{
  'natures-changed': [];
  'tags-changed': [];
}>();

const activeTab = ref<'natures' | 'pool' | 'routing' | 'tags'>('routing');

// ==================== 1. 询盘自动分流规则 ====================
const routingLoading = ref(false);
const routingSaving = ref(false);
const rules = ref<RoutingApi.Rule[]>([]);
const users = ref<{ id: number; nickname: string }[]>([]);
const editingRule = ref<null | RoutingApi.Rule>(null);
const editSources = ref<string[]>([]);
const editHasCountry = ref(false);
const editCountryOp = ref<'in' | 'not_in'>('in');
const editCountries = ref<string[]>([]);
const editHasProduct = ref(false);
const editProductOp = ref<'in' | 'not_in'>('in');
const editProductIds = ref<number[]>([]);

const splitCsv = (s?: string) => (s ? s.split(',').filter(Boolean) : []);
const userOptions = computed(() =>
  users.value.map((u) => ({ value: u.id, label: u.nickname })),
);

function ruleSourceSummary(r: RoutingApi.Rule) {
  const list = splitCsv(r.sources).map(
    (s) => ROUTING_SOURCES.find((x) => x.value === s)?.label ?? s,
  );
  return list.length ? list.join('、') : '全部渠道';
}

function ruleCountrySummary(r: RoutingApi.Rule) {
  if (!r.countryOp || !r.countries) return '不限国家';
  const codes = splitCsv(r.countries);
  const opLabel = r.countryOp === 'not_in' ? '排除' : '仅限';
  return `${opLabel} ${codes.slice(0, 4).join('/')}${codes.length > 4 ? ` 等${codes.length}国` : ''}`;
}

function ruleProductSummary(r: RoutingApi.Rule) {
  if (!r.productOp) return '';
  const names =
    Array.isArray(r.productIds) && r.productIds.length
      ? resolveDemandProductNames(r.productIds)
      : splitCsv(r.productCategories);
  if (!names.length) return '';
  const opLabel = r.productOp === 'not_in' ? '不含需求产品' : '需求产品';
  return `${opLabel}：${names.slice(0, 3).join('、')}${names.length > 3 ? ` 等${names.length}项` : ''}`;
}

function ruleAssigneeSummary(r: RoutingApi.Rule) {
  const names = (r.assigneeIds || []).map(
    (id) =>
      users.value.find((u) => u.id === id)?.nickname ??
      `已停用成员（#${id}）`,
  );
  if (!names.length) return '未指定';
  return names.length > 1 ? `${names.join('、')}（轮流接单）` : names[0]!;
}

/** 规则里引用、但不在「启用成员」列表里的负责人（停用/删除）：补查一次并标出来（CRM-02） */
async function resolveMissingAssignees(rules: RoutingApi.Rule[]) {
  const known = new Set(users.value.map((u) => u.id));
  const missing = Array.from(
    new Set(
      rules
        .flatMap((r) => r.assigneeIds || [])
        .filter((id) => id && !known.has(id)),
    ),
  );
  if (missing.length === 0) return;
  try {
    const list = (await getUserList(missing)) as any[];
    const merged = [...users.value];
    for (const u of list || []) {
      if (u?.id && !merged.some((x) => x.id === u.id)) {
        merged.push({ id: u.id, nickname: u.nickname || `已停用成员（#${u.id}）` });
      }
    }
    users.value = merged;
  } catch {
    // 没有 system:user:query 权限时保持「已停用成员（#id）」，编辑时可手动替换
  }
}

async function loadRouting() {
  routingLoading.value = true;
  try {
    const [uList, rList] = await Promise.all([
      getSimpleUserList().catch(() => []),
      getRoutingRules().catch(() => []),
      refreshDemandProducts(),
    ]);
    users.value = (uList as any[]) || [];
    rules.value = rList || [];
    if (rules.value.length) await resolveMissingAssignees(rules.value);
  } finally {
    routingLoading.value = false;
  }
}

function startEditRule(r?: RoutingApi.Rule) {
  const copy: RoutingApi.Rule = r
    ? JSON.parse(JSON.stringify(r))
    : {
        name: `分流规则 ${rules.value.length + 1}`,
        enabled: true,
        sources: '',
        countryOp: '',
        countries: '',
        productOp: '',
        productCategories: '',
        productIds: [],
        assigneeIds: [],
        sort: rules.value.length,
      };
  editingRule.value = copy;
  editSources.value = splitCsv(copy.sources);
  editHasCountry.value = Boolean(copy.countryOp);
  editCountryOp.value = copy.countryOp === 'not_in' ? 'not_in' : 'in';
  editCountries.value = splitCsv(copy.countries);
  editHasProduct.value = Boolean(copy.productOp);
  editProductOp.value = copy.productOp === 'not_in' ? 'not_in' : 'in';
  editProductIds.value =
    Array.isArray(copy.productIds) && copy.productIds.length
      ? [...copy.productIds]
      : splitCsv(copy.productCategories)
          .map((name) =>
            sharedDemandProducts.value.find(
              (p) => p.name.trim().toLowerCase() === name.trim().toLowerCase(),
            )?.id,
          )
          .filter((id): id is number => Boolean(id));
}

/** 接单业务员必填：没选就置灰保存按钮，而不是点了才提示（ROUTING-01） */
const canSaveRule = computed(() => {
  const r = editingRule.value;
  if (!r) return false;
  if (!r.assigneeIds?.length) return false;
  if (editHasCountry.value && !editCountries.value.length) return false;
  if (editHasProduct.value && !editProductIds.value.length) return false;
  return true;
});

async function handleSaveRule() {
  if (!editingRule.value) return;
  if (!editingRule.value.assigneeIds?.length) {
    message.warning('请至少选择一位接单负责人');
    return;
  }
  if (editHasCountry.value && !editCountries.value.length) {
    message.warning('请选择适用国家，或关闭国家筛选条件');
    return;
  }
  if (editHasProduct.value && !editProductIds.value.length) {
    message.warning('请选择需求产品，或关闭需求产品条件');
    return;
  }
  routingSaving.value = true;
  try {
    await saveRoutingRule({
      ...editingRule.value,
      sources: editSources.value.join(','),
      countryOp: editHasCountry.value ? editCountryOp.value : '',
      countries: editHasCountry.value ? editCountries.value.join(',') : '',
      productOp: editHasProduct.value ? editProductOp.value : '',
      productIds: editHasProduct.value ? editProductIds.value : [],
      productCategories: editHasProduct.value
        ? resolveDemandProductNames(editProductIds.value).join(',')
        : '',
    });
    message.success('询盘分流规则已保存');
    editingRule.value = null;
    await loadRouting();
  } finally {
    routingSaving.value = false;
  }
}

async function handleToggleRule(r: RoutingApi.Rule, enabled: boolean) {
  if (!r.id) return;
  await setRoutingRuleEnabled(r.id, enabled);
  r.enabled = enabled;
  message.success(enabled ? '分流规则已启用' : '分流规则已暂停');
}

async function handleDeleteRule(r: RoutingApi.Rule) {
  if (!r.id) return;
  await deleteRoutingRule(r.id);
  if (editingRule.value?.id === r.id) editingRule.value = null;
  message.success('已删除分流规则');
  await loadRouting();
}

// ==================== 2. 彩色客户标签墙 ====================
const PRESET_COLORS = [
  '#0071E3',
  '#34C759',
  '#FF9500',
  '#FF3B30',
  '#AF52DE',
  '#5856D6',
  '#0D9488',
  '#FF2D55',
];

const tagLoading = ref(false);
const tags = ref<CgchCrmApi.TreeNode[]>([]);
const newName = ref('');
const newColor = ref(PRESET_COLORS[0]!);
const creating = ref(false);

const editOpen = ref(false);
const editSaving = ref(false);
const editForm = reactive<{ color: string; id?: number; kind: 'nature' | 'tag'; name: string }>({
  id: undefined,
  kind: 'tag',
  name: '',
  color: PRESET_COLORS[0]!,
});

// ==================== 3. 客户性质（企业自定义单选） ====================
const natureLoading = ref(false);
const natures = ref<CgchCrmApi.CustomerNature[]>([]);
const newNatureName = ref('');
const newNatureColor = ref(PRESET_COLORS[0]!);
const creatingNature = ref(false);

async function loadNatures() {
  natureLoading.value = true;
  try {
    natures.value = (await getCustomerNatureList()) || [];
  } finally {
    natureLoading.value = false;
  }
}

async function handleQuickAddNature() {
  const raw = newNatureName.value;
  const name = raw.trim();
  if (!name) {
    message.warning('请输入客户性质名称');
    return;
  }
  // 客户性质为单选：一次只允许一个名称（后端同样会拒绝）
  if (hasTagSeparator(raw)) {
    message.warning('客户性质为单选，请只填写一个名称');
    return;
  }
  if (natures.value.some((n) => n.name.trim().toLowerCase() === name.toLowerCase())) {
    message.info(`客户性质「${name}」已存在`);
    return;
  }
  creatingNature.value = true;
  try {
    await createCustomerNature({
      name,
      color: newNatureColor.value,
      sort: 0,
    });
    newNatureName.value = '';
    message.success(`已添加客户性质「${name}」`);
    await loadNatures();
    emit('natures-changed');
  } finally {
    creatingNature.value = false;
  }
}

function openEditNature(n: CgchCrmApi.CustomerNature) {
  editForm.kind = 'nature';
  editForm.id = n.id;
  editForm.name = n.name;
  editForm.color = n.color || PRESET_COLORS[0]!;
  editOpen.value = true;
}

async function handleRemoveNature(id?: number) {
  if (!id) return;
  await deleteCustomerNature(id);
  message.success('已删除客户性质');
  await loadNatures();
  emit('natures-changed');
}

async function loadTags() {
  tagLoading.value = true;
  try {
    tags.value = (await getTagList()) || [];
  } finally {
    tagLoading.value = false;
  }
}

async function handleQuickAdd(nameInput?: string, colorInput?: string) {
  if (creating.value) return;
  const raw = (nameInput ?? newName.value).trim();
  const color = colorInput ?? newColor.value;
  if (!raw) {
    message.warning('请输入标签名称');
    return;
  }
  // 一次可输入多个标签（英文/中文逗号、顿号、中英文分号、换行符分隔），每个都是独立标签
  const names = splitTagInput(raw);
  if (names.length === 0) {
    message.warning('请输入标签名称');
    return;
  }
  // 已存在的标签（大小写不敏感）直接跳过，只创建缺失的
  const existing: string[] = [];
  const toCreate = names.filter((name) => {
    const exists = tags.value.some(
      (t) => t.name.trim().toLowerCase() === name.toLowerCase(),
    );
    if (exists) existing.push(name);
    return !exists;
  });
  if (toCreate.length === 0) {
    if (!nameInput) newName.value = '';
    message.info(
      existing.length === 1 && names.length === 1
        ? `标签「${existing[0]}」已存在`
        : `已存在 ${existing.length} 个标签，已跳过`,
    );
    return;
  }
  creating.value = true;
  const created: string[] = [];
  let failedName = '';
  let failedIndex = -1;
  try {
    for (const [index, name] of toCreate.entries()) {
      try {
        await createTreeNode('tag', {
          name,
          color,
          parentId: 0,
          sort: 0,
        });
        created.push(name);
      } catch {
        // 某个创建失败即停止后续创建，已成功的保留；输入框回填失败及未创建的，便于重试
        failedName = name;
        failedIndex = index;
        break;
      }
    }
  } finally {
    creating.value = false;
  }
  if (failedName) {
    const remaining = toCreate.length - failedIndex - 1;
    if (!nameInput) newName.value = toCreate.slice(failedIndex).join('、');
    const createdText = created.length > 0 ? `已创建 ${created.length} 个标签，` : '';
    const restText = remaining > 0 ? `，其余 ${remaining} 个未创建` : '';
    message.warning(`${createdText}创建标签「${failedName}」失败${restText}`);
  } else {
    if (!nameInput) newName.value = '';
    const existingText =
      existing.length > 0 ? `（${existing.length} 个已存在已跳过）` : '';
    message.success(
      `已添加 ${created.length} 个标签${
        created.length === 1 ? `「${created[0]}」` : ''
      }${existingText}`,
    );
  }
  // 全部处理完统一刷新一次列表并通知父级
  if (created.length > 0) {
    await loadTags();
    emit('tags-changed');
  }
}

function openEdit(t: CgchCrmApi.TreeNode) {
  editForm.kind = 'tag';
  editForm.id = t.id;
  editForm.name = t.name;
  editForm.color = t.color || PRESET_COLORS[0]!;
  editOpen.value = true;
}

async function handleSaveEdit() {
  if (!editForm.id) return;
  const name = editForm.name.trim();
  if (!name) {
    message.warning(editForm.kind === 'nature' ? '请输入客户性质名称' : '请输入标签名称');
    return;
  }
  // 标签 / 客户性质都必须是单个名称：编辑时不允许把分隔符写进名称
  if (hasTagSeparator(editForm.name)) {
    message.warning(
      editForm.kind === 'nature'
        ? '客户性质为单选，请只填写一个名称'
        : '标签名称不能包含逗号、顿号、分号或换行，多个标签请分别创建',
    );
    return;
  }
  editSaving.value = true;
  try {
    if (editForm.kind === 'nature') {
      await updateCustomerNature({
        id: editForm.id,
        name,
        color: editForm.color,
        sort: 0,
      });
      editOpen.value = false;
      message.success('客户性质已更新');
      await loadNatures();
      emit('natures-changed');
    } else {
      await updateTreeNode('tag', {
        id: editForm.id,
        name,
        color: editForm.color,
        parentId: 0,
        sort: 0,
      });
      editOpen.value = false;
      message.success('标签已更新');
      await loadTags();
      emit('tags-changed');
    }
  } finally {
    editSaving.value = false;
  }
}

async function handleRemove(id?: number) {
  if (!id) return;
  await deleteTreeNode('tag', id);
  message.success('已删除标签');
  await loadTags();
  emit('tags-changed');
}

onMounted(() => {
  void loadRouting();
  void loadTags();
  void loadNatures();
});
</script>

<template>
  <div class="set-stack">
    <!-- 顶部分段胶囊切换：全部为真实生效配置 -->
    <nav class="set-seg">
      <button
        type="button"
        class="set-seg-btn"
        :class="{ on: activeTab === 'routing' }"
        @click="activeTab = 'routing'"
      >
        <IconifyIcon icon="lucide:git-fork" class="size-3.5" />
        <span>询盘自动分流 ({{ rules.length }})</span>
      </button>
      <button
        type="button"
        class="set-seg-btn"
        :class="{ on: activeTab === 'tags' }"
        @click="activeTab = 'tags'"
      >
        <IconifyIcon icon="lucide:tags" class="size-3.5" />
        <span>客户标签 ({{ tags.length }})</span>
      </button>
      <button
        type="button"
        class="set-seg-btn"
        :class="{ on: activeTab === 'natures' }"
        @click="activeTab = 'natures'"
      >
        <IconifyIcon icon="lucide:building-2" class="size-3.5" />
        <span>客户性质 ({{ natures.length }})</span>
      </button>
      <button
        type="button"
        class="set-seg-btn"
        :class="{ on: activeTab === 'pool' }"
        @click="activeTab = 'pool'"
      >
        <IconifyIcon icon="lucide:globe" class="size-3.5" />
        <span>公海回收规则</span>
      </button>
    </nav>

    <!-- ==================== 1. 询盘自动分流配置 ==================== -->
    <section v-if="activeTab === 'routing'" class="set-section">
      <div class="mb-3 flex items-center justify-between gap-2">
        <div class="flex items-center gap-2.5">
          <span class="set-badge is-blue">
            <IconifyIcon icon="lucide:git-fork" class="size-4" />
          </span>
          <div>
            <h4 class="m-0 text-[14.5px] font-bold text-[#1D1D1F]">
              新询盘自动轮流派单规则
            </h4>
            <p class="m-0 text-[12px] text-[#6E6E73]">
              渠道新询盘建档时按顺序匹配第一条启用规则，支持多位业务员公平轮流接单
            </p>
          </div>
        </div>
        <button
          v-if="!editingRule"
          type="button"
          class="set-add-btn"
          @click="startEditRule()"
        >
          <IconifyIcon icon="lucide:plus" class="size-3.5" />
          <span>新建分流规则</span>
        </button>
      </div>

      <!-- 新建 / 编辑分流规则卡片 -->
      <div v-if="editingRule" class="mb-3 rounded-2xl border border-[#0071E3]/30 bg-[#F5F9FF] p-4">
        <div class="mb-3 flex items-center justify-between gap-2">
          <Input
            v-model:value="editingRule.name"
            :maxlength="80"
            placeholder="规则名称（如：欧美询盘分配给 A 组）"
            class="max-w-xs font-semibold"
          />
          <label class="inline-flex items-center gap-1.5 text-[12px] text-[#3A3A3C]">
            <span>立即启用</span>
            <Switch v-model:checked="editingRule.enabled" size="small" />
          </label>
        </div>

        <div class="flex flex-col gap-3">
          <div class="rounded-xl bg-white p-3">
            <div class="mb-1.5 text-[12px] font-semibold text-[#1D1D1F]">
              ① 当询盘来源于以下渠道（留空代表全部渠道）
            </div>
            <Select
              v-model:value="editSources"
              mode="multiple"
              allow-clear
              placeholder="全部渠道（WhatsApp / 邮箱 / Facebook / Instagram / 官网IM…）"
              :options="ROUTING_SOURCES"
              class="w-full"
            />
          </div>

          <div class="rounded-xl bg-white p-3">
            <div class="mb-1.5 flex items-center justify-between">
              <span class="text-[12px] font-semibold text-[#1D1D1F]">
                ② 按买家所在国家/地区过滤（可选）
              </span>
              <Switch v-model:checked="editHasCountry" size="small" />
            </div>
            <div v-if="editHasCountry" class="flex gap-2 pt-1">
              <Select
                v-model:value="editCountryOp"
                class="w-28"
                :options="[
                  { value: 'in', label: '国家属于' },
                  { value: 'not_in', label: '国家排除' },
                ]"
              />
              <Select
                v-model:value="editCountries"
                mode="multiple"
                show-search
                option-filter-prop="label"
                placeholder="选择国家/地区（如美国、德国、英国…）"
                :options="COUNTRY_OPTIONS"
                class="flex-1"
              />
            </div>
            <div v-else class="text-[11.5px] text-[#86868B]">
              不限制买家国家，所有识别出的新询盘均适用
            </div>
          </div>

          <div class="rounded-xl bg-white p-3">
            <div class="mb-1.5 flex items-center justify-between">
              <span class="text-[12px] font-semibold text-[#1D1D1F]">
                ③ 按需求产品过滤（可选）
              </span>
              <Switch v-model:checked="editHasProduct" size="small" />
            </div>
            <div v-if="editHasProduct" class="flex gap-2 pt-1">
              <Select
                v-model:value="editProductOp"
                class="w-28"
                :options="[
                  { value: 'in', label: '包含产品' },
                  { value: 'not_in', label: '排除产品' },
                ]"
              />
              <div class="flex-1">
                <DemandProductSelect
                  v-model="editProductIds"
                  placeholder="搜索或选择需求产品（命中任意一个即生效）"
                />
              </div>
            </div>
            <div v-else class="text-[11.5px] text-[#86868B]">
              不限制需求产品，所有询盘产品均适用
            </div>
          </div>

          <div class="rounded-xl bg-white p-3">
            <div class="mb-1.5 text-[12px] font-semibold text-[#1D1D1F]">
              ④ 自动分配给负责人（选多人时按顺序轮流派单）*
            </div>
            <Select
              v-model:value="editingRule.assigneeIds"
              mode="multiple"
              show-search
              option-filter-prop="label"
              placeholder="选择 1 位或多位接单业务员"
              :options="userOptions"
              class="w-full"
            />
          </div>
        </div>

        <div class="mt-3 flex justify-end gap-2">
          <button
            type="button"
            class="rounded-lg border-none bg-white px-3 py-1.5 text-[12px] font-semibold text-[#6E6E73] cursor-pointer hover:bg-[#EBEBF0]"
            @click="editingRule = null"
          >
            取消
          </button>
          <button
            type="button"
            class="set-add-btn"
            :disabled="routingSaving || !canSaveRule"
            :title="
              !canSaveRule
                ? '请先选择接单业务员（以及国家条件）再保存'
                : undefined
            "
            @click="handleSaveRule"
          >
            保存分流规则
          </button>
        </div>
      </div>

      <!-- 已有规则列表 -->
      <Spin :spinning="routingLoading">
        <Empty
          v-if="!routingLoading && rules.length === 0 && !editingRule"
          :image="Empty.PRESENTED_IMAGE_SIMPLE"
          description="尚未配置自动分流规则（默认归属绑定该渠道账号的成员）"
        />
        <div v-else class="flex flex-col gap-2">
          <div
            v-for="r in rules"
            :key="r.id"
            class="flex items-center justify-between gap-3 rounded-xl border border-[#E5E5EA] bg-white p-3 transition hover:border-[#0071E3]/40"
          >
            <div class="min-w-0 flex-1">
              <div class="flex items-center gap-2">
                <span class="truncate text-[13.5px] font-bold text-[#1D1D1F]">
                  {{ r.name }}
                </span>
                <span
                  class="rounded-full px-2 py-0.5 text-[10.5px] font-semibold"
                  :class="
                    r.enabled
                      ? 'bg-[#EAF9EE] text-[#1E7E34]'
                      : 'bg-[#F2F2F7] text-[#86868B]'
                  "
                >
                  {{ r.enabled ? '生效中' : '已暂停' }}
                </span>
              </div>
              <div class="mt-1 flex flex-wrap items-center gap-1.5 text-[12px] text-[#6E6E73]">
                <span class="rounded bg-[#F2F2F7] px-1.5 py-0.5 text-[11px] text-[#3A3A3C]">
                  渠道：{{ ruleSourceSummary(r) }}
                </span>
                <span class="rounded bg-[#F2F2F7] px-1.5 py-0.5 text-[11px] text-[#3A3A3C]">
                  {{ ruleCountrySummary(r) }}
                </span>
                <span
                  v-if="ruleProductSummary(r)"
                  class="rounded bg-[#EBF5FF] px-1.5 py-0.5 text-[11px] text-[#005BB5]"
                >
                  {{ ruleProductSummary(r) }}
                </span>
                <span class="text-[#0071E3] font-medium">
                  → {{ ruleAssigneeSummary(r) }}
                </span>
              </div>
            </div>

            <div class="flex shrink-0 items-center gap-2">
              <Switch
                size="small"
                :checked="r.enabled"
                @change="(v: any) => handleToggleRule(r, Boolean(v))"
              />
              <button
                type="button"
                class="cursor-pointer rounded-md border-none bg-[#F2F2F7] px-2.5 py-1 text-[11.5px] font-semibold text-[#3A3A3C] hover:bg-[#E5E5EA]"
                @click="startEditRule(r)"
              >
                编辑
              </button>
              <Popconfirm
                title="确定删除这条分流规则？"
                ok-text="删除"
                cancel-text="取消"
                @confirm="handleDeleteRule(r)"
              >
                <button
                  type="button"
                  class="cursor-pointer rounded-md border-none bg-transparent px-2 py-1 text-[11.5px] text-[#86868B] hover:text-[#D70015]"
                >
                  删除
                </button>
              </Popconfirm>
            </div>
          </div>
        </div>
      </Spin>
    </section>

    <!-- ==================== 2. 客户标签 ==================== -->
    <section v-else-if="activeTab === 'tags'" class="set-section">
      <div class="mb-3 flex items-center justify-between gap-2">
        <div class="flex items-center gap-2.5">
          <span class="set-badge is-purple">
            <IconifyIcon icon="lucide:tags" class="size-4" />
          </span>
          <div>
            <h4 class="m-0 text-[14.5px] font-bold text-[#1D1D1F]">
              客户标签
            </h4>
            <p class="m-0 text-[12px] text-[#6E6E73]">
              企业自定义多选标签，一次创建、全员共享，在列表与客户资料中快速标记和筛选
            </p>
          </div>
        </div>
        <span class="rounded-full bg-[#F2F2F7] px-2.5 py-0.5 text-[11.5px] font-semibold text-[#6E6E73]">
          共 {{ tags.length }} 个
        </span>
      </div>

      <div class="set-creator">
        <div class="flex items-center gap-1.5">
          <button
            v-for="c in PRESET_COLORS"
            :key="c"
            type="button"
            class="set-dot-pick"
            :style="{
              background: c,
              boxShadow: newColor === c ? `0 0 0 2px #fff, 0 0 0 3.5px ${c}` : 'none',
            }"
            @click="newColor = c"
          />
        </div>
        <Input
          v-model:value="newName"
          :maxlength="TAG_INPUT_MAX_LENGTH"
          placeholder="输入新标签名称，多个标签用逗号、顿号、分号或换行分隔可一次创建，回车确认…"
          class="flex-1"
          @press-enter="() => handleQuickAdd()"
        />
        <button
          type="button"
          class="set-add-btn"
          :disabled="creating"
          @click="() => handleQuickAdd()"
        >
          <IconifyIcon icon="lucide:plus" class="size-3.5" />
          <span>添加标签</span>
        </button>
      </div>
      <p class="mt-1.5 mb-0 text-[11.5px] leading-relaxed text-[#86868B]">
        多个标签用逗号、顿号、分号或换行分隔可一次创建；单个标签名称不能包含这些分隔符。
      </p>

      <Spin :spinning="tagLoading">
        <div v-if="tags.length === 0 && !tagLoading" class="set-empty">
          暂未创建客户标签，可在上方输入名称自定义添加
        </div>
        <div v-else class="mt-3.5 flex flex-wrap gap-2">
          <div
            v-for="t in tags"
            :key="t.id"
            class="set-tag-pill"
            :style="{
              borderColor: `${t.color || '#0071E3'}30`,
              background: `${t.color || '#0071E3'}10`,
            }"
          >
            <span
              class="size-2.5 rounded-full"
              :style="{ background: t.color || '#0071E3' }"
            />
            <button
              type="button"
              class="set-tag-label"
              :style="{ color: t.color || '#1D1D1F' }"
              title="点击修改名称或颜色"
              @click="openEdit(t)"
            >
              {{ t.name }}
            </button>
            <Popconfirm
              :title="`确定删除标签「${t.name}」吗？`"
              ok-text="删除"
              cancel-text="取消"
              @confirm="handleRemove(t.id)"
            >
              <button type="button" class="set-tag-del" title="删除标签">
                <IconifyIcon icon="lucide:x" class="size-3" />
              </button>
            </Popconfirm>
          </div>
        </div>
      </Spin>
    </section>

    <!-- ==================== 3. 客户性质（企业自定义单选） ==================== -->
    <section v-else-if="activeTab === 'natures'" class="set-section">
      <div class="mb-3 flex items-center justify-between gap-2">
        <div class="flex items-center gap-2.5">
          <span class="set-badge is-blue">
            <IconifyIcon icon="lucide:building-2" class="size-4" />
          </span>
          <div>
            <h4 class="m-0 text-[14.5px] font-bold text-[#1D1D1F]">
              客户性质
            </h4>
            <p class="m-0 text-[12px] text-[#6E6E73]">
              企业自定义单选性质（如批发商、品牌商、零售商等），一次创建、全员共享，不影响现有 A/B/C/D 客户分类
            </p>
          </div>
        </div>
        <span class="rounded-full bg-[#F2F2F7] px-2.5 py-0.5 text-[11.5px] font-semibold text-[#6E6E73]">
          共 {{ natures.length }} 个
        </span>
      </div>

      <div class="set-creator">
        <div class="flex items-center gap-1.5">
          <button
            v-for="c in PRESET_COLORS"
            :key="c"
            type="button"
            class="set-dot-pick"
            :style="{
              background: c,
              boxShadow: newNatureColor === c ? `0 0 0 2px #fff, 0 0 0 3.5px ${c}` : 'none',
            }"
            @click="newNatureColor = c"
          />
        </div>
        <Input
          v-model:value="newNatureName"
          :maxlength="24"
          placeholder="输入新客户性质名称（单选），按回车即创建…"
          class="flex-1"
          @press-enter="handleQuickAddNature"
        />
        <button
          type="button"
          class="set-add-btn"
          :disabled="creatingNature"
          @click="handleQuickAddNature"
        >
          <IconifyIcon icon="lucide:plus" class="size-3.5" />
          <span>添加性质</span>
        </button>
      </div>
      <p class="mt-1.5 mb-0 text-[11.5px] leading-relaxed text-[#86868B]">
        客户性质为单选，每个性质只能填写一个名称；需要多个名称请分别创建。
      </p>

      <Spin :spinning="natureLoading">
        <div v-if="natures.length === 0 && !natureLoading" class="set-empty">
          暂未创建客户性质，可在上方输入名称自定义添加
        </div>
        <div v-else class="mt-3.5 flex flex-wrap gap-2">
          <div
            v-for="n in natures"
            :key="n.id"
            class="set-tag-pill"
            :style="{
              borderColor: `${n.color || '#0071E3'}30`,
              background: `${n.color || '#0071E3'}10`,
            }"
          >
            <span
              class="size-2.5 rounded-full"
              :style="{ background: n.color || '#0071E3' }"
            />
            <button
              type="button"
              class="set-tag-label"
              :style="{ color: n.color || '#1D1D1F' }"
              title="点击修改名称或颜色"
              @click="openEditNature(n)"
            >
              {{ n.name }}
            </button>
            <Popconfirm
              :title="`确定删除客户性质「${n.name}」吗？（已关联客户的性质将置空）`"
              ok-text="删除"
              cancel-text="取消"
              @confirm="handleRemoveNature(n.id)"
            >
              <button type="button" class="set-tag-del" title="删除客户性质">
                <IconifyIcon icon="lucide:x" class="size-3" />
              </button>
            </Popconfirm>
          </div>
        </div>
      </Spin>
    </section>

    <!-- ==================== 4. 客户公海自动回收规则 ==================== -->
    <section v-else class="set-section">
      <PoolConfig />
    </section>

    <!-- 编辑标签 / 客户性质弹窗 -->
    <Modal
      v-model:open="editOpen"
      :title="editForm.kind === 'nature' ? '修改客户性质' : '修改客户标签'"
      :width="380"
      centered
      :confirm-loading="editSaving"
      ok-text="保存"
      cancel-text="取消"
      wrap-class-name="ap-modal-sheet"
      @ok="handleSaveEdit"
    >
      <div class="flex flex-col gap-3 py-2">
        <div>
          <div class="mb-1 text-[12px] font-semibold text-[#3A3A3C]">
            {{ editForm.kind === 'nature' ? '客户性质名称' : '标签名称' }}
          </div>
          <Input
            v-model:value="editForm.name"
            :maxlength="editForm.kind === 'nature' ? 24 : TAG_NAME_MAX_LENGTH"
          />
        </div>
        <div>
          <div class="mb-1.5 text-[12px] font-semibold text-[#3A3A3C]">显示色彩</div>
          <div class="flex gap-2">
            <button
              v-for="c in PRESET_COLORS"
              :key="c"
              type="button"
              class="set-dot-pick"
              :style="{
                background: c,
                boxShadow:
                  editForm.color === c ? `0 0 0 2px #fff, 0 0 0 3.5px ${c}` : 'none',
              }"
              @click="editForm.color = c"
            />
          </div>
        </div>
      </div>
    </Modal>
  </div>
</template>

<style scoped>
.set-stack {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.set-seg {
  display: inline-flex;
  flex-wrap: wrap;
  gap: 4px;
  align-self: flex-start;
  padding: 4px;
  background: rgb(118 118 128 / 11%);
  border-radius: 12px;
}

.set-seg-btn {
  display: inline-flex;
  gap: 6px;
  align-items: center;
  height: 31px;
  padding: 0 13px;
  font-size: 12.5px;
  font-weight: 600;
  color: #6e6e73;
  cursor: pointer;
  background: transparent;
  border: none;
  border-radius: 9px;
  transition: all 0.15s ease;
}

.set-seg-btn.on {
  color: #1d1d1f;
  background: #fff;
  box-shadow: 0 1px 3px rgb(0 0 0 / 8%);
}

.set-section {
  padding: 16px 18px;
  background: rgb(255 255 255 / 90%);
  border: 0.5px solid rgb(60 60 67 / 10%);
  border-radius: 16px;
  box-shadow: 0 1px 3px rgb(0 0 0 / 3%);
}

.set-badge {
  display: grid;
  flex: none;
  place-items: center;
  width: 36px;
  height: 36px;
  border-radius: 10px;
}

.set-badge.is-blue {
  color: #0071e3;
  background: #e8f2ff;
}

.set-badge.is-purple {
  color: #af52de;
  background: #f5ebfc;
}

.set-creator {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
  align-items: center;
  padding: 10px 12px;
  background: #f5f5f7;
  border-radius: 12px;
}

.set-dot-pick {
  width: 18px;
  height: 18px;
  cursor: pointer;
  border: none;
  border-radius: 999px;
  transition: transform 0.14s ease;
}

.set-dot-pick:hover {
  transform: scale(1.12);
}

.set-add-btn {
  display: inline-flex;
  gap: 4px;
  align-items: center;
  height: 32px;
  padding: 0 13px;
  font-size: 12px;
  font-weight: 600;
  color: #fff;
  cursor: pointer;
  background: #0071e3;
  border: none;
  border-radius: 9px;
  transition: background 0.15s ease;
}

.set-add-btn:hover:not(:disabled) {
  background: #0077ed;
}

.set-add-btn:disabled {
  cursor: not-allowed;
  background: #c7c7cc;
}

.set-sug-chip {
  padding: 2px 9px;
  font-size: 11px;
  font-weight: 500;
  color: #3a3a3c;
  cursor: pointer;
  background: #fff;
  border: 0.5px solid rgb(60 60 67 / 14%);
  border-radius: 999px;
  transition: all 0.14s ease;
}

.set-sug-chip:hover {
  color: #0071e3;
  border-color: #0071e3;
}

.set-empty {
  padding: 18px 0 6px;
  font-size: 12.5px;
  color: #86868b;
  text-align: center;
}

.set-tag-pill {
  display: inline-flex;
  gap: 6px;
  align-items: center;
  height: 30px;
  padding: 0 8px 0 11px;
  border: 1px solid transparent;
  border-radius: 999px;
  transition: transform 0.14s ease;
}

.set-tag-pill:hover {
  transform: translateY(-1px);
}

.set-tag-label {
  padding: 0;
  font-size: 12.5px;
  font-weight: 600;
  cursor: pointer;
  background: transparent;
  border: none;
}

.set-tag-del {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 18px;
  height: 18px;
  color: #86868b;
  cursor: pointer;
  background: transparent;
  border: none;
  border-radius: 999px;
}

.set-tag-del:hover {
  color: #d70015;
  background: rgb(255 59 48 / 12%);
}
</style>
