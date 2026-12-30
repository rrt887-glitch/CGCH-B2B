import type { RouteRecordRaw } from 'vue-router';

/**
 * 草根出海主导航对应的六个页面（与原网站 v3 版一致）。
 * 左侧图标导航见 layouts/basic.vue；页面内的子功能通过「页面菜单」或分步标签切换，地址带 ?tab= 参数。
 */
const routes: RouteRecordRaw[] = [
  // 旧版地址兼容：改版前保存的书签 / 外部旧链接（vben 默认示例路径）重定向到看板，
  // 避免用户点到旧链接看到 404 页面。
  {
    name: 'CgchLegacyDashboard',
    path: '/dashboard',
    redirect: '/v3/dashboard',
    meta: { title: '看板', hideInMenu: true },
  },
  {
    name: 'CgchLegacyDashboardAnalytics',
    path: '/dashboard/analytics',
    redirect: '/v3/dashboard',
    meta: { title: '看板', hideInMenu: true },
  },
  {
    name: 'CgchV3',
    path: '/v3',
    meta: { title: '草根出海', hideInMenu: true },
    children: [
      {
        name: 'CgchV3Dashboard',
        path: 'dashboard',
        component: () => import('#/views/cgch/v3/dashboard/index.vue'),
        meta: { title: '看板', affixTab: true },
      },
      {
        name: 'CgchV3Conversation',
        path: 'conversation',
        component: () => import('#/views/cgch/v3/conversation/index.vue'),
        meta: { title: '会话' },
      },
      {
        name: 'CgchV3Crm',
        path: 'crm',
        component: () => import('#/views/cgch/v3/crm/workbench/index.vue'),
        meta: { title: '管理客户' },
      },
      {
        name: 'CgchV3Agent',
        path: 'agent',
        component: () => import('#/views/cgch/v3/agent/index.vue'),
        meta: { title: '智能体' },
      },
      {
        name: 'CgchV3CrmLegacy',
        path: 'crm-legacy',
        component: () => import('#/views/cgch/v3/crm/index.vue'),
        meta: { title: '管理客户（旧版）', hideInMenu: true },
      },
      {
        name: 'CgchV3Channel',
        path: 'channel',
        component: () => import('#/views/cgch/config/channels/index.vue'),
        meta: { title: '渠道' },
      },
      {
        name: 'CgchV3Settings',
        path: 'settings',
        component: () => import('#/views/cgch/v3/settings/index.vue'),
        meta: { title: '设置' },
      },
      {
        // 平台运营：开户、账号数、到期、停用，进入客户后台（只有平台账号能看到入口，接口也按平台权限校验）
        name: 'CgchV3PlatformTenants',
        path: 'platform/tenants',
        component: () => import('#/views/cgch/v3/platform/tenants.vue'),
        meta: { title: '客户管理', authority: ['system:tenant:query'] },
      },
      {
        // 平台运营：全平台统一维护「外贸工厂业务员」默认指令与动态销售话术规则（仅平台超管可见）
        name: 'CgchV3PlatformAiPolicy',
        path: 'platform/ai-policy',
        component: () => import('#/views/cgch/v3/platform/ai-policy.vue'),
        meta: { title: 'AI 出厂话术配置', authority: ['system:tenant:query'] },
      },
    ],
  },
];

export default routes;
