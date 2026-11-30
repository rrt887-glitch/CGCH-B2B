<script lang="ts" setup>
/** 订单管理：左侧显示订单总数、订单总额、已回款与待回款总额，并按订单状态筛选 */
import type { CrmColumn, RailItem } from './components/types';

import { computed, onMounted, ref } from 'vue';
import { useRouter } from 'vue-router';

import { useVbenModal } from '@vben/common-ui';
import { DICT_TYPE } from '@vben/constants';
import { getDictLabel } from '@vben/hooks';
import { IconifyIcon } from '@vben/icons';
import { downloadFileFromBlobPart } from '@vben/utils';

import { Button, message, Popconfirm, Select } from 'ant-design-vue';

import { deleteContract, exportContract, getContractPage } from '#/api/crm/contract';
import ContractForm from '#/views/crm/contract/modules/form.vue';

import CrmList from './components/crm-list.vue';
import { dictRail, fetchAll, fmtMoney, fmtTime, page } from './components/shared';

const router = useRouter();
const listRef = ref<InstanceType<typeof CrmList>>();
const status = ref<number>();

const statusRail = dictRail(DICT_TYPE.CRM_AUDIT_STATUS, 'auditStatus', 'audit');
const rail: RailItem[] = [{ key: 'status', label: '订单状态', children: statusRail }];
const statusOptions = statusRail.map((s) => ({ value: s.filter!.auditStatus, label: s.label }));

const sums = ref({ total: 0, received: 0 });
const stats = computed(() => [
  { label: '订单总额', value: fmtMoney(sums.value.total) },
  { label: '已回款总额', value: fmtMoney(sums.value.received) },
  { label: '待回款总额', value: fmtMoney(sums.value.total - sums.value.received) },
]);

const columns: CrmColumn[] = [
  { key: 'no', title: '订单编号', width: 160, fixed: 'left', required: true },
  { key: 'name', title: '订单名称', width: 180 },
  { key: 'customerName', title: '客户名称', width: 180 },
  { key: 'totalPrice', title: '订单总金额', width: 130 },
  { key: 'auditStatus', title: '订单状态', width: 100 },
  { key: 'orderDate', title: '订单时间', width: 150 },
  { key: 'source', title: '订单来源', width: 110, hidden: true },
  { key: 'payment', title: '付款方式', width: 110, hidden: true },
  { key: 'shipping', title: '运输方式', width: 110, hidden: true },
  { key: 'delivery', title: '交货方式', width: 110, hidden: true },
  { key: 'tracking', title: '物流单号', width: 140, hidden: true },
  { key: 'createTime', title: '创建时间', width: 150 },
  { key: 'action', title: '操作', width: 140, fixed: 'right', required: true },
];

const fetch = (p: Record<string, any>) => page(getContractPage({ ...p } as any));

const [FormModal, formApi] = useVbenModal({ connectedComponent: ContractForm, destroyOnClose: true });

async function loadSums() {
  const list = await fetchAll((p) => getContractPage(p as any)).catch(() => []);
  sums.value = {
    total: list.reduce((s, c) => s + Number(c.totalPrice || 0), 0),
    received: list.reduce((s, c) => s + Number(c.totalReceivablePrice || 0), 0),
  };
}

function refresh() {
  listRef.value?.reload();
  loadSums();
}

function detail(r: any) {
  router.push({ name: 'CrmContractDetail', params: { id: r.id } });
}

async function remove(r: any) {
  await deleteContract(r.id);
  message.success('已删除');
  refresh();
}

async function doExport() {
  // 导出时后端自己取全部，这里的分页参数只为通过校验
  const data = await exportContract({ ...listRef.value?.currentParams(), pageNo: 1, pageSize: 10 });
  downloadFileFromBlobPart({ fileName: '订单.xls', source: data });
}

onMounted(loadSums);
</script>

