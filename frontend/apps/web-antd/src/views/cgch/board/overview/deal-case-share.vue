<script lang="ts" setup>
import type { ChannelCaseApi } from '#/api/channel/cases';

import { computed, onMounted, reactive, ref } from 'vue';

import { useAccess } from '@vben/access';
import { IconifyIcon } from '@vben/icons';
import { useUserStore } from '@vben/stores';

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
  deleteCase,
  enableCase,
  generateCase,
  getCaseCandidates,
  getCaseList,
  saveCase,
} from '#/api/channel/cases';
import { countryName } from '#/views/cgch/crm/shared/countries';

const userStore = useUserStore();
const { hasAccessByCodes } = useAccess();
const canApproveAiMemory = computed(
  () =>
    (userStore.userRoles || []).some((r) =>
      ['crm_admin', 'super_admin', 'tenant_admin'].includes(r),
    ) || hasAccessByCodes(['channel:ai:case']),
);

const loading = ref(false);
const cases = ref<ChannelCaseApi.Case[]>([]);

// 选择已成交客户 → AI 生成案例弹窗
const genOpen = ref(false);
const genLoading = ref(false);
const candidatesLoading = ref(false);
const candidates = ref<ChannelCaseApi.Candidate[]>([]);
const selectedCustomerId = ref<number>();

// 查看 / 编辑案例弹窗
const editOpen = ref(false);
const editSaving = ref(false);
const editForm = reactive<{
  countryCode: string;
  enabled: boolean;
  id?: number;
  industry: string;
  keyPointsText: string;
  objectionsText: string;
  phrasesText: string;
  product: string;
  summary: string;
  title: string;
}>({
  id: undefined,
  title: '',
  industry: '',
  product: '',
  countryCode: '',
  summary: '',
  keyPointsText: '',
  objectionsText: '',
  phrasesText: '',
  enabled: false,
});

// 本地轻互动（点赞 / 收藏）
const LIKED_KEY = 'cgch_deal_case_liked_v1';
const SAVED_KEY = 'cgch_deal_case_saved_v1';
function readIdList(key: string): number[] {
  try {
    const raw = JSON.parse(localStorage.getItem(key) || '[]');
    return Array.isArray(raw) ? raw.filter((x): x is number => typeof x === 'number') : [];
  } catch {
    return [];
  }
}
const likedIds = ref<number[]>(readIdList(LIKED_KEY));
const savedIds = ref<number[]>(readIdList(SAVED_KEY));

function toggleLike(id?: number) {
  if (!id) return;
  const set = new Set(likedIds.value);
  if (set.has(id)) set.delete(id);
  else set.add(id);
  likedIds.value = [...set];
  localStorage.setItem(LIKED_KEY, JSON.stringify(likedIds.value));
}

function toggleSave(id?: number) {
  if (!id) return;
  const set = new Set(savedIds.value);
  if (set.has(id)) set.delete(id);
  else set.add(id);
  savedIds.value = [...set];
  localStorage.setItem(SAVED_KEY, JSON.stringify(savedIds.value));
}

async function loadCases() {
  loading.value = true;
  try {
    cases.value = (await getCaseList()) ?? [];
  } finally {
    loading.value = false;
  }
}

async function openGenerateModal() {
  genOpen.value = true;
  selectedCustomerId.value = undefined;
  candidatesLoading.value = true;
  try {
    candidates.value = (await getCaseCandidates()) ?? [];
  } finally {
    candidatesLoading.value = false;
  }
}

async function handleGenerate() {
  if (!selectedCustomerId.value || genLoading.value) return;
  genLoading.value = true;
  try {
    const newId = await generateCase(selectedCustomerId.value);
    message.success('AI 成交复盘案例已生成（已自动脱敏客户隐私），可编辑后发布或加入 AI 长期记忆');
    genOpen.value = false;
    await loadCases();
    const created = cases.value.find((c) => c.id === newId);
    if (created) openEdit(created);
  } finally {
    genLoading.value = false;
  }
}

function openEdit(c: ChannelCaseApi.Case) {
  // 已加入 AI 长期记忆的案例只允许有审核权的人修改（后端同样会拦截），避免普通成员改写全公司 AI 记忆内容
  if (c.enabled && !canApproveAiMemory.value) {
    message.info('该案例已加入 AI 长期记忆，如需修改请联系管理员先停用');
    return;
  }
  editForm.id = c.id;
  editForm.title = c.title || '';
  editForm.industry = c.industry || '';
  editForm.product = c.product || '';
  editForm.countryCode = c.countryCode || '';
  editForm.summary = c.summary || '';
  editForm.keyPointsText = (c.keyPoints || []).join('\n');
  editForm.objectionsText = (c.objections || []).join('\n');
  editForm.phrasesText = (c.phrases || []).join('\n');
  editForm.enabled = Boolean(c.enabled);
  editOpen.value = true;
}

