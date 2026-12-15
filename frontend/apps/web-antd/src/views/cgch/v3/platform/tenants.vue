<script lang="ts" setup>
/**
 * 客户管理（只有平台账号能用）：给新客户开户、改账号数和到期时间、停用，以及「进入客户后台」。
 * - 开户只建客户的管理员账号；系统同时为这家公司建好「成员」角色，剩下的账号由客户管理员自己添加。
 * - 平台默认看不到客户的业务数据。需要帮客户排查时点「进入后台」，2 小时内有效，客户侧无任何感知。
 */
import type { Dayjs } from 'dayjs';

import type {
  EvolutionProxy,
  EvolutionProxyTestResult,
  TenantConsoleRow,
} from '#/api/system/tenant-visit';

import { onMounted, reactive, ref } from 'vue';

import { Alert, Button, DatePicker, Form, FormItem, Input, InputNumber, InputPassword, message, Modal, Popconfirm, Select, Switch, Table, Tag } from 'ant-design-vue';
import dayjs from 'dayjs';

import {
  createTenant,
  deleteTenant,
  enterTenant,
  getEvolutionProxy,
  getTenantConsolePage,
  getTenantPackageSimpleList,
  releaseTenantChannels,
  resetTenantAdminPassword,
  saveEvolutionProxy,
  testEvolutionProxy,
  updateTenant,
} from '#/api/system/tenant-visit';
import { router } from '#/router';
import { fmtDateTime } from '#/utils/datetime';
import { isStrongPassword, PASSWORD_TIP } from '#/utils/password';
import { startVisit } from '#/utils/tenant-visit';

defineOptions({ name: 'CgchV3PlatformTenants' });

/** 客户标准版（数据库升级 034 建好）；没有时用第一个套餐 */
const DEFAULT_PACKAGE_ID = 200;
const ACCOUNT_RE = /^(?:[\w.%+-]+@[a-z0-9.-]+\.[a-z]{2,}|\+?\d{6,20})$/i;

const rows = ref<TenantConsoleRow[]>([]);
const total = ref(0);
const page = reactive({ no: 1, size: 20 });
const keyword = ref('');
const statusFilter = ref<number | undefined>();
const loading = ref(false);
const packages = ref<{ id: number; name: string }[]>([]);
// 到期提醒：30 天内到期（未到期）的客户数，以及当前是否只看即将到期
const expiringDays = ref<number | undefined>();
const expiringSoonTotal = ref(0);
const EXPIRING_DAYS = 30;

async function load() {
  loading.value = true;
  try {
    const r = await getTenantConsolePage({
      pageNo: page.no,
      pageSize: page.size,
      name: keyword.value.trim() || undefined,
      status: statusFilter.value,
      expiringDays: expiringDays.value,
    });
    rows.value = r.list ?? [];
    total.value = r.total ?? 0;
  } finally {
    loading.value = false;
  }
}

/** 线下快捷续费：以「当前到期日与今天的较晚者」为基准顺延 */
function quickExtend(months: number) {
  const base =
    form.expire && form.expire.isAfter(dayjs()) ? form.expire : dayjs();
  form.expire = base.add(months, 'month');
}

// ===== 重置客户管理员密码（平台售后） =====
const resetPwdOpen = ref(false);
const resetPwdRow = ref<TenantConsoleRow | null>(null);
const resetPwdText = ref('');
const resetPwdSaving = ref(false);

const releasingId = ref<number | null>(null);
async function doReleaseChannels(row: TenantConsoleRow) {
  releasingId.value = row.id;
  try {
    const r = await releaseTenantChannels(row.id);
    const parts: string[] = [];
    if (r?.socialAccounts) parts.push(`SocialAPI 账号 ${r.socialAccounts} 个`);
    if (r?.socialBrandDeleted) parts.push('SocialAPI 品牌已删');
    if (r?.evolutionInstances) parts.push(`WhatsApp 实例 ${r.evolutionInstances} 个`);
    message.success(
      parts.length
        ? `已释放「${row.name}」的外部渠道：${parts.join('、')}`
        : `「${row.name}」暂无占用的外部托管渠道资源`,
    );
  } finally {
    releasingId.value = null;
  }
}

