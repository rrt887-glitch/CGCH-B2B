<script lang="ts" setup>
/**
 * 成员与角色管理：
 * - 成员列表：添加/编辑成员、分配公司内任意角色、停用/删除、重置密码；
 * - 角色与权限：可视化权限矩阵，支持新建自定义角色、勾选模块/操作权限、配置数据可见范围。
 * 安全边界：管理员账号（tenant_admin / super_admin）只能由平台运营授予，租户管理员不能修改管理员角色或给自己降权。
 */
import type { SystemRoleApi } from '#/api/system/role';
import type { SystemUserApi } from '#/api/system/user';

import { computed, defineAsyncComponent, onMounted, reactive, ref } from 'vue';

import { useAccess } from '@vben/access';
import { IconifyIcon } from '@vben/icons';
import { useUserStore } from '@vben/stores';

import { Button, Form, FormItem, Input, InputPassword, message, Modal, Select, Switch, Table, Tag } from 'ant-design-vue';

import { getHandoverCheck } from '#/api/channel/whatsapp';
import { assignUserRole, getUserRoleList } from '#/api/system/permission';
import { getSimpleRoleList } from '#/api/system/role';
import { createUser, deleteUser, getUserPage, resetUserPassword, updateUser, updateUserStatus } from '#/api/system/user';
import { useEscapeToClose } from '#/utils/modal-escape';
import { isStrongPassword, PASSWORD_TIP } from '#/utils/password';

defineOptions({ name: 'CgchV3Members' });

const RolesPanel = defineAsyncComponent(() => import('./roles.vue'));

const ADMIN_CODES = ['tenant_admin', 'super_admin'];
const PRESET_CODES = ['cgch_sales', 'cgch_ops', 'cgch_sales_ops'];
const MEMBER_CODE = 'cgch_sales';
/** 登录账号：邮箱或手机号（可带 +国家码） */
const ACCOUNT_RE = /^(?:[\w.%+-]+@[a-z0-9.-]+\.[a-z]{2,}|\+?\d{6,20})$/i;

const userStore = useUserStore();
const { hasAccessByCodes } = useAccess();
const myId = computed(() => Number((userStore.userInfo as any)?.id ?? (userStore.userInfo as any)?.userId));
/** 平台运营（超级管理员）才可以给客户创建「管理员」；客户自己只能分配非管理员角色 */
const isPlatform = computed(() => (userStore.userRoles ?? []).includes('super_admin'));
const canManageRoles = computed(
  () => isPlatform.value || hasAccessByCodes(['system:permission:assign-role-menu', 'system:role:query']),
);

const activeSubTab = ref<'members' | 'roles'>('members');
const rolesMounted = ref(false);

function switchSubTab(tab: 'members' | 'roles') {
  activeSubTab.value = tab;
  if (tab === 'roles') rolesMounted.value = true;
}

/** 本公司全部可用角色 */
const allRoles = ref<SystemRoleApi.Role[]>([]);
const adminRoleIds = computed(() => allRoles.value.filter((r) => ADMIN_CODES.includes(r.code)).map((r) => r.id!));
const defaultMemberRoleId = computed(
  () => allRoles.value.find((r) => r.code === MEMBER_CODE)?.id ?? allRoles.value.find((r) => !ADMIN_CODES.includes(r.code))?.id,
);
const assignableRoles = computed(() =>
  isPlatform.value ? allRoles.value : allRoles.value.filter((r) => !ADMIN_CODES.includes(r.code)),
);

async function loadRoles() {
  const list = ((await getSimpleRoleList()) ?? []) as SystemRoleApi.Role[];
  allRoles.value = list.sort((a, b) => {
    const rank = (r: SystemRoleApi.Role) => {
      if (ADMIN_CODES.includes(r.code)) return 0;
      const idx = PRESET_CODES.indexOf(r.code);
      return idx >= 0 ? idx + 1 : 10;
    };
    const diff = rank(a) - rank(b);
    return diff !== 0 ? diff : (a.sort ?? 99) - (b.sort ?? 99);
  });
}

