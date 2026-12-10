<script lang="ts" setup>
import type { SystemMenuApi } from '#/api/system/menu';
import type { SystemRoleApi } from '#/api/system/role';

import { computed, onMounted, reactive, ref } from 'vue';

import { IconifyIcon } from '@vben/icons';

import { Button, Checkbox, Form, FormItem, Input, message, Modal, Radio, RadioGroup, Select, Spin, Tag, Tooltip } from 'ant-design-vue';

import { getSimpleMenusList } from '#/api/system/menu';
import { assignRoleDataScope, assignRoleMenu, getRoleMenuList } from '#/api/system/permission';
import { createRole, deleteRole, getSimpleRoleList, updateRole } from '#/api/system/role';
import { useEscapeToClose } from '#/utils/modal-escape';

defineOptions({ name: 'CgchV3Roles' });

const emit = defineEmits<{
  (e: 'roles-changed'): void;
}>();

const LOCKED_ROLE_CODES = ['tenant_admin', 'super_admin'];
const BUILTIN_EDITABLE_CODES = ['cgch_sales', 'cgch_ops', 'cgch_sales_ops'];

/** 数据范围常量：5 = 仅看本人，1 = 查看全公司 */
const DATA_SCOPE_SELF = 5;
const DATA_SCOPE_ALL = 1;

interface ActionDef {
  key: string;
  label: string;
  perms: string[];
  /** 是否为该行的「查看」基础权限；勾选同行的操作权限时自动勾选 */
  isView?: boolean;
}

interface RowDef {
  key: string;
  label: string;
  actions: ActionDef[];
}

interface ModuleDef {
  key: string;
  label: string;
  icon: string;
  rows: RowDef[];
}