<template>
  <div class="h-full">
    <FormModal term="订单" @success="refresh" />
    <CrmList
      ref="listRef"
      title="订单管理"
      show-total
      all-label="订单总数"
      :stats="stats"
      :rail="rail"
      :columns="columns"
      :fetch="fetch"
      storage-key="order"
      search-placeholder="请输入订单名称"
    >
      <template #actions>
        <button
          type="button"
          class="order-soft-btn"
          @click="doExport"
        >
          <IconifyIcon icon="lucide:upload" class="size-3.5" />
          <span>导出</span>
        </button>
        <Button
          type="primary"
          shape="round"
          @click="formApi.setData(null).open()"
        >
          <IconifyIcon icon="lucide:plus" class="mr-1 inline size-4 align-[-3px]" />新增订单
        </Button>
      </template>
      <template #filters>
        <div class="order-status-filter">
          <span class="order-status-filter__label">订单状态</span>
          <Select
            v-model:value="status"
            :bordered="false"
            allow-clear
            size="small"
            class="w-28"
            placeholder="全部状态"
            :options="statusOptions"
            @change="listRef?.setExtra({ auditStatus: status })"
          />
        </div>
      </template>
      <template #cell="{ column, record }">
        <button
          v-if="column.key === 'no'"
          type="button"
          class="cursor-pointer border-0 bg-transparent p-0 font-semibold tabular-nums text-[#007AFF] hover:underline"
          @click="detail(record)"
          >{{ record.no || record.id }}</button>
        <span
          v-else-if="column.key === 'totalPrice'"
          class="font-semibold tabular-nums text-[#1D1D1F]"
          >{{ fmtMoney(record.totalPrice) }}</span
        >
        <template v-else-if="column.key === 'auditStatus'">
          <span
            class="ap-crm-pill"
            :class="
              record.auditStatus === 20
                ? 'ap-crm-pill--green'
                : record.auditStatus === 10
                  ? 'ap-crm-pill--amber'
                  : record.auditStatus === 30
                    ? 'ap-crm-pill--red'
                    : 'ap-crm-pill--gray'
            "
          >
            {{ getDictLabel(DICT_TYPE.CRM_AUDIT_STATUS, record.auditStatus) || '-' }}
          </span>
        </template>
        <span
          v-else-if="column.key === 'orderDate'"
          class="tabular-nums text-[#6E6E73]"
          >{{ fmtTime(record.orderDate) }}</span
        >
        <span
          v-else-if="column.key === 'createTime'"
          class="tabular-nums text-[#6E6E73]"
          >{{ fmtTime(record.createTime) }}</span
        >
        <template v-else-if="column.key === 'action'">
          <div class="flex items-center gap-3">
            <button type="button" class="ap-crm-link" @click="detail(record)">查看</button>
            <button type="button" class="ap-crm-link" @click="formApi.setData(record).open()">编辑</button>
            <Popconfirm title="确定删除这个订单吗？" @confirm="remove(record)">
              <button type="button" class="ap-crm-link ap-crm-link--danger">删除</button>
            </Popconfirm>
          </div>
        </template>
        <template v-else>{{ (record as any)[column.key as string] || '-' }}</template>
      </template>
    </CrmList>
  </div>
</template>

<style scoped>
.order-soft-btn {
  display: inline-flex;
  gap: 5px;
  align-items: center;
  height: 32px;
  padding: 0 13px;
  font-size: 12.5px;
  font-weight: 600;
  color: #3a3a3c;
  cursor: pointer;
  background: rgb(255 255 255 / 86%);
  border: 0;
  border-radius: 999px;
  box-shadow:
    0 1px 2px rgb(0 0 0 / 5%),
    inset 0 0 0 0.5px rgb(0 0 0 / 10%);
}

.order-soft-btn:hover {
  color: #1d1d1f;
  background: #fff;
}

.order-status-filter {
  display: inline-flex;
  align-items: center;
  height: 32px;
  padding-left: 11px;
  background: #f2f2f7;
  border-radius: 10px;
}

.order-status-filter__label {
  padding-right: 6px;
  font-size: 12px;
  font-weight: 500;
  color: #6e6e73;
  border-right: 0.5px solid rgb(0 0 0 / 10%);
}
</style>