async function onRolesChanged() {
  await loadRoles();
  await load();
}

interface RowRoleBadge {
  id: number;
  name: string;
  color: string;
}

interface Row extends SystemUserApi.User {
  roleIds?: number[];
  isAdmin?: boolean;
  roleBadges?: RowRoleBadge[];
}

const rows = ref<Row[]>([]);
const total = ref(0);
const page = reactive({ no: 1, size: 20 });
const keyword = ref('');
const loading = ref(false);
/** 成员列表加载失败：要显示错误+重试，而不是"还没有成员"（SET-02） */
const loadError = ref('');
const adminCount = computed(() => rows.value.filter((r) => r.isAdmin).length);

function buildRoleBadges(roleIds: number[]): RowRoleBadge[] {
  const roleMap = new Map(allRoles.value.map((r) => [r.id!, r]));
  const badges: RowRoleBadge[] = [];
  for (const id of roleIds) {
    const r = roleMap.get(id);
    if (!r) continue;
    const color = ADMIN_CODES.includes(r.code)
      ? 'blue'
      : PRESET_CODES.includes(r.code)
        ? 'default'
        : 'geekblue';
    badges.push({ id, name: r.name, color });
  }
  return badges;
}

async function load() {
  loading.value = true;
  loadError.value = '';
  try {
    const r = await getUserPage({ pageNo: page.no, pageSize: page.size, nickname: keyword.value.trim() || undefined });
    const list = (r.list ?? []) as Row[];
    await Promise.all(
      list.map(async (u) => {
        const roleIds: number[] = await getUserRoleList(u.id!).catch(() => []);
        u.roleIds = roleIds;
        u.isAdmin = roleIds.some((id) => adminRoleIds.value.includes(id));
        u.roleBadges = buildRoleBadges(roleIds);
      }),
    );
    rows.value = list;
    total.value = r.total ?? 0;
  } catch (error: any) {
    loadError.value = error?.message || '成员列表加载失败';
    rows.value = [];
    total.value = 0;
  } finally {
    loading.value = false;
  }
}

// ===== 新增 / 编辑 =====
const open = ref(false);
useEscapeToClose(open, () => (open.value = false));
const saving = ref(false);
const form = reactive({
  id: undefined as number | undefined,
  username: '',
  nickname: '',
  password: '',
  mobile: '',
  email: '',
  roleId: undefined as number | undefined,
});
/** 编辑前这个账号是不是管理员（客户不能改管理员账号的角色） */
const originalIsAdmin = ref(false);

function openForm(row?: any) {
  originalIsAdmin.value = !!row?.isAdmin;
  const currentRoleId = row?.roleIds?.[0];
  Object.assign(form, {
    id: row?.id,
    username: row?.username ?? '',
    nickname: row?.nickname ?? '',
    password: '',
    mobile: row?.mobile ?? '',
    email: row?.email ?? '',
    roleId: currentRoleId ?? defaultMemberRoleId.value,
  });
  open.value = true;
}

const selectedRoleIsAdmin = computed(() => !!form.roleId && adminRoleIds.value.includes(form.roleId));

async function save() {
  if (!form.nickname.trim()) return message.warning('请填写姓名');
  const account = form.username.trim();
  if (!form.id && !ACCOUNT_RE.test(account)) return message.warning('登录账号请填写邮箱或手机号');
  if (!form.id && !isStrongPassword(form.password)) return message.warning(PASSWORD_TIP);

  const keepAdmin = !isPlatform.value && originalIsAdmin.value;
  if (form.id === myId.value && originalIsAdmin.value && !selectedRoleIsAdmin.value) {
    return message.warning('不能把自己改成非管理员角色，请让其他管理员操作');
  }
  if (!keepAdmin && !form.roleId) {
    return message.warning('请选择成员角色');
  }

  saving.value = true;
  try {
    const data = {
      id: form.id,
      username: form.id ? form.username : account,
      nickname: form.nickname.trim(),
      mobile: form.mobile.trim() || undefined,
      email: form.email.trim() || undefined,
      password: form.id ? undefined : form.password,
    } as any;
    let id = form.id;
    if (id) {
      // 编辑时带上原有的其他资料，避免被清空
      const old = rows.value.find((r) => r.id === id);
      await updateUser({ ...old, ...data, postIds: old?.postIds ?? [] });
    } else {
      id = (await createUser(data)) as unknown as number;
    }
    if (!keepAdmin && form.roleId) {
      await assignUserRole({ userId: id!, roleIds: [form.roleId] } as any);
    }
    message.success(form.id ? '已保存' : '已添加，可以用这个账号登录了');
    open.value = false;
    await load();
  } finally {
    saving.value = false;
  }
}

