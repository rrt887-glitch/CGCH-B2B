<script lang="ts" setup>
import type {
  CrmDedupScope,
  CrmDuplicateCustomerItem,
  CrmDuplicateGroup,
} from '#/api/crm/customer';

import { computed, reactive, ref, watch } from 'vue';

import { DICT_TYPE } from '@vben/constants';
import { getDictOptions } from '@vben/hooks';
import { IconifyIcon } from '@vben/icons';

import { Empty, message, Modal, Radio, Spin } from 'ant-design-vue';
import dayjs from 'dayjs';

import {
  getDedupScopeOptions,
  getDuplicateCustomerGroups,
  mergeAllDuplicateCustomers,
  mergeDuplicateCustomers,
} from '#/api/crm/customer';

const props = defineProps<{
  open: boolean;
  /** 管理员/全公司数据范围角色可额外切换「全公司客户」去重，默认仍只扫自己名下 */
  canAllScope?: boolean;
}>();

const emit = defineEmits<{
  (e: 'update:open', value: boolean): void;
  (e: 'merged'): void;
}>();

const scope = ref<CrmDedupScope>('mine');
/** 是否显示「全公司客户」切换：以服务端 scope-options 为准（管理员或「全部数据权限」角色） */
const allScopeAllowed = ref(!!props.canAllScope);
const scopeLabel = computed(() =>
  scope.value === 'all' ? '全公司客户' : '我名下的客户',
);
const loading = ref(false);
const mergingAll = ref(false);
const mergingGroupIdx = ref<number | null>(null);
const groups = ref<CrmDuplicateGroup[]>([]);
const selectedMaster = reactive<Record<number, number>>({});

const sourceOptions = computed(() =>
  getDictOptions(DICT_TYPE.CRM_CUSTOMER_SOURCE, 'number'),
);

function sourceLabel(source?: number) {
  if (!source) return '未知来源';
  return (
    sourceOptions.value.find((o) => Number(o.value) === Number(source))
      ?.label || `来源#${source}`
  );
}

const totalRedundantCount = computed(() =>
  groups.value.reduce((sum, g) => sum + Math.max(0, g.customers.length - 1), 0),
);

const totalInvolvedCount = computed(() =>
  groups.value.reduce((sum, g) => sum + g.customers.length, 0),
);

async function loadGroups() {
  loading.value = true;
  try {
    const list = (await getDuplicateCustomerGroups(scope.value)) || [];
    groups.value = list;
    for (const key of Object.keys(selectedMaster)) {
      delete selectedMaster[Number(key)];
    }
    list.forEach((g, idx) => {
      selectedMaster[idx] = g.recommendedMasterId;
    });
  } finally {
    loading.value = false;
  }
}

async function loadScopeOptions() {
  try {
    const res = await getDedupScopeOptions();
    allScopeAllowed.value = !!res?.allAllowed;
  } catch {
    // 接口失败时退回父组件按角色给的值，保守处理
    allScopeAllowed.value = !!props.canAllScope;
  }
}

watch(
  () => props.open,
  (val) => {
    if (val) {
      scope.value = 'mine';
      void loadScopeOptions();
      void loadGroups();
    }
  },
);

function switchScope(next: CrmDedupScope) {
  if (scope.value === next || loading.value || mergingAll.value) return;
  scope.value = next;
  void loadGroups();
}

async function handleMergeGroup(idx: number, group: CrmDuplicateGroup) {
  const masterId = selectedMaster[idx] || group.recommendedMasterId;
  const duplicateIds = group.customers
    .map((c) => c.id)
    .filter((id) => id !== masterId);
  if (!duplicateIds.length) return;
  mergingGroupIdx.value = idx;
  try {
    const merged = await mergeDuplicateCustomers(masterId, duplicateIds, scope.value);
    message.success(
      `已安全合并 ${merged} 条重复客户，聊天记录与跟进小记均已迁移至主客户`,
    );
    emit('merged');
    await loadGroups();
  } finally {
    mergingGroupIdx.value = null;
  }
}

function handleMergeAll() {
  if (!groups.value.length || mergingAll.value) return;
  Modal.confirm({
    title: `确认一键安全合并「${scopeLabel.value}」全部重复记录？`,
    content: `将按每组「推荐保留」的主客户自动合并「${scopeLabel.value}」中有「联系电话 / 客户邮箱」证据的重复组，仅同名（需人工确认）的组会跳过；共发现 ${groups.value.length} 组。所有聊天会话、邮件、跟进小记、联系人、商机/订单以及备注与需求产品都会完整迁移保留，不会丢失数据。`,
    okText: '确认合并',
    cancelText: '取消',
    async onOk() {
      mergingAll.value = true;
      try {
        const res = await mergeAllDuplicateCustomers(scope.value);
        const skipped = Number(res.skippedNameOnlyGroups || 0);
        message.success(
          `已完成 ${res.groupCount} 组去重，共安全合并 ${res.mergedCount} 条重复客户` +
            (skipped > 0 ? `；另有 ${skipped} 组仅同名，需人工确认后逐组合并` : ''),
        );
        emit('merged');
        await loadGroups();
      } finally {
        mergingAll.value = false;
      }
    },
  });
}