function genStrongPassword() {
  const chars = 'ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnpqrstuvwxyz23456789';
  let out = 'Cg';
  for (let i = 0; i < 8; i++) {
    out += chars[Math.floor(Math.random() * chars.length)];
  }
  return `${out}9`;
}

function openResetPwd(row: TenantConsoleRow) {
  resetPwdRow.value = row;
  resetPwdText.value = genStrongPassword();
  resetPwdOpen.value = true;
}

async function doResetPwd() {
  if (!resetPwdRow.value) return;
  const pwd = resetPwdText.value.trim();
  if (!isStrongPassword(pwd)) {
    message.warning(PASSWORD_TIP);
    return;
  }
  resetPwdSaving.value = true;
  try {
    await resetTenantAdminPassword(resetPwdRow.value.id, pwd);
    try {
      await navigator.clipboard?.writeText(pwd);
      message.success(`已重置「${resetPwdRow.value.name}」管理员密码，新密码已复制到剪贴板`);
    } catch {
      message.success(`已重置「${resetPwdRow.value.name}」管理员密码`);
    }
    resetPwdOpen.value = false;
  } finally {
    resetPwdSaving.value = false;
  }
}

function expired(row: any) {
  return row.expireTime && dayjs(row.expireTime).isBefore(dayjs());
}

/** 距到期天数（未到期时为正数） */
function daysToExpire(row: any): number | null {
  if (!row.expireTime) return null;
  return dayjs(row.expireTime).endOf('day').diff(dayjs(), 'day');
}

/** 30 天内到期（提醒用） */
function expiringSoon(row: any): boolean {
  const d = daysToExpire(row);
  return d !== null && d >= 0 && d <= EXPIRING_DAYS;
}

async function loadExpiringSoonTotal() {
  try {
    const r = await getTenantConsolePage({ pageNo: 1, pageSize: 1, expiringDays: EXPIRING_DAYS });
    expiringSoonTotal.value = r.total ?? 0;
  } catch {
    expiringSoonTotal.value = 0;
  }
}

function toggleExpiringSoon() {
  expiringDays.value = expiringDays.value ? undefined : EXPIRING_DAYS;
  page.no = 1;
  load();
}

// ===== 开户 / 修改 =====
const open = ref(false);
const saving = ref(false);
const form = reactive({
  id: undefined as number | undefined,
  name: '',
  contactName: '',
  contactMobile: '',
  username: '',
  password: '',
  accountCount: 5,
  expire: dayjs().add(1, 'year') as Dayjs,
  packageId: DEFAULT_PACKAGE_ID as number | undefined,
  status: 0,
});
function openForm(row?: any) {
  const defaultPkg = packages.value.find((p) => p.id === DEFAULT_PACKAGE_ID)?.id ?? packages.value[0]?.id;
  Object.assign(form, {
    id: row?.id,
    name: row?.name ?? '',
    contactName: row?.contactName ?? '',
    contactMobile: row?.contactMobile ?? '',
    username: row?.adminUsername ?? '',
    password: '',
    accountCount: row?.accountCount ?? 5,
    expire: row?.expireTime ? dayjs(row.expireTime) : dayjs().add(1, 'year'),
    packageId: row?.packageId ?? defaultPkg,
    status: row?.status ?? 0,
  });
  open.value = true;
}
async function save() {
  if (!form.name.trim()) return message.warning('请填写客户公司名称');
  if (!form.contactName.trim()) return message.warning('请填写联系人');
  if (!form.packageId) return message.warning('请选择套餐');
  if (!form.accountCount || form.accountCount < 1) return message.warning('账号数至少 1 个');
  if (!form.expire) return message.warning('请选择到期时间');
  if (!form.id) {
    if (!ACCOUNT_RE.test(form.username.trim())) return message.warning('管理员登录账号请填写邮箱或手机号');
    if (!isStrongPassword(form.password)) return message.warning(PASSWORD_TIP);
  }
  saving.value = true;
  try {
    const data: any = {
      id: form.id,
      name: form.name.trim(),
      contactName: form.contactName.trim(),
      contactMobile: form.contactMobile.trim() || undefined,
      status: form.status,
      packageId: form.packageId,
      accountCount: form.accountCount,
      expireTime: form.expire.endOf('day').valueOf(),
    };
    if (form.id) {
      await updateTenant(data);
      message.success('已保存');
    } else {
      await createTenant({ ...data, username: form.username.trim(), password: form.password });
      Modal.success({
        title: '开户成功',
        content: `请把登录地址、管理员账号「${form.username.trim()}」和密码交给客户。客户登录后在「设置 › 成员」里添加员工账号（共 ${form.accountCount} 个，含管理员）。`,
      });
    }
    open.value = false;
    await Promise.all([load(), loadExpiringSoonTotal()]);
  } finally {
    saving.value = false;
  }
}

