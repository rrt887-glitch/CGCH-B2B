<script lang="ts" setup>
/** 设置：macOS 系统设置风格分组二级侧栏 */
import type { HubGroup } from '../components/types';

import { watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';

import SideHub from '../components/side-hub.vue';

defineOptions({ name: 'CgchV3Settings' });

const route = useRoute();
const router = useRouter();

// 兼容旧链接：原「设置 → AI 接待设置」已完整并入「AI 助手」
watch(
  () => route.query.tab,
  (tab) => {
    if (tab === 'ai') {
      router.replace({ path: '/v3/agent', query: { tab: 'setup' } });
    }
  },
  { immediate: true },
);

const groups: HubGroup[] = [
  {
    label: '团队与分流',
    items: [
      {
        key: 'members',
        label: '成员与角色',
        icon: 'lucide:users',
        load: () => import('./members.vue'),
        codes: ['system:user:query', 'system:user:create', 'system:role:query'],
      },
      {
        key: 'routing',
        label: '消息分流设置',
        icon: 'lucide:git-branch',
        load: () => import('./routing.vue'),
        codes: ['channel:ai:config'],
      },
    ],
  },
  {
    label: '模板与物料',
    items: [
      {
        key: 'demandProducts',
        label: '需求产品选项',
        icon: 'lucide:package',
        load: () => import('./demand-products.vue'),
        codes: ['channel:ai:config'],
      },
      {
        key: 'cloud',
        label: '云盘文件',
        icon: 'lucide:folder',
        load: () => import('./cloud.vue'),
      },
      {
        key: 'templates',
        label: '消息模板',
        icon: 'lucide:message-square',
        load: () => import('#/views/cgch/config/templates/index.vue'),
        codes: ['channel:wa-account:query'],
      },
      {
        key: 'emailTemplates',
        label: '邮件模板',
        icon: 'lucide:mail',
        load: () => import('./email-templates.vue'),
      },
      {
        key: 'quickReplies',
        label: '话术库',
        icon: 'lucide:book-marked',
        load: () => import('./quick-replies.vue'),
        codes: ['channel:wa-message:send', 'channel:mail-message:send', 'channel:quick-reply:manage'],
      },
      {
        key: 'materials',
        label: '我的物料',
        icon: 'lucide:book-open',
        load: () => import('./my-materials.vue'),
        codes: ['channel:wa-message:send', 'channel:mail-message:send', 'channel:ai:knowledge', 'channel:ai:draft'],
      },
    ],
  },
  {
    label: '偏好',
    items: [
      {
        key: 'notifications',
        label: '通知设置',
        icon: 'lucide:bell',
        load: () => import('./notifications.vue'),
      },
      {
        key: 'translate',
        label: '翻译设置',
        icon: 'lucide:languages',
        load: () => import('./translate.vue'),
      },
    ],
  },
];
</script>

<template>
  <SideHub :groups="groups" menu-label="设置菜单" />
</template>
