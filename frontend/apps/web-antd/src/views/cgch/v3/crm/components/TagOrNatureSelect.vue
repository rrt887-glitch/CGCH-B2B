<script lang="ts" setup>
/**
 * 客户标签（多选） / 客户性质（单选）统一选择器：
 * - 企业无任何已建选项时，仅显示「+ 创建新标签 / + 创建新客户性质」快捷入口；
 * - 已有选项时在下拉框底部提供内联创建入口；
 * - 创建成功后自动选中、触发 change（客户资料页可即时保存）并通知父级刷新全员共享列表。
 */
import { computed, defineComponent, ref } from 'vue';

import { IconifyIcon } from '@vben/icons';

import { Button, Input, message, Select } from 'ant-design-vue';

import { createCustomerNature, createTreeNode } from '#/api/crm/cgch';

import {
  hasTagSeparator,
  splitTagInput,
  TAG_INPUT_MAX_LENGTH,
} from './tag-input';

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

export interface OptionItem {
  color?: string;
  id?: number;
  name: string;
}

const props = withDefaults(
  defineProps<{
    kind: 'nature' | 'tag';
    modelValue?: number | number[];
    options?: OptionItem[];
    placeholder?: string;
  }>(),
  {
    modelValue: undefined,
    options: () => [],
    placeholder: '',
  },
);

const emit = defineEmits<{
  change: [val: number | number[] | undefined];
  created: [item: { color: string; id: number; name: string }];
  'update:modelValue': [val: number | number[] | undefined];
}>();

const PALETTE = [
  '#0071E3',
  '#34C759',
  '#FF9500',
  '#AF52DE',
  '#5856D6',
  '#0D9488',
  '#FF2D55',
  '#FF3B30',
];

const isTag = computed(() => props.kind === 'tag');
const createLabel = computed(() =>
  isTag.value ? '+ 创建新标签' : '+ 创建新客户性质',
);
const emptyPlaceholder = computed(
  () =>
    props.placeholder ||
    (isTag.value ? '选择或创建客户标签' : '选择或创建客户性质'),
);

const list = computed(() => props.options ?? []);
const adding = ref(false);
const saving = ref(false);
const newName = ref('');
const newColor = ref(PALETTE[0]!);

function onSelectChange(val: any) {
  const next = isTag.value
    ? Array.isArray(val)
      ? val.map(Number)
      : []
    : val === undefined || val === null || val === ''
      ? undefined
      : Number(val);
  emit('update:modelValue', next);
  emit('change', next);
}

async function handleCreate() {
  if (saving.value) return;
  // 标签：一次可输入多个（逗号 / 顿号 / 分号 / 换行分隔），逐个匹配或创建后统一选中
  if (isTag.value) {
    await handleCreateTags();
    return;
  }
  const raw = newName.value;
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
  const dup = list.value.find(
    (x) => x.name.trim().toLowerCase() === name.toLowerCase(),
  );
  if (dup?.id) {
    selectCreatedId(dup.id);
    newName.value = '';
    adding.value = false;
    message.info(`「${dup.name}」已存在，已为您自动选中`);
    return;
  }
  saving.value = true;
  try {
    const color = newColor.value || PALETTE[0]!;
    const id = await createCustomerNature({ name, color, sort: 0 });
    newName.value = '';
    adding.value = false;
    emit('created', { id, name, color });
    selectCreatedId(id);
    message.success(`已创建客户性质「${name}」`);
  } finally {
    saving.value = false;
  }
}

async function handleCreateTags() {
  const names = splitTagInput(newName.value);
  if (names.length === 0) {
    message.warning('请输入标签名称');
    return;
  }
  saving.value = true;
  const color = newColor.value || PALETTE[0]!;
  const pickedIds: number[] = [];
  const createdNames: string[] = [];
  const existingNames: string[] = [];
  let lastCreated: undefined | { color: string; id: number; name: string };
  let failedName = '';
  let failedRemaining = 0;
  let failedNames: string[] = [];
  try {
    for (const [index, name] of names.entries()) {
      // 已有标签（大小写不敏感）直接复用，不重复创建
      const dup = list.value.find(
        (x) => x.id && x.name.trim().toLowerCase() === name.toLowerCase(),
      );
      if (dup?.id) {
        pickedIds.push(dup.id);
        existingNames.push(dup.name);
        continue;
      }
      try {
        const id = await createTreeNode('tag', {
          name,
          color,
          parentId: 0,
          sort: 0,
        });
        pickedIds.push(id);
        createdNames.push(name);
        lastCreated = { id, name, color };
      } catch {
        // 某个创建失败即停止后续创建，已成功的继续保留并选中
        failedName = name;
        failedRemaining = names.length - index - 1;
        failedNames = names.slice(index);
        break;
      }
    }
  } finally {
    saving.value = false;
  }
  // 无论成功还是部分失败：把本次新增 / 匹配到的 id 一次性合并选中
  if (lastCreated) emit('created', lastCreated);
  selectTagIds(pickedIds);
  if (failedName) {
    // 部分失败：把失败及未创建的名称回填并保持创建区展开，用户可直接重试
    newName.value = failedNames.join('、');
    adding.value = true;
    const createdText =
      createdNames.length > 0 ? `已创建 ${createdNames.length} 个标签并选中，` : '';
    const restText =
      failedRemaining > 0 ? `，其余 ${failedRemaining} 个未创建` : '';
    message.warning(`${createdText}创建标签「${failedName}」失败${restText}`);
    return;
  }
  // 输入框清空、收起内联创建区，避免停留在保存中
  newName.value = '';
  adding.value = false;
  if (createdNames.length === 0) {
    message.info(
      existingNames.length === 1
        ? `「${existingNames[0]}」已存在，已为您自动选中`
        : `已存在 ${existingNames.length} 个标签，已为您自动选中`,
    );
    return;
  }
  const existingText =
    existingNames.length > 0
      ? `，另有 ${existingNames.length} 个已存在并自动选中`
      : '';
  message.success(`已创建 ${createdNames.length} 个标签并选中${existingText}`);
}