/** 4 大业务模块权限矩阵定义（自动映射到租户套餐内的真实系统菜单） */
const MATRIX_SCHEMA: ModuleDef[] = [
  {
    key: 'crm',
    label: '客资',
    icon: 'lucide:users',
    rows: [
      {
        key: 'crm-clue',
        label: '线索列表',
        actions: [
          { key: 'clue-view', label: '查看', perms: ['crm:clue:query'], isView: true },
          { key: 'clue-create', label: '创建', perms: ['crm:clue:create'] },
          { key: 'clue-update', label: '编辑', perms: ['crm:clue:update'] },
          { key: 'clue-delete', label: '删除', perms: ['crm:clue:delete'] },
          { key: 'clue-export', label: '导出', perms: ['crm:clue:export'] },
        ],
      },
      {
        key: 'crm-pool',
        label: '公海客资',
        actions: [
          { key: 'pool-receive', label: '领取公海', perms: ['crm:customer:receive'] },
          { key: 'pool-distribute', label: '分配公海', perms: ['crm:customer:distribute'] },
          { key: 'pool-config', label: '公海规则设置', perms: ['crm:customer-pool-config:query', 'crm:customer-pool-config:update'] },
        ],
      },
      {
        key: 'crm-customer',
        label: '客户列表',
        actions: [
          { key: 'cust-view', label: '查看', perms: ['crm:customer:query'], isView: true },
          { key: 'cust-create', label: '创建', perms: ['crm:customer:create'] },
          { key: 'cust-update', label: '编辑', perms: ['crm:customer:update'] },
          { key: 'cust-import', label: '导入', perms: ['crm:customer:import'] },
          { key: 'cust-export', label: '导出', perms: ['crm:customer:export'] },
          { key: 'cust-delete', label: '删除', perms: ['crm:customer:delete'] },
        ],
      },
      {
        key: 'crm-contact',
        label: '联系人列表',
        actions: [
          { key: 'contact-view', label: '查看', perms: ['crm:contact:query'], isView: true },
          { key: 'contact-create', label: '创建', perms: ['crm:contact:create'] },
          { key: 'contact-update', label: '编辑', perms: ['crm:contact:update'] },
          { key: 'contact-export', label: '导出', perms: ['crm:contact:export'] },
          { key: 'contact-delete', label: '删除', perms: ['crm:contact:delete'] },
        ],
      },
      {
        key: 'crm-business',
        label: '商机与合同',
        actions: [
          { key: 'biz-view', label: '查看商机', perms: ['crm:business:query'], isView: true },
          { key: 'biz-create', label: '创建商机', perms: ['crm:business:create'] },
          { key: 'biz-update', label: '编辑商机', perms: ['crm:business:update'] },
          { key: 'biz-delete', label: '删除商机', perms: ['crm:business:delete'] },
          { key: 'biz-export', label: '导出商机', perms: ['crm:business:export'] },
          { key: 'contract-view', label: '查看合同', perms: ['crm:contract:query'] },
          { key: 'contract-create', label: '创建合同', perms: ['crm:contract:create'] },
          { key: 'contract-update', label: '编辑合同', perms: ['crm:contract:update'] },
          { key: 'contract-delete', label: '删除合同', perms: ['crm:contract:delete'] },
          { key: 'contract-export', label: '导出合同', perms: ['crm:contract:export'] },
        ],
      },
      {
        key: 'crm-product',
        label: '产品与回款',
        actions: [
          { key: 'prod-view', label: '查看产品', perms: ['crm:product:query', 'crm:product-category:query'], isView: true },
          {
            key: 'prod-manage',
            label: '维护产品',
            perms: [
              'crm:product:create',
              'crm:product:update',
              'crm:product:delete',
              'crm:product-category:create',
              'crm:product-category:update',
              'crm:product-category:delete',
            ],
          },
          { key: 'recv-view', label: '查看回款', perms: ['crm:receivable:query', 'crm:receivable-plan:query'] },
          {
            key: 'recv-manage',
            label: '维护回款',
            perms: [
              'crm:receivable:create',
              'crm:receivable:update',
              'crm:receivable:delete',
              'crm:receivable-plan:create',
              'crm:receivable-plan:update',
              'crm:receivable-plan:delete',
            ],
          },
        ],
      },
    ],
  },
  {
    key: 'channel',
    label: '会话与邮件',
    icon: 'lucide:messages-square',
    rows: [
      {
        key: 'ch-wa',
        label: '社媒会话',
        actions: [
          { key: 'wa-view', label: '查看会话', perms: ['channel:wa-message:query'], isView: true },
          { key: 'wa-send', label: '发送消息', perms: ['channel:wa-message:send'] },
          { key: 'wa-acc-view', label: '查看渠道号码', perms: ['channel:wa-account:query'] },
          { key: 'wa-acc-manage', label: '绑定/管理号码', perms: ['channel:wa-account:create', 'channel:wa-account:update', 'channel:wa-account:delete'] },
        ],
      },
      {
        key: 'ch-mail',
        label: '外贸邮件',
        actions: [
          { key: 'mail-view', label: '查看邮件', perms: ['channel:mail-message:query'], isView: true },
          { key: 'mail-send', label: '发送邮件', perms: ['channel:mail-message:send'] },
          { key: 'mail-delete', label: '删除邮件', perms: ['channel:mail-message:delete'] },
          { key: 'mail-acc-manage', label: '绑定/管理邮箱', perms: ['channel:mail-account:query', 'channel:mail-account:create', 'channel:mail-account:update', 'channel:mail-account:delete'] },
        ],
      },
      {
        key: 'ch-policy',
        label: '接待与风控',
        actions: [
          { key: 'work-time', label: '工作时间设置', perms: ['channel:work-time:config'] },
          { key: 'send-policy', label: '发送策略与黑名单', perms: ['channel:send-policy'] },
        ],
      },
    ],
  },
  {
    key: 'ai',
    label: 'AI 助手与智枢',
    icon: 'lucide:sparkles',
    rows: [
      {
        key: 'ai-agent',
        label: 'AI 助手配置',
        actions: [
          { key: 'ai-draft', label: 'AI 起草与润色', perms: ['channel:ai:draft'], isView: true },
          { key: 'ai-config', label: '人设与模型配置', perms: ['channel:ai:config'] },
          { key: 'ai-forbidden', label: '违禁词配置', perms: ['channel:ai:forbidden'] },
        ],
      },
      {
        key: 'ai-kb',
        label: '知识库与案例',
        actions: [
          { key: 'ai-knowledge', label: '企业知识库维护', perms: ['channel:ai:knowledge'] },
          { key: 'ai-case', label: '成交案例维护', perms: ['channel:ai:case'] },
        ],
      },
      {
        key: 'ai-zhishu',
        label: 'AI 智枢与看板',
        actions: [
          { key: 'ai-research', label: '深度背调', perms: ['channel:research'] },
          { key: 'ai-reactivate', label: '客户唤醒', perms: ['channel:reactivate'] },
          { key: 'ai-assistant', label: '对话助手', perms: ['channel:assistant'] },
          { key: 'ai-report', label: 'AI 工作报告', perms: ['channel:ai:report'] },
          { key: 'ai-dashboard', label: '数据看板', perms: ['channel:dashboard:query'] },
        ],
      },
    ],
  },
  {
    key: 'team',
    label: '团队与物料',
    icon: 'lucide:folder-kanban',
    rows: [
      {
        key: 'team-material',
        label: '云盘与全员模板',
        actions: [
          { key: 'cloud-manage', label: '企业云盘维护', perms: ['channel:cloud:manage'] },
          { key: 'mail-tpl-manage', label: '全员邮件模板维护', perms: ['channel:mail-template:manage'] },
          { key: 'quick-reply-manage', label: '全员快捷回复维护', perms: ['channel:quick-reply:manage'] },
        ],
      },
      {
        key: 'team-member',
        label: '成员与角色管理',
        actions: [
          { key: 'user-view', label: '查看成员', perms: ['system:user:query'], isView: true },
          { key: 'user-create', label: '添加成员', perms: ['system:user:create'] },
          { key: 'user-update', label: '编辑成员', perms: ['system:user:update'] },
          { key: 'user-pwd', label: '重置密码', perms: ['system:user:update-password'] },
          { key: 'user-delete', label: '删除成员', perms: ['system:user:delete'] },
          { key: 'user-role', label: '分配成员角色', perms: ['system:permission:assign-user-role'] },
          {
            key: 'role-manage',
            label: '管理角色与权限',
            perms: [
              'system:role:query',
              'system:role:create',
              'system:role:update',
              'system:role:delete',
              'system:permission:assign-role-menu',
              'system:permission:assign-role-data-scope',
            ],
          },
        ],
      },
    ],
  },
];

