<script lang="ts" setup>
/**
 * 需求产品选项集中维护页（设置 → 模板与物料 → 需求产品选项）：
 * 统一新增、改名与停用/启用公司产品选项；改名后已关联的客户与分流规则自动联动，停用后新选不可见但历史记录正常回显。
 */
import type { CrmDemandProductApi } from '#/api/crm/demandProduct';

import { computed, onMounted, ref } from 'vue';

import { IconifyIcon } from '@vben/icons';

import { Button, Empty, Input, message, Modal, Popconfirm, Spin } from 'ant-design-vue';

import {
  createDemandProduct,
  getDemandProductList,
  renameDemandProduct,
  updateDemandProductStatus,
} from '#/api/crm/demandProduct';
import { refreshDemandProducts } from '#/views/cgch/v3/crm/components/DemandProductSelect.vue';

const loading = ref(false);
const list = ref<CrmDemandProductApi.Item[]>([]);
const keyword = ref('');

// 新增弹窗
const createOpen = ref(false);
const createName = ref('');
const createSaving = ref(false);

// 改名弹窗
const renameOpen = ref(false);
const renameTarget = ref<CrmDemandProductApi.Item | null>(null);
const renameText = ref('');
const renameSaving = ref(false);

const filteredList = computed(() => {
  const q = keyword.value.trim().toLowerCase();
  if (!q) return list.value;
  return list.value.filter((item) => item.name.toLowerCase().includes(q));
});

const enabledCount = computed(() => list.value.filter((x) => x.status === 0).length);

async function load() {
  loading.value = true;
  try {
    list.value = (await getDemandProductList(true)) || [];
  } finally {
    loading.value = false;
  }
}

function openCreate() {
  createName.value = '';
  createOpen.value = true;
}

async function handleCreate() {
  const name = createName.value.trim();
  if (!name) {
    message.warning('请输入产品名称');
    return;
  }
  createSaving.value = true;
  try {
    const existed = list.value.find(
      (x) => x.name.trim().toLowerCase() === name.toLowerCase(),
    );
    const created = await createDemandProduct(name);
    createOpen.value = false;
    await Promise.all([load(), refreshDemandProducts(true)]);
    message.success(
      existed
        ? existed.status === 1
          ? `已重新启用「${created.name}」`
          : `产品「${created.name}」已存在，无需重复添加`
        : `已新增产品「${created.name}」`,
    );
  } finally {
    createSaving.value = false;
  }
}

function openRename(item: CrmDemandProductApi.Item) {
  renameTarget.value = item;
  renameText.value = item.name;
  renameOpen.value = true;
}

async function handleRename() {
  const target = renameTarget.value;
  const name = renameText.value.trim();
  if (!target) return;
  if (!name) {
    message.warning('请输入新的产品名称');
    return;
  }
  if (name === target.name) {
    renameOpen.value = false;
    return;
  }
  renameSaving.value = true;
  try {
    await renameDemandProduct(target.id, name);
    renameOpen.value = false;
    await Promise.all([load(), refreshDemandProducts(true)]);
    message.success(`已改名为「${name}」，关联客户与分流规则已自动同步`);
  } finally {
    renameSaving.value = false;
  }
}

async function handleToggleStatus(item: CrmDemandProductApi.Item) {
  const nextStatus: 0 | 1 = item.status === 0 ? 1 : 0;
  await updateDemandProductStatus(item.id, nextStatus);
  await Promise.all([load(), refreshDemandProducts(true)]);
  message.success(
    nextStatus === 0
      ? `已重新启用「${item.name}」`
      : `已停用「${item.name}」（历史已选客户仍正常展示）`,
  );
}

onMounted(() => {
  void load();
});
</script>