/** 多选标签：把一批 id 去重后合并进 modelValue，只 emit 一次 change，避免父级重复保存 */
function selectTagIds(ids: number[]) {
  if (ids.length === 0) return;
  const cur = Array.isArray(props.modelValue) ? [...props.modelValue] : [];
  for (const id of ids) {
    if (!cur.includes(id)) cur.push(id);
  }
  emit('update:modelValue', cur);
  emit('change', cur);
}

function selectCreatedId(id: number) {
  if (isTag.value) {
    const cur = Array.isArray(props.modelValue) ? [...props.modelValue] : [];
    if (!cur.includes(id)) cur.push(id);
    emit('update:modelValue', cur);
    emit('change', cur);
  } else {
    emit('update:modelValue', id);
    emit('change', id);
  }
}
</script>

<template>
  <!-- 未创建任何选项时仅显示创建入口 -->
  <div v-if="list.length === 0" class="w-full">
    <div
      v-if="adding"
      class="flex flex-wrap items-center gap-1.5 rounded-lg border border-[#0071E3]/40 bg-[#F5F9FF] p-1.5"
    >
      <div class="flex items-center gap-1">
        <button
          v-for="c in PALETTE.slice(0, 6)"
          :key="c"
          type="button"
          class="size-3.5 cursor-pointer rounded-full border-0 p-0"
          :style="{
            background: c,
            boxShadow:
              newColor === c ? `0 0 0 1.5px #fff, 0 0 0 3px ${c}` : 'none',
          }"
          @click="newColor = c"
        />
      </div>
      <Input
        v-model:value="newName"
        size="small"
        :maxlength="isTag ? TAG_INPUT_MAX_LENGTH : 24"
        :placeholder="
          isTag ? '输入标签名称，多个用逗号、顿号、分号或换行分隔后回车' : '输入客户性质后回车'
        "
        class="min-w-[120px] flex-1"
        @press-enter="handleCreate"
      />
      <Button size="small" type="primary" :loading="saving" @click="handleCreate">
        保存
      </Button>
      <Button size="small" type="text" @click="adding = false">取消</Button>
    </div>
    <button
      v-else
      type="button"
      class="inline-flex h-8 w-full cursor-pointer items-center justify-center gap-1 rounded-lg border border-dashed border-[#0071E3]/45 bg-[#F5F9FF]/60 px-3 text-xs font-medium text-[#0071E3] transition hover:bg-[#EBF4FF]"
      @click="adding = true"
    >
      <IconifyIcon icon="lucide:plus" class="size-3.5" />
      <span>{{ createLabel.replace(/^\+\s*/, '') }}</span>
    </button>
  </div>

  <!-- 已有选项时：下拉选择 + 底部内联创建 -->
  <Select
    v-else
    :value="modelValue"
    :mode="isTag ? 'multiple' : undefined"
    allow-clear
    show-search
    option-filter-prop="label"
    :placeholder="emptyPlaceholder"
    :options="list.map((o) => ({ label: o.name, value: o.id }))"
    class="w-full"
    @change="onSelectChange"
    @dropdown-visible-change="
      (open: boolean) => {
        if (!open) {
          adding = false;
          newName = '';
        }
      }
    "
  >
    <template #dropdownRender="{ menuNode: menu }">
      <VNodes :vnodes="menu" />
      <div
        class="mt-1 border-t border-black/[0.06] px-2 pb-1 pt-2"
        @mousedown.prevent
      >
        <div v-if="adding" class="flex flex-col gap-1.5">
          <div class="flex items-center gap-1.5">
            <Input
              v-model:value="newName"
              size="small"
              :maxlength="isTag ? TAG_INPUT_MAX_LENGTH : 24"
              :placeholder="
                isTag ? '输入新标签名，多个用逗号、顿号、分号或换行分隔' : '输入新客户性质'
              "
              class="flex-1"
              @mousedown.stop
              @press-enter="handleCreate"
            />
            <Button
              size="small"
              type="primary"
              :loading="saving"
              @click="handleCreate"
            >
              创建
            </Button>
          </div>
          <div class="flex items-center justify-between">
            <div class="flex items-center gap-1">
              <button
                v-for="c in PALETTE"
                :key="c"
                type="button"
                class="size-3.5 cursor-pointer rounded-full border-0 p-0"
                :style="{
                  background: c,
                  boxShadow:
                    newColor === c
                      ? `0 0 0 1.5px #fff, 0 0 0 3px ${c}`
                      : 'none',
                }"
                @click="newColor = c"
              />
            </div>
            <button
              type="button"
              class="cursor-pointer border-0 bg-transparent text-[11px] text-[#86868B]"
              @click="adding = false"
            >
              取消
            </button>
          </div>
        </div>
        <button
          v-else
          type="button"
          class="flex w-full cursor-pointer items-center gap-1 rounded-md border-0 bg-transparent px-1.5 py-1 text-left text-xs font-medium text-[#0071E3] hover:bg-[#F0F7FF]"
          @click="adding = true"
        >
          <IconifyIcon icon="lucide:plus" class="size-3.5" />
          <span>{{ createLabel.replace(/^\+\s*/, '') }}</span>
        </button>
      </div>
    </template>
  </Select>
</template>