/** 停用/删除前检查名下是否还有号码、会话、客户；有就提示先转交，用户仍可强行继续 */
async function confirmHandover(row: any, action: string): Promise<boolean> {
  const r = await getHandoverCheck(row.id).catch(() => null);
  if (!r) return true;
  const totalCount = (r.accounts || 0) + (r.conversations || 0) + (r.customers || 0);
  if (!totalCount) return true;
  return await new Promise<boolean>((resolve) => {
    Modal.confirm({
      title: `「${row.nickname}」名下还有数据`,
      content: `号码 ${r.accounts} 个、会话 ${r.conversations} 个、客户 ${r.customers} 个。建议先到「渠道」把号码转交给同事，再${action}，否则这些数据会没人跟进。`,
      okText: `仍然${action}`,
      cancelText: '去转交',
      onOk: () => resolve(true),
      onCancel: () => {
        resolve(false);
        window.open('/v3/channel', '_blank');
      },
    });
  });
}

async function toggleStatus(row: any, on: boolean) {
  if (row.id === myId.value) return message.warning('不能停用自己的账号');
  if (!on && !(await confirmHandover(row, '停用'))) return;
  await updateUserStatus(row.id!, on ? 0 : 1);
  row.status = on ? 0 : 1;
  message.success(on ? '已启用' : '已停用，这个账号将无法登录');
}

// ===== 重置密码 =====
const pwdOpen = ref(false);
useEscapeToClose(pwdOpen, () => (pwdOpen.value = false));
const pwdRow = ref<Row>();
const pwd = ref('');
function openPwd(row: any) {
  pwdRow.value = row;
  pwd.value = '';
  pwdOpen.value = true;
}
async function savePwd() {
  if (!isStrongPassword(pwd.value)) return message.warning(PASSWORD_TIP);
  await resetUserPassword(pwdRow.value!.id!, pwd.value);
  message.success('密码已重置');
  pwdOpen.value = false;
}

async function remove(row: any) {
  if (row.id === myId.value) return message.warning('不能删除自己的账号');
  if (!(await confirmHandover(row, '删除'))) return;
  Modal.confirm({
    title: `删除成员「${row.nickname}」？`,
    content: '删除后这个账号无法登录。他负责的客户和会话不会删除，可以在客户、会话里转给其他人。',
    okText: '删除',
    okButtonProps: { danger: true },
    onOk: async () => {
      await deleteUser(row.id!);
      message.success('已删除');
      await load();
    },
  });
}

const columns = [
  { title: '姓名', dataIndex: 'nickname', width: 160 },
  { title: '登录账号', dataIndex: 'username', width: 200 },
  { title: '角色', dataIndex: 'role', width: 150 },
  { title: '手机', dataIndex: 'mobile', width: 140 },
  { title: '邮箱', dataIndex: 'email', ellipsis: true },
  { title: '启用', dataIndex: 'status', width: 90 },
  { title: '操作', key: 'actions', width: 200 },
];

onMounted(async () => {
  await loadRoles();
  await load();
});
</script>