// ===== 基础数据加载 =====
const loadingInit = ref(false);
const loadingRolePerm = ref(false);
const savingPerm = ref(false);

const roles = ref<SystemRoleApi.Role[]>([]);
const allMenus = ref<SystemMenuApi.Menu[]>([]);
const selectedRoleId = ref<number>();

/** 当前选中角色对象 */
const currentRole = computed(() => roles.value.find((r) => r.id === selectedRoleId.value));
const isLockedRole = computed(() => !!currentRole.value && LOCKED_ROLE_CODES.includes(currentRole.value.code));
const isBuiltinRole = (role: SystemRoleApi.Role) =>
  LOCKED_ROLE_CODES.includes(role.code) || BUILTIN_EDITABLE_CODES.includes(role.code) || role.type === 1;

/** 权限标识 -> 菜单 ID 列表；菜单 ID -> 菜单对象 */
const menuById = computed(() => {
  const map = new Map<number, SystemMenuApi.Menu>();
  for (const m of allMenus.value) map.set(m.id, m);
  return map;
});
const permToMenuIds = computed(() => {
  const map = new Map<string, number[]>();
  for (const m of allMenus.value) {
    if (!m.permission) continue;
    const arr = map.get(m.permission) ?? [];
    arr.push(m.id);
    map.set(m.permission, arr);
  }
  return map;
});

interface ResolvedAction extends ActionDef {
  menuIds: number[];
}
interface ResolvedRow {
  key: string;
  label: string;
  actions: ResolvedAction[];
  allMenuIds: number[];
}
interface ResolvedModule {
  key: string;
  label: string;
  icon: string;
  rows: ResolvedRow[];
  allMenuIds: number[];
}

/** 结合当前租户套餐的真实菜单，动态生成可配置的权限矩阵 */
const resolvedMatrix = computed<ResolvedModule[]>(() => {
  const pMap = permToMenuIds.value;
  return MATRIX_SCHEMA.map((mod) => {
    const rows: ResolvedRow[] = mod.rows
      .map((row) => {
        const actions: ResolvedAction[] = row.actions
          .map((act) => {
            const ids = Array.from(new Set(act.perms.flatMap((p) => pMap.get(p) ?? [])));
            return { ...act, menuIds: ids };
          })
          .filter((act) => act.menuIds.length > 0);
        const allMenuIds = Array.from(new Set(actions.flatMap((a) => a.menuIds)));
        return { key: row.key, label: row.label, actions, allMenuIds };
      })
      .filter((row) => row.actions.length > 0);
    const allMenuIds = Array.from(new Set(rows.flatMap((r) => r.allMenuIds)));
    return { ...mod, rows, allMenuIds };
  }).filter((mod) => mod.rows.length > 0);
});

