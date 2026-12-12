<script lang="ts">
import type { CrmDemandProductApi } from '#/api/crm/demandProduct';

import { ref } from 'vue';

import { useAccessStore, useUserStore } from '@vben/stores';

import { getDemandProductList } from '#/api/crm/demandProduct';

/** 模块级共享选项缓存（按租户+用户隔离，切换租户或重新登录自动失效） */
export const sharedDemandProducts = ref<CrmDemandProductApi.Item[]>([]);
/** 加载中 / 加载失败（区分"没配置产品"和"接口失败"，失败时可重试） */
export const demandProductsLoading = ref(false);
export const demandProductsError = ref(false);
let loadedScopeKey = '';
let inflight: null | Promise<CrmDemandProductApi.Item[]> = null;

function currentScopeKey(): string {
  try {
    const accessStore = useAccessStore();
    const userStore = useUserStore();
    return `${accessStore.tenantId ?? ''}:${userStore.userInfo?.id ?? ''}`;
  } catch {
    return '';
  }
}

export async function refreshDemandProducts(force = false) {
  const scopeKey = currentScopeKey();
  if (scopeKey !== loadedScopeKey) {
    sharedDemandProducts.value = [];
    loadedScopeKey = '';
    inflight = null;
  }
  if (!force && loadedScopeKey === scopeKey && sharedDemandProducts.value.length > 0) {
    return sharedDemandProducts.value;
  }
  if (!force && inflight) return inflight;
  demandProductsLoading.value = true;
  demandProductsError.value = false;
  inflight = getDemandProductList(true)
    .then((rows) => {
      sharedDemandProducts.value = Array.isArray(rows) ? rows : [];
      loadedScopeKey = scopeKey;
      return sharedDemandProducts.value;
    })
    .catch(() => {
      demandProductsError.value = true;
      return sharedDemandProducts.value;
    })
    .finally(() => {
      inflight = null;
      demandProductsLoading.value = false;
    });
  return inflight;
}

export function resolveDemandProductNames(ids?: number[]): string[] {
  if (!Array.isArray(ids) || !ids.length) return [];
  const byId = new Map(sharedDemandProducts.value.map((p) => [p.id, p.name]));
  return ids.map((id) => byId.get(id)).filter((n): n is string => Boolean(n));
}
</script>

<script lang="ts" setup>
import { computed, onMounted } from 'vue';

import { useAccess } from '@vben/access';
import { IconifyIcon } from '@vben/icons';

import { message, Select } from 'ant-design-vue';

import { createDemandProduct } from '#/api/crm/demandProduct';

// 模板只能访问 setup 作用域的绑定，这里把模块级状态显式暴露
const loadingDemand = demandProductsLoading;
const errorDemand = demandProductsError;
const retryDemand = () => refreshDemandProducts(true);

const props = withDefaults(
  defineProps<{
    allowCreate?: boolean;
    disabled?: boolean;
    modelValue?: number[];
    placeholder?: string;
    size?: 'large' | 'middle' | 'small';
  }>(),
  {
    allowCreate: true,
    disabled: false,
    modelValue: () => [],
    placeholder: '搜索或选择需求产品',
    size: 'middle',
  },
);

const emit = defineEmits<{
  change: [ids: number[], names: string[]];
  'update:modelValue': [ids: number[]];
}>();

const userStore = useUserStore();
const { hasAccessByCodes } = useAccess();

const canCreate = computed(() => {
  if (!props.allowCreate) return false;
  const isAdmin = (userStore.userRoles ?? []).some(
    (r) => r === 'tenant_admin' || r === 'super_admin',
  );
  return (
    isAdmin ||
    hasAccessByCodes([
      'crm:customer:create',
      'crm:customer:update',
      'channel:ai:config',
    ])
  );
});

const searchText = ref('');
const creating = ref(false);

const selectedSet = computed(() => new Set(props.modelValue || []));

const selectOptions = computed(() =>
  sharedDemandProducts.value
    .filter((item) => item.status === 0 || selectedSet.value.has(item.id))
    .map((item) => ({
      value: item.id,
      label: item.status === 0 ? item.name : `${item.name}（已停用）`,
      rawName: item.name,
      disabled: item.status !== 0 && !selectedSet.value.has(item.id),
    })),
);

function filterOption(input: string, option: any) {
  const q = input.trim().toLowerCase();
  if (!q) return true;
  return String(option?.rawName || option?.label || '')
    .toLowerCase()
    .includes(q);
}