<template>
  <div class="dp-page">
    <div class="mb-4 flex flex-wrap items-start justify-between gap-3">
      <div>
        <h2 class="m-0 text-xl font-bold text-[#1D1D1F]">需求产品选项</h2>
        <p class="mb-0 mt-1 text-sm text-[#6E6E73]">
          统一维护公司可复用的需求产品（共 {{ list.length }} 个，已启用 {{ enabledCount }} 个）；新建客户、客户资料与消息分流共享此列表，改名后自动同步。
        </p>
      </div>
      <div class="flex items-center gap-2">
        <Input
          v-model:value="keyword"
          allow-clear
          placeholder="搜索产品名称…"
          class="!w-52"
        >
          <template #prefix>
            <IconifyIcon icon="lucide:search" class="size-3.5 text-[#86868B]" />
          </template>
        </Input>
        <Button type="primary" @click="openCreate">
          <IconifyIcon icon="lucide:plus" class="mr-1 inline size-4" />
          新增产品
        </Button>
      </div>
    </div>

    <div class="dp-card">
      <Spin :spinning="loading">
        <div
          v-if="!loading && filteredList.length === 0"
          class="py-12"
        >
          <Empty
            :image="Empty.PRESENTED_IMAGE_SIMPLE"
            :description="keyword ? `未找到包含「${keyword}」的产品` : '暂无需求产品选项，点击右上角新增'"
          />
        </div>
        <table v-else class="dp-table">
          <thead>
            <tr>
              <th>产品名称</th>
              <th class="w-36">状态</th>
              <th class="w-40 text-right">操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="item in filteredList" :key="item.id">
              <td>
                <span
                  class="font-medium"
                  :class="item.status === 0 ? 'text-[#1D1D1F]' : 'text-[#8E8E93] line-through'"
                >
                  {{ item.name }}
                </span>
              </td>
              <td>
                <span
                  class="dp-status"
                  :class="item.status === 0 ? 'is-on' : 'is-off'"
                >
                  <i />
                  {{ item.status === 0 ? '已启用' : '已停用' }}
                </span>
              </td>
              <td class="text-right">
                <div class="inline-flex items-center gap-3">
                  <button
                    type="button"
                    class="dp-link"
                    @click="openRename(item)"
                  >
                    改名
                  </button>
                  <Popconfirm
                    v-if="item.status === 0"
                    :title="`停用「${item.name}」后，新建客户下拉将不再显示该选项，已关联的历史客户不受影响。确认停用？`"
                    ok-text="确认停用"
                    cancel-text="取消"
                    @confirm="handleToggleStatus(item)"
                  >
                    <button type="button" class="dp-link is-muted">
                      停用
                    </button>
                  </Popconfirm>
                  <button
                    v-else
                    type="button"
                    class="dp-link is-green"
                    @click="handleToggleStatus(item)"
                  >
                    启用
                  </button>
                </div>
              </td>
            </tr>
          </tbody>
        </table>
      </Spin>
    </div>

    <Modal
      v-model:open="createOpen"
      title="新增需求产品"
      :width="420"
      centered
      :confirm-loading="createSaving"
      ok-text="确认新增"
      cancel-text="取消"
      @ok="handleCreate"
    >
      <div class="py-2">
        <label class="mb-1.5 block text-[12.5px] font-medium text-[#3A3A3C]">
          产品名称
        </label>
        <Input
          v-model:value="createName"
          :maxlength="100"
          placeholder="例如：生发帽-T1、红光面罩-AM9"
          @press-enter="handleCreate"
        />
        <p class="mb-0 mt-2 text-[12px] text-[#86868B]">
          新增后立即出现在新建客户、客户资料与消息分流的下拉选项中，供全团队复用。
        </p>
      </div>
    </Modal>

    <Modal
      v-model:open="renameOpen"
      title="重命名需求产品"
      :width="420"
      centered
      :confirm-loading="renameSaving"
      ok-text="保存名称"
      cancel-text="取消"
      @ok="handleRename"
    >
      <div class="py-2">
        <label class="mb-1.5 block text-[12.5px] font-medium text-[#3A3A3C]">
          新产品名称
        </label>
        <Input
          v-model:value="renameText"
          :maxlength="100"
          placeholder="输入新的产品名称"
          @press-enter="handleRename"
        />
        <p class="mb-0 mt-2 text-[12px] text-[#86868B]">
          改名后，所有已关联该产品的客户资料、列表与分流规则会自动同步为新名称。
        </p>
      </div>
    </Modal>
  </div>
</template>

<style scoped>
.dp-page {
  padding: 4px 16px 24px;
}

.dp-card {
  overflow: hidden;
  background: #fff;
  border: 1px solid #eceef3;
  border-radius: 14px;
}

.dp-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 13.5px;
}

.dp-table th {
  padding: 12px 16px;
  font-size: 12px;
  font-weight: 600;
  color: #6e6e73;
  text-align: left;
  background: #f9f9fb;
  border-bottom: 1px solid #eceef3;
}

.dp-table td {
  padding: 13px 16px;
  border-bottom: 1px solid #f2f2f7;
}

.dp-table tbody tr:last-child td {
  border-bottom: none;
}

.dp-table tbody tr:hover {
  background: #fafafc;
}

.dp-status {
  display: inline-flex;
  gap: 6px;
  align-items: center;
  padding: 2px 10px;
  font-size: 12px;
  font-weight: 500;
  border-radius: 999px;
}

.dp-status i {
  display: inline-block;
  width: 6px;
  height: 6px;
  border-radius: 999px;
}

.dp-status.is-on {
  color: #1e7e34;
  background: #eaf9ee;
}

.dp-status.is-on i {
  background: #34c759;
}

.dp-status.is-off {
  color: #86868b;
  background: #f2f2f7;
}

.dp-status.is-off i {
  background: #aeaeb2;
}

.dp-link {
  padding: 0;
  font-size: 13px;
  font-weight: 500;
  color: #0071e3;
  cursor: pointer;
  background: transparent;
  border: none;
}

.dp-link:hover {
  text-decoration: underline;
}

.dp-link.is-muted {
  color: #6e6e73;
}

.dp-link.is-green {
  color: #1e7e34;
}
</style>