const allMatrixMenuIds = computed(() => new Set(resolvedMatrix.value.flatMap((m) => m.allMenuIds)));

// ===== 选中角色的权限草稿状态 =====
/** 当前勾选的菜单 ID 集合（仅包含权限矩阵内的叶子权限 ID） */
const checkedIds = ref<Set<number>>(new Set());
/** 角色原有但不在矩阵内的其他菜单 ID（保存时保留，避免误删看板/统计等隐式菜单） */
const extraMenuIds = ref<number[]>([]);
/** 初始快照，用于判断是否发生修改 */
const initialCheckedKey = ref('');
const initialDataScope = ref<number>(DATA_SCOPE_SELF);
const draftDataScope = ref<number>(DATA_SCOPE_SELF);

const isDirty = computed(() => {
  if (isLockedRole.value || !currentRole.value) return false;
  const curKey = Array.from(checkedIds.value).sort((a, b) => a - b).join(',');
  return curKey !== initialCheckedKey.value || draftDataScope.value !== initialDataScope.value;
});

function isActionChecked(action: ResolvedAction) {
  if (isLockedRole.value) return true;
  return action.menuIds.length > 0 && action.menuIds.every((id) => checkedIds.value.has(id));
}

function getRowStats(row: ResolvedRow) {
  const total = row.actions.length;
  const selected = isLockedRole.value ? total : row.actions.filter((a) => isActionChecked(a)).length;
  return { selected, total, checked: total > 0 && selected === total, indeterminate: selected > 0 && selected < total };
}

function getModuleStats(mod: ResolvedModule) {
  let total = 0;
  let selected = 0;
  for (const r of mod.rows) {
    const s = getRowStats(r);
    total += s.total;
    selected += s.selected;
  }
  return { selected, total, checked: total > 0 && selected === total, indeterminate: selected > 0 && selected < total };
}

function toggleAction(row: ResolvedRow, action: ResolvedAction, checked: boolean) {
  if (isLockedRole.value) return;
  const next = new Set(checkedIds.value);
  if (checked) {
    for (const id of action.menuIds) next.add(id);
    // 勾选创建/编辑/删除等操作时，自动补勾同行的「查看」基础权限
    if (!action.isView) {
      const viewAct = row.actions.find((a) => a.isView);
      if (viewAct) {
        for (const id of viewAct.menuIds) next.add(id);
      }
    }
  } else {
    for (const id of action.menuIds) next.delete(id);
  }
  checkedIds.value = next;
}

function toggleRow(row: ResolvedRow, checked: boolean) {
  if (isLockedRole.value) return;
  const next = new Set(checkedIds.value);
  for (const id of row.allMenuIds) {
    if (checked) next.add(id);
    else next.delete(id);
  }
  checkedIds.value = next;
}

function toggleModule(mod: ResolvedModule, checked: boolean) {
  if (isLockedRole.value) return;
  const next = new Set(checkedIds.value);
  for (const id of mod.allMenuIds) {
    if (checked) next.add(id);
    else next.delete(id);
  }
  checkedIds.value = next;
}

/** 补全所有已勾选菜单的祖先目录/页面 ID，确保侧边栏导航和页面正常可见 */
function collectWithAncestors(ids: Iterable<number>): number[] {
  const result = new Set<number>();
  const map = menuById.value;
  for (const rawId of ids) {
    let cur: number | undefined = rawId;
    let guard = 0;
    while (cur && cur > 0 && guard++ < 10) {
      result.add(cur);
      const m = map.get(cur);
      cur = m?.parentId;
    }
  }
  return Array.from(result);
}