const hasMatchedOption = computed(() => {
  const q = searchText.value.trim().toLowerCase();
  if (!q) return selectOptions.value.length > 0;
  return selectOptions.value.some((opt) =>
    opt.rawName.toLowerCase().includes(q),
  );
});

const exactMatchItem = computed(() => {
  const q = searchText.value.trim().toLowerCase();
  if (!q) return undefined;
  return sharedDemandProducts.value.find(
    (item) => item.status === 0 && item.name.trim().toLowerCase() === q,
  );
});

function handleChange(val: any) {
  const ids = Array.isArray(val) ? val.map(Number).filter(Boolean) : [];
  emit('update:modelValue', ids);
  emit('change', ids, resolveDemandProductNames(ids));
}

function handleSearch(val: string) {
  searchText.value = val;
}

async function handleQuickCreate() {
  const name = searchText.value.trim();
  if (!name || creating.value || !canCreate.value) return;
  creating.value = true;
  try {
    const existed = exactMatchItem.value;
    const item = await createDemandProduct(name);
    if (!item?.id) return;
    const idx = sharedDemandProducts.value.findIndex((p) => p.id === item.id);
    if (idx >= 0) {
      sharedDemandProducts.value[idx] = item;
    } else {
      sharedDemandProducts.value = [...sharedDemandProducts.value, item];
    }
    const current = Array.isArray(props.modelValue) ? props.modelValue : [];
    const next = current.includes(item.id) ? current : [...current, item.id];
    emit('update:modelValue', next);
    emit('change', next, resolveDemandProductNames(next));
    searchText.value = '';
    message.success(
      existed
        ? `已选用公司产品「${item.name}」`
        : `已新增公司产品「${item.name}」并自动选中（保存表单后生效）`,
    );
  } finally {
    creating.value = false;
  }
}

onMounted(() => {
  void refreshDemandProducts();
});
</script>

<template>
  <Select
    :value="modelValue"
    mode="multiple"
    show-search
    allow-clear
    :disabled="disabled"
    :size="size"
    :filter-option="filterOption"
    :search-value="searchText"
    :options="selectOptions"
    :placeholder="placeholder"
    :loading="loadingDemand"
    class="w-full"
    @search="handleSearch"
    @change="handleChange"
    @blur="searchText = ''"
  >
    <template #dropdownRender="{ menuNode }">
      <component :is="menuNode" />
      <div
        v-if="searchText.trim() && canCreate && !exactMatchItem && hasMatchedOption"
        class="border-t border-black/[0.06] px-2.5 py-2"
      >
        <button
          type="button"
          class="flex w-full cursor-pointer items-center justify-center gap-1 rounded-lg border-none bg-[#EBF5FF] px-3 py-1.5 text-[12px] font-semibold text-[#0071E3] transition hover:bg-[#DCEEFF] disabled:opacity-60"
          :disabled="creating"
          @mousedown.prevent
          @click="handleQuickCreate"
        >
          <IconifyIcon icon="lucide:plus" class="size-3.5" />
          <span>{{ creating ? '新增中…' : `新增产品「${searchText.trim()}」` }}</span>
        </button>
      </div>
    </template>
    <template #notFoundContent>
      <div class="flex flex-col items-center gap-2 px-3 py-4 text-center">
        <span class="text-[12.5px] text-[#6E6E73]">
          {{ errorDemand ? '产品列表加载失败' : searchText.trim() ? '未找到匹配产品' : '暂无可选产品' }}
        </span>
        <button
          v-if="errorDemand"
          type="button"
          class="cursor-pointer rounded-lg border-none bg-[#EBF5FF] px-3 py-1 text-[12px] font-semibold text-[#0071E3]"
          @mousedown.prevent
          @click="retryDemand()"
        >
          点击重试
        </button>
        <template v-if="searchText.trim() && canCreate">
          <button
            type="button"
            class="inline-flex cursor-pointer items-center gap-1 rounded-lg border-none bg-[#0071E3] px-3.5 py-1.5 text-[12.5px] font-semibold text-white transition hover:bg-[#0062C4] disabled:opacity-60"
            :disabled="creating"
            @mousedown.prevent
            @click="handleQuickCreate"
          >
            <IconifyIcon icon="lucide:plus" class="size-3.5" />
            <span>{{ creating ? '新增中…' : `新增产品「${searchText.trim()}」` }}</span>
          </button>
          <span class="text-[11px] text-[#86868B]">
            新增后自动选中，可供团队使用；保存表单后绑定到当前记录
          </span>
        </template>
      </div>
    </template>
  </Select>
</template>