/** 该组是否只有「同名」证据（没有电话/邮箱强证据）：一键合并会跳过，需人工确认 */
function isNameOnlyGroup(g: CrmDuplicateGroup) {
  return !g.reasons.some((r) => r === '联系电话' || r === '客户邮箱');
}

function contactSummary(c: CrmDuplicateCustomerItem) {
  return [c.email, c.whatsapp || c.mobile || c.telephone]
    .filter(Boolean)
    .join(' · ');
}
</script>

<template>
  <Modal
    :open="open"
    title="历史重复客户去重清理"
    :width="820"
    centered
    :footer="null"
    wrap-class-name="ap-modal-sheet"
    @update:open="(v) => emit('update:open', v)"
  >
    <div class="flex flex-col gap-3.5 py-1">
      <div
        v-if="allScopeAllowed"
        class="flex items-center justify-between gap-3 rounded-xl border border-black/[0.06] bg-white px-3.5 py-2"
      >
        <div class="text-[12px] text-[#6E6E73]">
          扫描范围：默认仅扫描<b class="text-[#1D1D1F]">自己名下</b>的客户，避免误合其他成员正在跟进的客户
        </div>
        <div class="inline-flex shrink-0 rounded-lg bg-[#F2F2F7] p-0.5 text-[12px]">
          <button
            type="button"
            class="rounded-md px-2.5 py-1 font-medium transition"
            :class="
              scope === 'mine'
                ? 'bg-white text-[#1D1D1F] shadow-sm'
                : 'text-[#6E6E73] hover:text-[#1D1D1F]'
            "
            @click="switchScope('mine')"
          >
            我的客户
          </button>
          <button
            type="button"
            class="rounded-md px-2.5 py-1 font-medium transition"
            :class="
              scope === 'all'
                ? 'bg-white text-[#1D1D1F] shadow-sm'
                : 'text-[#6E6E73] hover:text-[#1D1D1F]'
            "
            @click="switchScope('all')"
          >
            全公司客户
          </button>
        </div>
      </div>

      <div
        class="flex flex-wrap items-center justify-between gap-3 rounded-xl border border-black/[0.06] bg-[#F5F5F7] px-4 py-3"
      >
        <div class="min-w-0 flex-1 text-[12.5px] leading-relaxed text-[#3A3A3C]">
          <div class="font-semibold text-[#1D1D1F]">
            <template v-if="loading">正在扫描{{ scopeLabel }}中的重复记录…</template>
            <template v-else-if="groups.length">
              {{ scopeLabel }}共发现 <b class="text-[#0071E3]">{{ groups.length }}</b> 组重复
              （涉及 {{ totalInvolvedCount }} 条记录，可安全合并
              <b class="text-[#D97706]">{{ totalRedundantCount }}</b> 条冗余记录）
            </template>
            <template v-else>{{ scopeLabel }}中没有发现历史重复客户</template>
          </div>
          <div class="mt-0.5 text-[11.5px] text-[#6E6E73]">
            合并时自动补全主客户空白字段与备注，并把聊天会话、邮件、跟进小记、联系人、商机与订单全部迁移至主客户，不会丢失任何数据。
            一键合并只自动处理有<b>电话/邮箱</b>证据的组；仅同名的组请核对后逐组人工合并。
          </div>
        </div>
        <div class="flex shrink-0 items-center gap-2">
          <button
            type="button"
            class="inline-flex items-center gap-1.5 rounded-lg border border-black/[0.1] bg-white px-3 py-1.5 text-[12.5px] font-medium text-[#1D1D1F] hover:bg-[#FAFAFA]"
            :disabled="loading || mergingAll"
            @click="loadGroups"
          >
            <IconifyIcon icon="lucide:refresh-cw" class="size-3.5" />
            <span>重新扫描</span>
          </button>
          <button
            v-if="groups.length > 0"
            type="button"
            class="inline-flex items-center gap-1.5 rounded-lg bg-[#0071E3] px-3.5 py-1.5 text-[12.5px] font-semibold text-white hover:bg-[#0062C4] disabled:opacity-50"
            :disabled="loading || mergingAll || mergingGroupIdx !== null"
            title="仅自动合并有联系电话/客户邮箱证据的组；仅同名的组需人工逐组确认"
            @click="handleMergeAll"
          >
            <IconifyIcon icon="lucide:sparkles" class="size-3.5" />
            <span>{{ mergingAll ? '合并中…' : '一键安全合并全部' }}</span>
          </button>
        </div>
      </div>

      <Spin :spinning="loading">
        <div
          v-if="!loading && groups.length === 0"
          class="flex flex-col items-center justify-center py-10"
        >
          <Empty
            :image="Empty.PRESENTED_IMAGE_SIMPLE"
            :description="`${scopeLabel}资料很干净，暂未检测到同邮箱、同电话或同名重复客户`"
          />
        </div>

        <div
          v-else
          class="flex max-h-[58vh] flex-col gap-3 overflow-y-auto pr-1"
        >
          <div
            v-for="(group, gIdx) in groups"
            :key="group.customers.map((c) => c.id).join('-')"
            class="rounded-xl border border-black/[0.08] bg-white p-3.5"
          >
            <div class="mb-2.5 flex flex-wrap items-center justify-between gap-2">
              <div class="flex flex-wrap items-center gap-1.5 text-[12.5px]">
                <span class="font-semibold text-[#1D1D1F]">
                  第 {{ gIdx + 1 }} 组（{{ group.customers.length }} 条重复）
                </span>
                <span
                  v-for="r in group.reasons"
                  :key="r"
                  class="rounded-full bg-[#FFF2ED] px-2 py-0.5 text-[11px] font-medium text-[#C93400]"
                >
                  {{ r }}重复
                </span>
                <span
                  v-if="isNameOnlyGroup(group)"
                  class="rounded-full bg-[#FFF7E6] px-2 py-0.5 text-[11px] font-medium text-[#B25E09]"
                >
                  仅同名 · 需人工确认
                </span>
              </div>
              <button
                type="button"
                class="inline-flex items-center gap-1 rounded-lg border border-[#0071E3]/30 bg-[#F0F7FF] px-3 py-1 text-[12px] font-semibold text-[#0071E3] hover:bg-[#E0EFFF] disabled:opacity-50"
                :disabled="mergingAll || mergingGroupIdx !== null"
                @click="handleMergeGroup(gIdx, group)"
              >
                <span>{{
                  mergingGroupIdx === gIdx ? '合并中…' : '合并此组'
                }}</span>
              </button>
            </div>

            <Radio.Group
              v-model:value="selectedMaster[gIdx]"
              class="flex w-full flex-col gap-2"
            >
              <div
                v-for="c in group.customers"
                :key="c.id"
                class="flex cursor-pointer items-start gap-2.5 rounded-lg border px-3 py-2.5 transition"
                :class="
                  selectedMaster[gIdx] === c.id
                    ? 'border-[#0071E3] bg-[#F5FAFF]'
                    : 'border-black/[0.06] bg-[#FAFAFB] hover:border-black/[0.14]'
                "
                @click="selectedMaster[gIdx] = c.id"
              >
                <Radio :value="c.id" class="mt-0.5" />
                <div class="min-w-0 flex-1 text-[12px]">
                  <div class="flex flex-wrap items-center gap-1.5">
                    <span class="font-semibold text-[#1D1D1F]">
                      {{ c.name }}
                    </span>
                    <span
                      v-if="c.id === group.recommendedMasterId"
                      class="rounded bg-[#E6F4EA] px-1.5 py-0.5 text-[10.5px] font-semibold text-[#137333]"
                    >
                      推荐保留
                    </span>
                    <span
                      v-if="c.dealStatus"
                      class="rounded bg-[#FEF7E0] px-1.5 py-0.5 text-[10.5px] font-semibold text-[#B06000]"
                    >
                      已成交
                    </span>
                    <span class="text-[11px] text-[#86868B]">
                      {{ sourceLabel(c.source) }}
                      <template v-if="c.createTime">
                        · {{ dayjs(c.createTime).format('YYYY-MM-DD') }}
                      </template>
                    </span>
                    <span class="text-[11px] text-[#86868B]">
                      · 负责人：{{ c.ownerUserName || '公海' }}
                    </span>
                  </div>
                  <div
                    v-if="contactSummary(c) || c.demandProduct"
                    class="mt-1 flex flex-wrap items-center gap-x-3 gap-y-0.5 text-[11.5px] text-[#3A3A3C]"
                  >
                    <span v-if="contactSummary(c)">{{ contactSummary(c) }}</span>
                    <span
                      v-if="c.demandProduct"
                      class="rounded bg-black/[0.04] px-1.5 py-0.5 text-[#1D1D1F]"
                    >
                      产品：{{ c.demandProduct }}
                    </span>
                  </div>
                  <div
                    v-if="c.remark"
                    class="mt-1 line-clamp-1 text-[11px] text-[#6E6E73]"
                    :title="c.remark"
                  >
                    备注：{{ c.remark }}
                  </div>
                </div>
              </div>
            </Radio.Group>
          </div>
        </div>
      </Spin>
    </div>
  </Modal>
</template>