async function loadRolePermissions(role: SystemRoleApi.Role) {
  if (!role.id) return;
  selectedRoleId.value = role.id;
  loadingRolePerm.value = true;
  try {
    const scope = role.dataScope === DATA_SCOPE_ALL ? DATA_SCOPE_ALL : DATA_SCOPE_SELF;
    draftDataScope.value = scope;
    initialDataScope.value = scope;

    if (LOCKED_ROLE_CODES.includes(role.code)) {
      const all = new Set(allMatrixMenuIds.value);
      checkedIds.value = all;
      extraMenuIds.value = [];
      initialCheckedKey.value = Array.from(all).sort((a, b) => a - b).join(',');
      return;
    }

    const menuIds = (await getRoleMenuList(role.id).catch(() => [])) ?? [];
    const matrixSet = allMatrixMenuIds.value;
    const picked = new Set<number>();
    const extras: number[] = [];
    for (const id of menuIds) {
      if (matrixSet.has(id)) {
        picked.add(id);
      } else {
        // 仅保留非目录/菜单类的其他隐式按钮权限；父目录由 collectWithAncestors 自动重建
        const m = menuById.value.get(id);
        if (m && m.type === 3) extras.push(id);
      }
    }
    checkedIds.value = picked;
    extraMenuIds.value = extras;
    initialCheckedKey.value = Array.from(picked).sort((a, b) => a - b).join(',');
  } finally {
    loadingRolePerm.value = false;
  }
}

function resetDraft() {
  if (!currentRole.value) return;
  loadRolePermissions(currentRole.value);
}

async function savePermissions() {
  const role = currentRole.value;
  if (!role?.id || isLockedRole.value) return;
  savingPerm.value = true;
  try {
    const finalMenuIds = collectWithAncestors([...checkedIds.value, ...extraMenuIds.value]);
    await assignRoleMenu({ roleId: role.id, menuIds: finalMenuIds });
    if (draftDataScope.value !== initialDataScope.value) {
      await assignRoleDataScope({
        roleId: role.id,
        dataScope: draftDataScope.value,
        dataScopeDeptIds: [],
      });
      role.dataScope = draftDataScope.value;
    }
    initialCheckedKey.value = Array.from(checkedIds.value).sort((a, b) => a - b).join(',');
    initialDataScope.value = draftDataScope.value;
    message.success(`已保存「${role.name}」的权限配置`);
  } finally {
    savingPerm.value = false;
  }
}

// ===== 新建 / 重命名 / 删除角色 =====
const roleModalOpen = ref(false);
useEscapeToClose(roleModalOpen, () => (roleModalOpen.value = false));
const savingRole = ref(false);
const roleForm = reactive({
  id: undefined as number | undefined,
  name: '',
  copyFromRoleId: undefined as number | undefined,
});

function openCreateRole() {
  const defaultCopy = roles.value.find((r) => r.code === 'cgch_sales')?.id;
  Object.assign(roleForm, { id: undefined, name: '', copyFromRoleId: defaultCopy });
  roleModalOpen.value = true;
}

function openRenameRole(role: SystemRoleApi.Role) {
  Object.assign(roleForm, { id: role.id, name: role.name, copyFromRoleId: undefined });
  roleModalOpen.value = true;
}

async function saveRoleModal() {
  const name = roleForm.name.trim();
  if (!name) return message.warning('请填写角色名称');
  savingRole.value = true;
  try {
    if (roleForm.id) {
      const target = roles.value.find((r) => r.id === roleForm.id);
      if (!target) return;
      await updateRole({
        ...target,
        name,
        sort: target.sort ?? 10,
        status: target.status ?? 0,
      });
      message.success('角色名称已更新');
      roleModalOpen.value = false;
      await refreshRoles(roleForm.id);
      emit('roles-changed');
    } else {
      const code = `custom_${Date.now().toString(36)}`;
      const newId = (await createRole({
        name,
        code,
        sort: roles.value.length + 1,
        status: 0,
        type: 2,
        dataScope: DATA_SCOPE_SELF,
        dataScopeDeptIds: [],
      })) as unknown as number;

      // 默认数据范围设为「仅看本人」，如果选择了复制模板角色则同步复制菜单权限与数据范围
      let copyScope = DATA_SCOPE_SELF;
      if (roleForm.copyFromRoleId) {
        const srcRole = roles.value.find((r) => r.id === roleForm.copyFromRoleId);
        if (srcRole) {
          copyScope = srcRole.dataScope === DATA_SCOPE_ALL ? DATA_SCOPE_ALL : DATA_SCOPE_SELF;
          const srcMenus = (await getRoleMenuList(roleForm.copyFromRoleId).catch(() => [])) ?? [];
          if (srcMenus.length > 0) {
            await assignRoleMenu({ roleId: newId, menuIds: srcMenus });
          }
        }
      }
      await assignRoleDataScope({ roleId: newId, dataScope: copyScope, dataScopeDeptIds: [] });

      message.success(`已创建角色「${name}」`);
      roleModalOpen.value = false;
      await refreshRoles(newId);
      emit('roles-changed');
    }
  } finally {
    savingRole.value = false;
  }
}