async function handleSaveEdit() {
  if (!editForm.title.trim()) {
    message.warning('请填写案例标题');
    return;
  }
  editSaving.value = true;
  try {
    const splitLines = (t: string) =>
      t
        .split('\n')
        .map((x) => x.trim())
        .filter(Boolean);
    await saveCase({
      id: editForm.id,
      title: editForm.title.trim(),
      industry: editForm.industry.trim(),
      product: editForm.product.trim(),
      countryCode: editForm.countryCode.trim().toUpperCase(),
      summary: editForm.summary.trim(),
      keyPoints: splitLines(editForm.keyPointsText),
      objections: splitLines(editForm.objectionsText),
      phrases: splitLines(editForm.phrasesText),
      enabled: editForm.enabled,
    });
    message.success('成交案例已保存');
    editOpen.value = false;
    await loadCases();
  } finally {
    editSaving.value = false;
  }
}

async function handleToggleAiMemory(c: ChannelCaseApi.Case, enabled: boolean) {
  if (!c.id) return;
  const prev = c.enabled;
  c.enabled = enabled;
  try {
    await enableCase(c.id, enabled);
    message.success(
      enabled
        ? '已加入 AI 长期记忆，后续接待同类询盘时自动参考'
        : '已从 AI 长期记忆移除',
    );
  } catch {
    c.enabled = prev;
  }
}

async function handleDelete(id?: number) {
  if (!id) return;
  await deleteCase(id);
  message.success('已删除该成交案例');
  await loadCases();
}

async function copyPhrase(text: string) {
  try {
    await navigator.clipboard.writeText(text);
    message.success('已复制成交话术');
  } catch {
    message.info('请手动选中复制');
  }
}

onMounted(() => {
  void loadCases();
});

defineExpose({ reload: loadCases });
</script>