<template>
  <div class="flex h-full flex-col gap-4 overflow-auto rounded-xl bg-white p-3 sm:p-5">
    <!-- 顶部标题与二级分段切换 -->
    <div class="flex flex-wrap items-center justify-between gap-3 border-b border-[#F2F2F7] pb-3.5">
      <div class="min-w-0">
        <h2 class="m-0 text-lg font-semibold text-[#1D1D1F]">成员与角色</h2>
        <p class="m-0 mt-1 text-[13px] text-[#636366]">
          管理公司成员账号，按岗位自定义角色与功能权限；管理员账号由平台创建。
        </p>
      </div>

      <div
        v-if="canManageRoles"
        class="inline-flex rounded-lg bg-[#F2F2F7] p-1"
        role="tablist"
        aria-label="成员与角色切换"
      >
        <button
          type="button"
          role="tab"
          :aria-selected="activeSubTab === 'members'"
          class="flex items-center gap-1.5 rounded-md px-3 py-1.5 text-[13px] font-medium transition-all duration-150"
          :class="activeSubTab === 'members' ? 'bg-white text-[#1D1D1F] shadow-sm' : 'text-[#636366] hover:text-[#1D1D1F]'"
          @click="switchSubTab('members')"
        >
          <IconifyIcon icon="lucide:users" class="h-3.5 w-3.5" />
          成员列表
        </button>
        <button
          type="button"
          role="tab"
          :aria-selected="activeSubTab === 'roles'"
          class="flex items-center gap-1.5 rounded-md px-3 py-1.5 text-[13px] font-medium transition-all duration-150"
          :class="activeSubTab === 'roles' ? 'bg-white text-[#1D1D1F] shadow-sm' : 'text-[#636366] hover:text-[#1D1D1F]'"
          @click="switchSubTab('roles')"
        >
          <IconifyIcon icon="lucide:shield-check" class="h-3.5 w-3.5" />
          角色与权限
        </button>
      </div>
    </div>

    <!-- 分段一：成员列表 -->
    <div v-show="activeSubTab === 'members'" class="flex flex-col gap-4">
      <div class="flex flex-wrap items-center justify-between gap-3">
        <Input.Search
          v-model:value="keyword"
          allow-clear
          placeholder="搜索姓名"
          class="w-full sm:w-64"
          @search="page.no = 1; load()"
          @change="(e: any) => !e.target.value && ((page.no = 1), load())"
        />
        <Button type="primary" @click="openForm()">添加成员</Button>
      </div>

      <div
        v-if="loadError"
        class="mb-3 flex flex-wrap items-center gap-2 rounded-xl bg-[#FFF4E0] px-3.5 py-2 text-[12.5px] text-[#9A4400]"
        role="alert"
      >
        <span class="min-w-0 flex-1">
          成员列表加载失败：{{ loadError }}（已配置的成员不会丢失，请勿重复添加）
        </span>
        <Button size="small" type="primary" @click="load">重新加载</Button>
      </div>

      <Table
        row-key="id"
        size="middle"
        :loading="loading"
        :data-source="rows"
        :columns="columns"
        :scroll="{ x: 920 }"
        :pagination="{ current: page.no, pageSize: page.size, total, showTotal: (t: number) => `共 ${t} 人`, onChange: (n: number, s: number) => { page.no = n; page.size = s; load(); } }"
      >
        <template #emptyText>
          {{
            loading
              ? '正在加载成员…'
              : loadError
                ? `成员列表加载失败：${loadError}`
                : keyword.trim()
                  ? `没有找到与“${keyword.trim()}”匹配的成员`
                  : '还没有成员'
          }}
        </template>
        <template #bodyCell="{ column, record }">
          <template v-if="column.dataIndex === 'nickname'">
            {{ record.nickname }}<Tag v-if="record.id === myId" class="ml-1">我</Tag>
          </template>
          <template v-else-if="column.dataIndex === 'role'">
            <div v-if="record.roleBadges?.length" class="flex flex-wrap gap-1">
              <Tag v-for="b in record.roleBadges" :key="b.id" :color="b.color" class="m-0">{{ b.name }}</Tag>
            </div>
            <Tag v-else color="orange" class="m-0">未设置角色</Tag>
          </template>
          <template v-else-if="column.dataIndex === 'status'">
            <Switch size="small" :checked="record.status === 0" :disabled="record.id === myId" @change="(v: any) => toggleStatus(record, !!v)" />
          </template>
          <template v-else-if="column.key === 'actions'">
            <div class="flex gap-1">
              <Button type="link" size="small" @click="openForm(record)">编辑</Button>
              <Button type="link" size="small" @click="openPwd(record)">重置密码</Button>
              <Button type="link" size="small" danger :disabled="record.id === myId" @click="remove(record)">删除</Button>
            </div>
          </template>
        </template>
      </Table>
    </div>

    <!-- 分段二：角色与权限矩阵（首次切入时懒加载并保活） -->
    <div v-if="rolesMounted" v-show="activeSubTab === 'roles'" class="flex-1">
      <RolesPanel @roles-changed="onRolesChanged" />
    </div>

    <!-- 添加 / 编辑成员弹窗 -->
    <Modal v-model:open="open" :mask-closable="true" :title="form.id ? '编辑成员' : '添加成员'" :confirm-loading="saving" ok-text="保存" @ok="save">
      <Form layout="vertical" class="mt-3">
        <FormItem label="姓名" required><Input v-model:value="form.nickname" :maxlength="30" placeholder="例如：张三" /></FormItem>
        <FormItem label="登录账号" required extra="邮箱或手机号，用来登录，添加后不能修改；不能和其他公司的账号重复">
          <Input v-model:value="form.username" :maxlength="64" :disabled="!!form.id" placeholder="例如：zhangsan@example.com" />
        </FormItem>
        <FormItem v-if="!form.id" label="登录密码" required :extra="PASSWORD_TIP"><InputPassword v-model:value="form.password" :maxlength="64" /></FormItem>

        <FormItem v-if="!isPlatform && originalIsAdmin" label="角色">
          <div class="text-[13px] text-[#1D1D1F]">管理员（由平台设置，不能修改）</div>
          <div class="mt-1 text-xs text-[#636366]">需要增加或调整管理员账号请联系平台。</div>
        </FormItem>
        <FormItem v-else label="角色" required>
          <Select
            v-model:value="form.roleId"
            placeholder="请选择成员角色"
            :disabled="form.id === myId && originalIsAdmin"
          >
            <Select.Option v-for="r in assignableRoles" :key="r.id" :value="r.id">
              <span>{{ r.name }}</span>
              <span class="ml-2 text-xs text-[#636366]">
                {{ ADMIN_CODES.includes(r.code) ? '全部功能与全公司数据' : r.dataScope === 1 ? '可看全公司客资与会话' : '仅看自己负责的数据' }}
              </span>
            </Select.Option>
          </Select>
          <div v-if="selectedRoleIsAdmin && form.id !== myId && adminCount >= 1" class="mt-1 text-xs text-[#C93400]">
            管理员能看到本公司所有客户和会话、修改公司设置，请只给负责人。
          </div>
          <div v-else-if="canManageRoles" class="mt-1 text-xs text-[#636366]">
            如需自定义岗位权限，可切到上方「角色与权限」新建或调整角色。
          </div>
        </FormItem>

        <FormItem label="手机（可选）"><Input v-model:value="form.mobile" :maxlength="20" /></FormItem>
        <FormItem label="邮箱（可选）"><Input v-model:value="form.email" :maxlength="50" /></FormItem>
      </Form>
    </Modal>

    <Modal v-model:open="pwdOpen" :mask-closable="true" :title="`重置「${pwdRow?.nickname}」的密码`" ok-text="确定" @ok="savePwd">
      <InputPassword v-model:value="pwd" class="mt-3" :maxlength="64" placeholder="新密码" />
      <div class="mt-1 text-xs text-[#636366]">{{ PASSWORD_TIP }}。重置后，这个账号因输错密码造成的临时锁定也会一并解除。</div>
    </Modal>
  </div>
</template>