function confirmDeleteRole(role: SystemRoleApi.Role) {
  if (!role.id || isBuiltinRole(role)) return;
  Modal.confirm({
    title: `删除角色「${role.name}」？`,
    content: '删除后，原先属于该角色的成员将失去对应权限，请先在成员列表将他们调整到其他角色。',
    okText: '确认删除',
    okButtonProps: { danger: true },
    cancelText: '取消',
    onOk: async () => {
      await deleteRole(role.id!);
      message.success('已删除角色');
      const nextId = selectedRoleId.value === role.id ? undefined : selectedRoleId.value;
      await refreshRoles(nextId);
      emit('roles-changed');
    },
  });
}

async function refreshRoles(selectId?: number) {
  const list = ((await getSimpleRoleList()) ?? []) as SystemRoleApi.Role[];
  // 排序：管理员在前，其次 业务员 / 运营 / 业务员+运营，自定义角色排在后面
  roles.value = list.sort((a, b) => {
    const rank = (r: SystemRoleApi.Role) => {
      if (LOCKED_ROLE_CODES.includes(r.code)) return 0;
      const idx = BUILTIN_EDITABLE_CODES.indexOf(r.code);
      return idx >= 0 ? idx + 1 : 10;
    };
    const diff = rank(a) - rank(b);
    return diff !== 0 ? diff : (a.sort ?? 99) - (b.sort ?? 99);
  });
  const target = (selectId && roles.value.find((r) => r.id === selectId))
    ?? roles.value.find((r) => !LOCKED_ROLE_CODES.includes(r.code))
    ?? roles.value[0];
  if (target) {
    await loadRolePermissions(target);
  }
}

function selectRole(role: SystemRoleApi.Role) {
  if (role.id === selectedRoleId.value) return;
  if (isDirty.value) {
    Modal.confirm({
      title: '当前角色的权限尚未保存',
      content: '切换角色会放弃刚才的勾选修改，是否继续？',
      okText: '放弃修改并切换',
      cancelText: '留在这里',
      onOk: () => loadRolePermissions(role),
    });
    return;
  }
  loadRolePermissions(role);
}

onMounted(async () => {
  loadingInit.value = true;
  try {
    allMenus.value = ((await getSimpleMenusList()) ?? []) as SystemMenuApi.Menu[];
    await refreshRoles();
  } finally {
    loadingInit.value = false;
  }
});
</script>