<template>
  <section class="mt-4 rounded-2xl border border-[#e5e7eb] bg-white p-5">
    <div class="mb-4 flex flex-wrap items-center justify-between gap-3">
      <div class="min-w-0">
        <h3 class="m-0 text-[16px] font-bold tracking-tight text-[#1D1D1F]">
          成交案例分享
        </h3>
        <p class="m-0 mt-1 text-[12px] text-[#64748B]">
          AI 自动读取成交客户的聊天、邮件与订单复盘生成（自动脱敏），供团队复用与 AI 长期学习
        </p>
      </div>
      <button
        type="button"
        class="inline-flex h-8 shrink-0 cursor-pointer items-center gap-1.5 rounded-full border-0 bg-[#7C3AED] px-3.5 text-[12.5px] font-medium whitespace-nowrap text-white shadow-xs transition hover:bg-[#6D28D9]"
        @click="openGenerateModal"
      >
        <IconifyIcon icon="lucide:sparkles" class="size-3.5 shrink-0" />
        <span>AI 生成案例</span>
      </button>
    </div>

    <Spin :spinning="loading">
      <Empty
        v-if="!loading && cases.length === 0"
        :image="Empty.PRESENTED_IMAGE_SIMPLE"
        description="还没有团队成交复盘案例，点击右上角「AI 生成案例」一键沉淀优秀谈单经验"
      />
      <div v-else class="grid grid-cols-1 gap-3.5 lg:grid-cols-2">
        <div
          v-for="c in cases"
          :key="c.id"
          class="flex flex-col gap-2.5 rounded-2xl border border-solid border-black/[0.06] bg-[#FAFAFC] p-4 transition hover:border-[#7C3AED]/30 hover:bg-white"
        >
          <div class="flex items-start justify-between gap-2">
            <div class="min-w-0 flex-1">
              <div class="text-[14.5px] font-bold text-[#1D1D1F]">
                {{ c.title }}
              </div>
              <div class="mt-1 flex flex-wrap items-center gap-1.5 text-[11px]">
                <span v-if="c.product" class="rounded-full bg-[#E8F2FF] px-2 py-0.5 font-medium text-[#0071E3]">
                  {{ c.product }}
                </span>
                <span v-if="c.industry" class="rounded-full bg-[#F2F2F7] px-2 py-0.5 text-[#515154]">
                  {{ c.industry }}
                </span>
                <span v-if="c.countryCode" class="rounded-full bg-[#F2F2F7] px-2 py-0.5 text-[#515154]">
                  {{ countryName(c.countryCode) || c.countryCode }}
                </span>
                <span
                  class="rounded-full px-2 py-0.5 font-medium"
                  :class="
                    c.enabled
                      ? 'bg-[#EAF9EE] text-[#1F7A36]'
                      : 'bg-[#FFF7E6] text-[#B25E09]'
                  "
                >
                  {{ c.enabled ? '已加入 AI 长期记忆' : '团队可见 · 未加入 AI 记忆' }}
                </span>
              </div>
            </div>
            <div class="flex shrink-0 items-center gap-1.5">
              <button
                v-if="canApproveAiMemory || !c.enabled"
                type="button"
                class="cursor-pointer rounded-md border-0 bg-transparent px-1.5 py-0.5 text-[12px] text-[#0071E3] hover:bg-[#E8F2FF]"
                @click="openEdit(c)"
              >
                编辑
              </button>
              <Popconfirm
                v-if="canApproveAiMemory"
                title="确定删除这份成交案例吗？"
                ok-text="删除"
                cancel-text="取消"
                @confirm="handleDelete(c.id)"
              >
                <button
                  type="button"
                  class="cursor-pointer rounded-md border-0 bg-transparent px-1.5 py-0.5 text-[12px] text-[#86868B] hover:text-[#D70015]"
                >
                  删除
                </button>
              </Popconfirm>
            </div>
          </div>

          <div v-if="c.summary" class="whitespace-pre-wrap text-[12.5px] leading-relaxed text-[#3A3A3C]">
            {{ c.summary }}
          </div>

          <div v-if="c.keyPoints?.length" class="space-y-1 rounded-xl bg-white p-2.5 text-[12px] text-[#3A3A3C]">
            <div class="font-semibold text-[#1D1D1F]">关键成交因素与复盘要点</div>
            <ul class="m-0 list-disc space-y-0.5 pl-4">
              <li v-for="(kp, idx) in c.keyPoints" :key="idx">{{ kp }}</li>
            </ul>
          </div>

          <div v-if="c.objections?.length" class="space-y-1 rounded-xl bg-white p-2.5 text-[12px] text-[#3A3A3C]">
            <div class="font-semibold text-[#1D1D1F]">客户异议与解决方案</div>
            <ul class="m-0 list-disc space-y-0.5 pl-4">
              <li v-for="(ob, idx) in c.objections" :key="idx">{{ ob }}</li>
            </ul>
          </div>

          <div v-if="c.phrases?.length" class="space-y-1.5 rounded-xl bg-[#FAF8FF] p-2.5 text-[12px]">
            <div class="font-semibold text-[#6D28D9]">优秀成交话术（点击复制）</div>
            <div
              v-for="(ph, idx) in c.phrases"
              :key="idx"
              class="flex items-start justify-between gap-2 rounded-lg bg-white px-2.5 py-1.5 text-[#1D1D1F]"
            >
              <span class="min-w-0 flex-1 leading-relaxed">{{ ph }}</span>
              <button
                type="button"
                class="shrink-0 cursor-pointer border-0 bg-transparent p-0.5 text-[#7C3AED] hover:text-[#5B21B6]"
                title="复制话术"
                @click="copyPhrase(ph)"
              >
                <IconifyIcon icon="lucide:copy" class="size-3.5" />
              </button>
            </div>
          </div>

          <div class="mt-auto flex flex-wrap items-center justify-between gap-2 border-0 border-t border-solid border-black/[0.06] pt-2.5 text-[12px]">
            <div class="flex items-center gap-3">
              <button
                type="button"
                class="inline-flex cursor-pointer items-center gap-1 border-0 bg-transparent p-0 transition"
                :class="
                  likedIds.includes(c.id || -1)
                    ? 'font-semibold text-[#FF3B30]'
                    : 'text-[#6E6E73] hover:text-[#1D1D1F]'
                "
                @click="toggleLike(c.id)"
              >
                <IconifyIcon icon="lucide:thumbs-up" class="size-3.5" />
                <span>{{ likedIds.includes(c.id || -1) ? '已点赞' : '点赞' }}</span>
              </button>
              <button
                type="button"
                class="inline-flex cursor-pointer items-center gap-1 border-0 bg-transparent p-0 transition"
                :class="
                  savedIds.includes(c.id || -1)
                    ? 'font-semibold text-[#FF9500]'
                    : 'text-[#6E6E73] hover:text-[#1D1D1F]'
                "
                @click="toggleSave(c.id)"
              >
                <IconifyIcon icon="lucide:bookmark" class="size-3.5" />
                <span>{{ savedIds.includes(c.id || -1) ? '已收藏' : '收藏' }}</span>
              </button>
            </div>

            <div v-if="canApproveAiMemory" class="flex items-center gap-1.5 text-[11.5px] text-[#6E6E73]">
              <span>加入 AI 长期记忆</span>
              <Switch
                size="small"
                :checked="Boolean(c.enabled)"
                @change="(v: any) => handleToggleAiMemory(c, Boolean(v))"
              />
            </div>
          </div>
        </div>
      </div>
    </Spin>

    <!-- 选择已成交客户 → AI 生成案例 -->
    <Modal
      v-model:open="genOpen"
      title="AI 一键生成成交案例"
      :width="520"
      centered
      :confirm-loading="genLoading"
      ok-text="立即生成复盘"
      cancel-text="取消"
      wrap-class-name="ap-modal-sheet"
      @ok="handleGenerate"
    >
      <div class="flex flex-col gap-3 py-1">
        <div class="rounded-xl bg-[#F5F5F7] px-3.5 py-2.5 text-[12px] leading-relaxed text-[#515154]">
          选择一位已成交客户，AI 将自动读取该客户的 WhatsApp、邮件与交易备忘，生成含客户需求分析、异议方案、中英对照话术与复盘建议的完整案例，并自动脱敏客户姓名与联系方式。
        </div>
        <Spin :spinning="candidatesLoading">
          <Select
            v-model:value="selectedCustomerId"
            show-search
            option-filter-prop="label"
            placeholder="请选择一位已成交客户"
            class="w-full"
            :options="
              candidates.map((c) => ({
                value: c.id,
                label: `${c.name}${c.companyName ? ` · ${c.companyName}` : ''}${c.hasCase ? '（已有案例）' : ''}`,
              }))
            "
          />
        </Spin>
      </div>
    </Modal>

    <!-- 编辑成交案例 -->
    <Modal
      v-model:open="editOpen"
      title="编辑成交案例"
      :width="680"
      centered
      :confirm-loading="editSaving"
      ok-text="保存"
      cancel-text="取消"
      wrap-class-name="ap-modal-sheet"
      @ok="handleSaveEdit"
    >
      <div class="flex flex-col gap-3 py-1">
        <div>
          <div class="mb-1 text-xs font-semibold text-[#3A3A3C]">案例标题</div>
          <Input v-model:value="editForm.title" placeholder="一句话概括成交亮点" />
        </div>
        <div class="grid grid-cols-3 gap-2.5">
          <div>
            <div class="mb-1 text-xs font-semibold text-[#3A3A3C]">成交产品与数量</div>
            <Input v-model:value="editForm.product" placeholder="如：T1 生发帽 500 套" />
          </div>
          <div>
            <div class="mb-1 text-xs font-semibold text-[#3A3A3C]">客户行业/类型</div>
            <Input v-model:value="editForm.industry" placeholder="如：北美品牌商" />
          </div>
          <div>
            <div class="mb-1 text-xs font-semibold text-[#3A3A3C]">国家二字码</div>
            <Input v-model:value="editForm.countryCode" placeholder="如：US" />
          </div>
        </div>
        <div>
          <div class="mb-1 text-xs font-semibold text-[#3A3A3C]">复盘概况（需求分析与成交时间线）</div>
          <Input.TextArea v-model:value="editForm.summary" :rows="3" />
        </div>
        <div>
          <div class="mb-1 text-xs font-semibold text-[#3A3A3C]">关键成交因素 / 可复用经验 / 可优化环节（每行一条）</div>
          <Input.TextArea v-model:value="editForm.keyPointsText" :rows="3" />
        </div>
        <div>
          <div class="mb-1 text-xs font-semibold text-[#3A3A3C]">客户异议与解决方案（每行一条）</div>
          <Input.TextArea v-model:value="editForm.objectionsText" :rows="3" />
        </div>
        <div>
          <div class="mb-1 text-xs font-semibold text-[#3A3A3C]">优秀成交话术（每行一条）</div>
          <Input.TextArea v-model:value="editForm.phrasesText" :rows="3" />
        </div>
      </div>
    </Modal>
  </section>
</template>