async function toggleStatus(row: any, on: boolean) {
  await updateTenant({
    id: row.id, name: row.name, contactName: row.contactName || row.name, contactMobile: row.contactMobile,
    status: on ? 0 : 1, packageId: row.packageId, accountCount: row.accountCount,
    // 到期时间为空时不能传 dayjs(undefined)=当前时间，否则会被改成"今天到期"
    expireTime: row.expireTime ? dayjs(row.expireTime).valueOf() : undefined,
  });
  row.status = on ? 0 : 1;
  message.success(on ? '已启用' : '已停用，这家客户的所有账号将无法登录');
  void loadExpiringSoonTotal();
}

// ===== 进入客户后台：不填原因、不留记录，客户无感知 =====
const entering = ref(false);
async function openEnter(row: any) {
  if (!row?.id || entering.value) return;
  entering.value = true;
  try {
    const r = await enterTenant(row.id);
    startVisit({ tenantId: r.tenantId, tenantName: r.tenantName, expireTime: dayjs(r.expireTime).valueOf() });
    // 重新加载页面，确保各页面都按这家客户的数据重新读取
    await router.replace('/v3/dashboard');
    window.location.reload();
  } finally {
    entering.value = false;
  }
}


// ===== 删除客户：需要输入客户名称确认；删除后客户不能登录、不再出现在列表，业务数据仍保留在库里 =====
const delOpen = ref(false);
const delRow = ref<TenantConsoleRow>();
const delConfirm = ref('');
const deleting = ref(false);
function openDelete(row: any) {
  delRow.value = row;
  delConfirm.value = '';
  delOpen.value = true;
}
async function doDelete() {
  const row = delRow.value;
  if (!row) return;
  if (delConfirm.value.trim() !== row.name) {
    return message.warning('请输入客户名称确认删除');
  }
  deleting.value = true;
  try {
    await deleteTenant(row.id);
    message.success(`已删除「${row.name}」，这家客户的账号无法再登录`);
    delOpen.value = false;
    await Promise.all([load(), loadExpiringSoonTotal()]);
  } finally {
    deleting.value = false;
  }
}

