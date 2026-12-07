<script lang="ts" setup>
/**
 * 进阶调优合集（小白可跳过，老手随时精细配置）：
 * 完整保留「教话术与案例库」「详细技能与联网搜索」「完整转人工、工作时间与黑名单」全部能力。
 */
import { computed, defineAsyncComponent, markRaw } from 'vue';
import { useRoute, useRouter } from 'vue-router';

import { IconifyIcon } from '@vben/icons';

import { ApSkeleton } from '#/components/apple';

const route = useRoute();
const router = useRouter();

const lazy = (loader: () => Promise<any>) =>
  markRaw(
    defineAsyncComponent({
      loader,
      loadingComponent: ApSkeleton,
      delay: 120,
    }),
  );

const SUBS = [
  {
    key: 'scripts',
    label: '教话术与案例库',
    icon: 'lucide:message-square-quote',
    view: lazy(() => import('./scripts.vue')),
  },
  {
    key: 'skills',
    label: '详细技能与联网',
    icon: 'lucide:cpu',
    view: lazy(() => import('./skills.vue')),
  },
  {
    key: 'handoff',
    label: '工作时间与黑名单',
    icon: 'lucide:sliders-horizontal',
    view: lazy(() => import('./handoff.vue')),
  },
  {
    key: 'logs',
    label: 'AI 回复日志',
    icon: 'lucide:history',
    view: lazy(() => import('./logs.vue')),
  },
];

const currentSub = computed(
  () => SUBS.find((s) => s.key === route.query.sub) ?? SUBS[0]!,
);

function pickSub(key: string) {
  router.replace({ query: { tab: 'advanced', sub: key } });
}
</script>

<template>
  <div class="adv">
    <div class="adv__bar">
      <div class="adv__seg" role="tablist" aria-label="高级调优模块">
        <button
          v-for="s in SUBS"
          :key="s.key"
          type="button"
          role="tab"
          :aria-selected="currentSub.key === s.key"
          class="adv__tab"
          :class="{ on: currentSub.key === s.key }"
          @click="pickSub(s.key)"
        >
          <IconifyIcon :icon="s.icon" class="size-3.5" />
          <span>{{ s.label }}</span>
        </button>
      </div>
    </div>

    <div :key="currentSub.key" class="adv__pane">
      <component :is="currentSub.view" />
    </div>
  </div>
</template>

<style scoped>
.adv {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.adv__bar {
  display: flex;
  align-items: center;
  justify-content: flex-start;
}

.adv__seg {
  display: inline-flex;
  flex-wrap: wrap;
  gap: 3px;
  padding: 3.5px;
  background: rgb(118 118 128 / 11%);
  border-radius: 12px;
}

.adv__tab {
  display: inline-flex;
  gap: 6px;
  align-items: center;
  height: 32px;
  padding: 0 13px;
  font-size: 12.5px;
  font-weight: 500;
  color: #636366;
  cursor: pointer;
  background: transparent;
  border: 0;
  border-radius: 9px;
  transition:
    background-color 160ms cubic-bezier(0.16, 1, 0.3, 1),
    color 160ms cubic-bezier(0.16, 1, 0.3, 1),
    box-shadow 160ms cubic-bezier(0.16, 1, 0.3, 1);
}

.adv__tab:hover:not(.on) {
  color: #1d1d1f;
}

.adv__tab.on {
  font-weight: 600;
  color: #1d1d1f;
  background: #fff;
  box-shadow: 0 1px 4px rgb(0 0 0 / 8%);
}

.adv__pane {
  animation: advFadeIn 180ms cubic-bezier(0.16, 1, 0.3, 1);
}

@keyframes advFadeIn {
  from {
    opacity: 0;
    transform: translateY(4px);
  }
  to {
    opacity: 1;
    transform: translateY(0);
  }
}

@media (prefers-reduced-motion: reduce) {
  .adv__pane {
    animation: none;
  }
}
</style>