<template>
  <Spin :spinning="loadingInit">
    <div class="flex flex-col gap-4 lg:flex-row lg:items-start">
      <!-- 左侧：公司角色列表 -->
      <aside class="w-full shrink-0 rounded-xl border border-[#E5E5EA] bg-[#FAFAFC] p-3 lg:w-[236px]">
        <div class="mb-2.5 flex items-center justify-between px-1">
          <span class="text-[13px] font-semibold text-[#1D1D1F]">公司角色</span>
          <Button type="link" size="small" class="flex items-center gap-1 px-1 text-[13px] font-medium text-[#0071E3]" @click="openCreateRole">
            <template #icon><IconifyIcon icon="lucide:plus" class="h-3.5 w-3.5" /></template>
            新建角色
          </Button>
        </div>

        <div class="flex flex-col gap-1">
          <div
            v-for="role in roles"
            :key="role.id"
            class="group flex cursor-pointer items-center justify-between rounded-lg px-2.5 py-2 transition-colors duration-150"
            :class="role.id === selectedRoleId ? 'bg-[#0071E3]/10 text-[#0071E3]' : 'text-[#1D1D1F] hover:bg-black/[0.04]'"
            @click="selectRole(role)"
          >
            <div class="flex min-w-0 items-center gap-1.5">
              <IconifyIcon v-if="LOCKED_ROLE_CODES.includes(role.code)" icon="lucide:lock" class="h-3.5 w-3.5 shrink-0 opacity-70" />
              <span class="truncate text-[13px]" :class="role.id === selectedRoleId ? 'font-semibold' : 'font-medium'">
                {{ role.name }}
              </span>
              <span
                v-if="LOCKED_ROLE_CODES.includes(role.code)"
                class="shrink-0 rounded bg-black/[0.06] px-1.5 py-0.5 text-[11px] text-[#636366]"
              >
                全部权限
              </span>
              <span
                v-else-if="BUILTIN_EDITABLE_CODES.includes(role.code)"
                class="shrink-0 rounded bg-black/[0.05] px-1.5 py-0.5 text-[11px] text-[#636366]"
              >
                预设
              </span>
            </div>

            <div
              v-if="!isBuiltinRole(role)"
              class="flex shrink-0 items-center gap-0.5 opacity-0 transition-opacity group-hover:opacity-100"
              @click.stop
            >
              <Tooltip title="重命名">
                <button
                  type="button"
                  class="flex h-6 w-6 items-center justify-center rounded text-[#636366] hover:bg-black/[0.06] hover:text-[#1D1D1F]"
                  @click="openRenameRole(role)"
                >
                  <IconifyIcon icon="lucide:pencil" class="h-3.5 w-3.5" />
                </button>
              </Tooltip>
              <Tooltip title="删除角色">
                <button
                  type="button"
                  class="flex h-6 w-6 items-center justify-center rounded text-[#636366] hover:bg-[#FF3B30]/10 hover:text-[#FF3B30]"
                  @click="confirmDeleteRole(role)"
                >
                  <IconifyIcon icon="lucide:trash-2" class="h-3.5 w-3.5" />
                </button>
              </Tooltip>
            </div>
          </div>
        </div>
      </aside>

      <!-- 右侧：数据范围 + 权限矩阵卡片 -->
      <section class="min-w-0 flex-1">
        <Spin :spinning="loadingRolePerm">
          <div v-if="currentRole" class="flex flex-col gap-4">
            <!-- 顶部角色概览与数据可见范围 -->
            <div class="rounded-xl border border-[#E5E5EA] bg-white p-4">
              <div class="flex flex-wrap items-center justify-between gap-3">
                <div class="flex items-center gap-2">
                  <h3 class="m-0 text-[15px] font-semibold text-[#1D1D1F]">{{ currentRole.name }}</h3>
                  <Tag v-if="isLockedRole" color="blue" class="m-0">系统管理员 · 拥有全部权限</Tag>
                  <Tag v-else-if="BUILTIN_EDITABLE_CODES.includes(currentRole.code)" class="m-0">预设角色 · 可自由调整权限</Tag>
                  <Tag v-else color="geekblue" class="m-0">自定义角色</Tag>
                </div>

                <div v-if="!isLockedRole" class="flex items-center gap-2">
                  <Button v-if="isDirty" size="small" @click="resetDraft">
                    <template #icon><IconifyIcon icon="lucide:rotate-ccw" class="mr-1 inline h-3.5 w-3.5" /></template>
                    放弃修改
                  </Button>
                  <Button type="primary" size="small" :loading="savingPerm" :disabled="!isDirty" @click="savePermissions">
                    <template #icon><IconifyIcon icon="lucide:save" class="mr-1 inline h-3.5 w-3.5" /></template>
                    保存权限
                  </Button>
                </div>
              </div>

              <div class="mt-3 flex flex-wrap items-center gap-3 border-t border-[#F2F2F7] pt-3">
                <span class="text-[13px] font-medium text-[#636366]">数据可见范围</span>
                <RadioGroup v-model:value="draftDataScope" :disabled="isLockedRole" size="small">
                  <Radio :value="DATA_SCOPE_SELF">
                    <span class="text-[13px] text-[#1D1D1F]">仅看自己负责的客资与会话</span>
                  </Radio>
                  <Radio :value="DATA_SCOPE_ALL">
                    <span class="text-[13px] text-[#1D1D1F]">查看全公司客资与会话</span>
                  </Radio>
                </RadioGroup>
              </div>
            </div>

            <!-- 4 大业务模块权限矩阵卡片 -->
            <div
              v-for="mod in resolvedMatrix"
              :key="mod.key"
              class="overflow-hidden rounded-xl border border-[#E5E5EA] bg-white"
            >
              <!-- 模块标题栏 -->
              <div class="flex items-center justify-between border-b border-[#E5E5EA] bg-[#FAFAFC] px-4 py-3">
                <div class="flex items-center gap-2.5">
                  <Checkbox
                    :checked="getModuleStats(mod).checked"
                    :indeterminate="getModuleStats(mod).indeterminate"
                    :disabled="isLockedRole"
                    @change="(e: any) => toggleModule(mod, !!e.target.checked)"
                  />
                  <IconifyIcon :icon="mod.icon" class="h-4 w-4 text-[#0071E3]" />
                  <span class="text-[14px] font-semibold text-[#1D1D1F]">{{ mod.label }}</span>
                </div>
                <span class="text-[13px] font-medium text-[#636366] tabular-nums">
                  {{ getModuleStats(mod).selected }}/{{ getModuleStats(mod).total }}
                </span>
              </div>

              <!-- 子模块行 -->
              <div
                v-for="(row, idx) in mod.rows"
                :key="row.key"
                class="flex flex-col sm:flex-row"
                :class="idx < mod.rows.length - 1 ? 'border-b border-[#F2F2F7]' : ''"
              >
                <!-- 左侧子模块复选框 -->
                <div class="flex w-full shrink-0 items-center gap-2.5 border-b border-[#F2F2F7] bg-[#FCFCFD] px-4 py-3 sm:w-[168px] sm:border-r sm:border-b-0">
                  <Checkbox
                    :checked="getRowStats(row).checked"
                    :indeterminate="getRowStats(row).indeterminate"
                    :disabled="isLockedRole"
                    @change="(e: any) => toggleRow(row, !!e.target.checked)"
                  />
                  <span class="text-[13px] font-medium text-[#1D1D1F]">{{ row.label }}</span>
                </div>

                <!-- 右侧 5 列操作复选框矩阵 -->
                <div class="grid flex-1 grid-cols-2 gap-x-4 gap-y-2.5 px-4 py-3 sm:grid-cols-3 xl:grid-cols-5">
                  <label
                    v-for="act in row.actions"
                    :key="act.key"
                    class="flex items-center gap-2 text-[13px] select-none"
                    :class="isLockedRole ? 'cursor-default text-[#636366]' : 'cursor-pointer text-[#1D1D1F]'"
                  >
                    <Checkbox
                      :checked="isActionChecked(act)"
                      :disabled="isLockedRole"
                      @change="(e: any) => toggleAction(row, act, !!e.target.checked)"
                    />
                    <span class="truncate">{{ act.label }}</span>
                  </label>
                </div>
              </div>
            </div>

            <!-- 底部未保存浮动提示栏 -->
            <div
              v-if="isDirty && !isLockedRole"
              class="sticky bottom-2 z-10 flex items-center justify-between rounded-xl border border-[#0071E3]/25 bg-white/95 px-4 py-3 shadow-sm backdrop-blur"
            >
              <span class="text-[13px] font-medium text-[#1D1D1F]">
                「{{ currentRole.name }}」有未保存的权限修改
              </span>
              <div class="flex items-center gap-2">
                <Button size="small" @click="resetDraft">放弃修改</Button>
                <Button type="primary" size="small" :loading="savingPerm" @click="savePermissions">保存权限</Button>
              </div>
            </div>
          </div>
        </Spin>
      </section>
    </div>

    <!-- 新建 / 重命名角色弹窗 -->
    <Modal
      v-model:open="roleModalOpen"
      :mask-closable="true"
      :title="roleForm.id ? '重命名角色' : '新建角色'"
      :confirm-loading="savingRole"
      ok-text="确定"
      @ok="saveRoleModal"
    >
      <Form layout="vertical" class="mt-3">
        <FormItem label="角色名称" required>
          <Input v-model:value="roleForm.name" :maxlength="20" placeholder="例如：业务主管、跟单专员、客服组长" />
        </FormItem>
        <FormItem v-if="!roleForm.id" label="初始权限模板（可选）" extra="选一个已有角色作为起点，创建后可以随时勾选微调">
          <Select v-model:value="roleForm.copyFromRoleId" allow-clear placeholder="空白角色（不复制任何权限）">
            <Select.Option v-for="r in roles" :key="r.id" :value="r.id">
              {{ r.name }}
            </Select.Option>
          </Select>
        </FormItem>
      </Form>
    </Modal>
  </Spin>
</template>