// ===== 出口代理：扫码接入的号码走这家客户自己的 IP =====
const PROTOCOLS = [
  { label: 'SOCKS5', value: 'socks5' },
  { label: 'SOCKS4', value: 'socks4' },
  { label: 'HTTP', value: 'http' },
  { label: 'HTTPS', value: 'https' },
];
const proxyOpen = ref(false);
const proxySaving = ref(false);
const proxyTesting = ref(false);
const proxyTestResult = ref<EvolutionProxyTestResult | null>(null);
const proxyRow = ref<TenantConsoleRow>();
const proxyInfo = ref<EvolutionProxy>({ enabled: false });
const proxyForm = reactive({ enabled: false, host: '', port: 1080 as number | undefined, protocol: 'socks5', username: '', password: '', hasPassword: false });
const proxyLoading = ref(false);
async function openProxy(row: any) {
  if (proxyLoading.value) return;
  proxyRow.value = row;
  proxyLoading.value = true;
  let info: EvolutionProxy;
  try {
    info = await getEvolutionProxy(row.id).catch(() => ({ enabled: false }) as EvolutionProxy);
  } finally {
    proxyLoading.value = false;
  }
  proxyInfo.value = info;
  Object.assign(proxyForm, {
    enabled: !!info.enabled,
    host: info.host ?? '',
    port: info.port ?? 1080,
    protocol: info.protocol || 'socks5',
    username: info.username ?? '',
    password: '',
    hasPassword: !!info.hasPassword,
  });
  proxyTestResult.value = null;
  proxyOpen.value = true;
}
async function testProxyFor() {
  if (!proxyRow.value || proxyTesting.value) return;
  if (!proxyForm.host.trim()) {
    message.warning('请先填写代理主机');
    return;
  }
  if (!proxyForm.port) {
    message.warning('请先填写代理端口');
    return;
  }
  proxyTesting.value = true;
  proxyTestResult.value = null;
  try {
    const res = await testEvolutionProxy({
      tenantId: proxyRow.value.id,
      enabled: true,
      host: proxyForm.host.trim(),
      port: proxyForm.port,
      protocol: proxyForm.protocol,
      username: proxyForm.username.trim() || undefined,
      password: proxyForm.password || undefined,
    });
    proxyTestResult.value = res;
    if (res.ok) {
      message.success(res.message);
    } else {
      message.error(res.message);
    }
  } finally {
    proxyTesting.value = false;
  }
}
async function saveProxyFor() {
  if (!proxyRow.value) return;
  if (proxyForm.enabled) {
    if (!proxyForm.host.trim()) return message.warning('请填写代理主机');
    if (!proxyForm.port) return message.warning('请填写代理端口');
  }
  proxySaving.value = true;
  try {
    const failed = await saveEvolutionProxy({
      tenantId: proxyRow.value.id,
      enabled: proxyForm.enabled,
      host: proxyForm.host.trim() || undefined,
      port: proxyForm.port,
      protocol: proxyForm.protocol,
      username: proxyForm.username.trim() || undefined,
      password: proxyForm.password || undefined,
      applyNow: true,
    });
    if (failed && failed.length > 0) {
      message.warning(`代理已保存，但有 ${failed.length} 个号码没设置成功：${failed.join('；')}`, 8);
    } else {
      message.success(proxyForm.enabled ? '已保存，并设置到这家客户已有的号码上' : '已关闭出口代理，号码改回直连');
    }
    proxyOpen.value = false;
  } finally {
    proxySaving.value = false;
  }
}

const columns = [
  { title: '客户', dataIndex: 'name', width: 200 },
  { title: '管理员账号', dataIndex: 'adminUsername', width: 220 },
  { title: '账号数', dataIndex: 'accountCount', width: 100 },
  { title: '套餐', dataIndex: 'packageName', width: 140 },
  { title: '到期', dataIndex: 'expireTime', width: 130 },
  { title: '启用', dataIndex: 'status', width: 80 },
  { title: '操作', key: 'actions', width: 340 },
];

onMounted(async () => {
  packages.value = (await getTenantPackageSimpleList().catch(() => [])) ?? [];
  await Promise.all([load(), loadExpiringSoonTotal()]);
});
</script>

<template>
  <div class="flex h-full flex-col gap-4 overflow-auto rounded-xl bg-white p-3 sm:p-5">
    <div class="flex flex-wrap items-start gap-3">
      <div class="min-w-0 flex-1 basis-[260px]">
        <h2 class="m-0 text-lg font-semibold text-[#1D1D1F]">客户管理</h2>
        <p class="m-0 mt-1 text-[13px] text-[#6E6E73]">
          每家客户的数据互相隔离。开户时只建客户的管理员，剩下的账号由客户自己添加。平台默认看不到客户的数据，需要帮客户排查时点「进入后台」（2 小时内有效，客户无感知）。
        </p>
      </div>
      <Input.Search v-model:value="keyword" allow-clear placeholder="搜索客户名称" class="w-full sm:w-56" @search="page.no = 1; load()" />
      <Select
        v-model:value="statusFilter"
        allow-clear
        placeholder="全部状态"
        class="w-28"
        :options="[{ label: '启用中', value: 0 }, { label: '已停用', value: 1 }]"
        @change="page.no = 1; load()"
      />
      <Button :type="expiringDays ? 'primary' : 'default'" @click="toggleExpiringSoon">{{ EXPIRING_DAYS }} 天内到期<template v-if="expiringSoonTotal">（{{ expiringSoonTotal }}）</template></Button>
      <Button type="primary" @click="openForm()">开户</Button>
    </div>

    <Alert
      v-if="expiringSoonTotal > 0 && !expiringDays"
      :message="`有 ${expiringSoonTotal} 家客户将在 ${EXPIRING_DAYS} 天内到期，记得提前联系续费`"
      type="warning"
      show-icon
      class="cursor-pointer"
      @click="toggleExpiringSoon"
    />
    <Table
      row-key="id"
      size="middle"
      :loading="loading"
      :data-source="rows"
      :columns="columns"
      :scroll="{ x: 1000 }"
      :pagination="{ current: page.no, pageSize: page.size, total, showTotal: (t: number) => `共 ${t} 家`, onChange: (n: number, s: number) => { page.no = n; page.size = s; load(); } }"
    >
      <template #bodyCell="{ column, record }">
        <template v-if="column.dataIndex === 'name'">
          {{ record.name }}<Tag v-if="record.platform" color="blue" class="ml-1">平台</Tag>
          <div v-if="record.contactName" class="text-xs text-[#6E6E73]">{{ record.contactName }} {{ record.contactMobile || '' }}</div>
        </template>
        <template v-else-if="column.dataIndex === 'adminUsername'">
          {{ record.adminUsername || '—' }}
          <div v-if="record.adminNickname" class="text-xs text-[#6E6E73]">{{ record.adminNickname }}</div>
        </template>
        <template v-else-if="column.dataIndex === 'accountCount'">
          <span :class="{ 'text-[#c93400]': (record.usedAccountCount ?? 0) >= record.accountCount }">
            {{ record.usedAccountCount ?? 0 }} / {{ record.accountCount }}
          </span>
        </template>
        <template v-else-if="column.dataIndex === 'expireTime'">
          <span :class="{ 'text-[#c93400]': expired(record) }">{{ fmtDateTime(record.expireTime, 'YYYY-MM-DD') }}</span>
          <Tag v-if="expired(record)" color="red" class="ml-1">已到期</Tag>
          <Tag v-else-if="expiringSoon(record)" :color="(daysToExpire(record) ?? 99) <= 7 ? 'red' : 'orange'" class="ml-1">
            {{ daysToExpire(record) }} 天后到期
          </Tag>
        </template>
        <template v-else-if="column.dataIndex === 'status'">
          <Switch size="small" :checked="record.status === 0" :disabled="record.platform" @change="(v: any) => toggleStatus(record, !!v)" />
        </template>
        <template v-else-if="column.key === 'actions'">
          <div v-if="!record.platform" class="flex flex-wrap gap-1">
            <Button type="link" size="small" @click="openForm(record)">修改/续费</Button>
            <Button type="link" size="small" :disabled="record.status !== 0" @click="openEnter(record)">进入后台</Button>
            <Button type="link" size="small" @click="openResetPwd(record as any)">重置密码</Button>
            <Button type="link" size="small" @click="openProxy(record)">出口代理</Button>
            <Popconfirm
              v-if="record.status !== 0 || expired(record)"
              :title="`释放「${record.name}」的 SocialAPI 品牌/账号与 WhatsApp 实例？`"
              description="释放后可回收平台托管槽位与内存（历史会话和客户档案仍保留）；客户续费后需重新授权绑定。"
              ok-text="确认释放"
              cancel-text="取消"
              @confirm="doReleaseChannels(record as any)"
            >
              <Button type="link" size="small" :loading="releasingId === record.id">释放渠道</Button>
            </Popconfirm>
            <Button type="link" size="small" danger @click="openDelete(record)">删除</Button>
          </div>
          <span v-else class="text-xs text-[#6E6E73]">平台自己</span>
        </template>
      </template>
    </Table>

    <Modal v-model:open="open" :title="form.id ? '修改客户' : '开户'" :confirm-loading="saving" ok-text="保存" @ok="save">
      <Form layout="vertical" class="mt-3">
        <FormItem label="客户公司名称" required><Input v-model:value="form.name" :maxlength="30" placeholder="例如：Acme 外贸有限公司" /></FormItem>
        <div class="grid grid-cols-2 gap-3">
          <FormItem label="联系人" required><Input v-model:value="form.contactName" :maxlength="30" /></FormItem>
          <FormItem label="联系手机"><Input v-model:value="form.contactMobile" :maxlength="20" /></FormItem>
        </div>
        <template v-if="!form.id">
          <FormItem label="管理员登录账号" required extra="邮箱或手机号，全平台唯一；客户用它登录，不用选公司">
            <Input v-model:value="form.username" :maxlength="64" placeholder="例如：boss@acme.com" />
          </FormItem>
          <FormItem label="管理员初始密码" required :extra="PASSWORD_TIP"><InputPassword v-model:value="form.password" :maxlength="64" /></FormItem>
        </template>
        <div class="grid grid-cols-2 gap-3">
          <FormItem label="账号数（含管理员）" required><InputNumber v-model:value="form.accountCount" :min="1" :max="9999" class="w-full" /></FormItem>
          <FormItem label="到期时间" required>
            <DatePicker v-model:value="form.expire" class="w-full" :allow-clear="false" />
            <div class="mt-1.5 flex flex-wrap gap-1.5">
              <Button size="small" @click="quickExtend(1)">+1个月</Button>
              <Button size="small" @click="quickExtend(3)">+3个月</Button>
              <Button size="small" @click="quickExtend(12)">+1年</Button>
            </div>
          </FormItem>
        </div>
        <FormItem label="套餐" required>
          <Select v-model:value="form.packageId" :options="packages.map((p) => ({ label: p.name, value: p.id }))" />
        </FormItem>
      </Form>
    </Modal>


    <Modal
      v-model:open="resetPwdOpen"
      :title="`重置管理员密码 · ${resetPwdRow?.name || ''}`"
      :confirm-loading="resetPwdSaving"
      ok-text="确认重置并复制"
      @ok="doResetPwd"
    >
      <Form layout="vertical" class="mt-3">
        <FormItem label="管理员登录账号">
          <Input :value="resetPwdRow?.adminUsername || '—'" disabled />
        </FormItem>
        <FormItem label="新密码" required :extra="PASSWORD_TIP">
          <div class="flex gap-2">
            <Input v-model:value="resetPwdText" :maxlength="64" placeholder="输入或随机生成新密码" />
            <Button @click="resetPwdText = genStrongPassword()">随机生成</Button>
          </div>
        </FormItem>
      </Form>
    </Modal>

    <Modal v-model:open="delOpen" :title="`删除客户「${delRow?.name}」`" :confirm-loading="deleting"
           ok-text="确认删除" ok-type="danger" @ok="doDelete">
      <div class="mt-3 text-[13px] leading-6 text-[#1D1D1E]">
        <p class="m-0">删除后：</p>
        <ul class="mb-2 ml-4 list-disc text-[#6E6E73]">
          <li>这家客户的管理员和成员<b>无法再登录</b>，也不再出现在客户列表里</li>
          <li>客户的会话、客户、渠道绑定等数据<b>仍保留在数据库里</b>（可恢复，不会立刻腾空间）</li>
          <li>这个客户的域名/账号不会被其他客户占用</li>
        </ul>
        <p class="m-0">如果只是欠费或暂停，用「启用」开关关掉就好，不用删除。</p>
      </div>
      <div class="mt-3">
        <div class="mb-1 text-[13px]">请输入客户名称 <b>{{ delRow?.name }}</b> 确认：</div>
        <Input v-model:value="delConfirm" :placeholder="delRow?.name" />
      </div>
    </Modal>

    <Modal v-model:open="proxyOpen" :title="`「${proxyRow?.name}」的 WhatsApp 出口代理`" width="560px">
      <p class="mt-3 text-[13px] text-[#6E6E73]">
        扫码接入的号码都跑在同一台 WhatsApp 服务上。给这家客户配一个自己的出口 IP，一家群发被风控时不会牵连同服务器上的其他客户。
        保存后会设置到这家客户已有的号码上（正在连接的号码需要重新连接才生效）。
      </p>
      <Form layout="vertical" class="mt-3">
        <FormItem label="使用自己的出口 IP">
          <Switch v-model:checked="proxyForm.enabled" @change="proxyTestResult = null" />
          <span class="ml-2 text-xs text-[#6E6E73]">关闭时直接从平台服务器 IP 出去</span>
        </FormItem>
        <template v-if="proxyForm.enabled">
          <div class="grid grid-cols-3 gap-3">
            <FormItem label="代理主机" required class="col-span-2">
              <Input v-model:value="proxyForm.host" :maxlength="255" placeholder="proxy.example.com 或 1.2.3.4" @change="proxyTestResult = null" />
            </FormItem>
            <FormItem label="端口" required><InputNumber v-model:value="proxyForm.port" :min="1" :max="65535" class="w-full" @change="proxyTestResult = null" /></FormItem>
          </div>
          <FormItem label="协议" required>
            <Select v-model:value="proxyForm.protocol" :options="PROTOCOLS" @change="proxyTestResult = null" />
          </FormItem>
          <div class="grid grid-cols-2 gap-3">
            <FormItem label="代理账号"><Input v-model:value="proxyForm.username" :maxlength="128" placeholder="可空" @change="proxyTestResult = null" /></FormItem>
            <FormItem label="代理密码" :extra="proxyForm.hasPassword ? '留空表示不修改' : '可空'">
              <InputPassword v-model:value="proxyForm.password" :maxlength="255" placeholder="可空" @change="proxyTestResult = null" />
            </FormItem>
          </div>

          <div
            v-if="proxyTestResult"
            class="mb-2 rounded-xl px-3 py-2 text-[12.5px] font-medium"
            :class="
              proxyTestResult.ok
                ? 'bg-[#EAF9EE] text-[#1E7E34]'
                : 'bg-[#FFF1F0] text-[#CF1322]'
            "
          >
            {{ proxyTestResult.ok ? '✓ ' : '✕ ' }}{{ proxyTestResult.message }}
          </div>
        </template>
        <div v-if="proxyInfo.lastAppliedTime || proxyInfo.lastError" class="mt-1 text-xs">
          <span v-if="proxyInfo.lastAppliedTime" class="text-[#6E6E73]">上次设置：{{ fmtDateTime(proxyInfo.lastAppliedTime) }}</span>
          <span v-if="proxyInfo.lastError" class="text-[#c93400]">　失败：{{ proxyInfo.lastError }}</span>
        </div>
      </Form>
      <template #footer>
        <div class="flex items-center justify-between gap-2">
          <Button
            v-if="proxyForm.enabled"
            :loading="proxyTesting"
            :disabled="!proxyForm.host.trim() || !proxyForm.port"
            @click="testProxyFor"
          >
            {{ proxyTesting ? '测试连接中…' : '测试连接' }}
          </Button>
          <span v-else></span>
          <div class="flex items-center gap-2">
            <Button @click="proxyOpen = false">取消</Button>
            <Button type="primary" :loading="proxySaving" @click="saveProxyFor">保存并应用</Button>
          </div>
        </div>
      </template>
    </Modal>

  </div>
</template>
