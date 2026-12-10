<script lang="ts">
import type { TenantAiHealth } from '#/api/channel/ai';

import { ref } from 'vue';

import { useUserStore } from '@vben/stores';

import { dismissAiHealth, getAiConfig, getAiHealth } from '#/api/channel/ai';

const state = ref<TenantAiHealth>({
  configured: false,
  healthy: true,
  model: '',
  deepModel: '',
});
let lastFetchAt = 0;
let inflight: null | Promise<void> = null;

export async function refreshTenantAiHealth(force = false) {
  const now = Date.now();
  if (!force && now - lastFetchAt < 20_000) return;
  if (inflight) return inflight;
  inflight = (async () => {
    try {
      const res = await getAiHealth();
      if (res && typeof res === 'object') {
        state.value = {
          configured: Boolean(res.configured),
          healthy: res.healthy !== false,
          model: res.model || '',
          deepModel: res.deepModel || '',
          errorType: res.errorType,
          title: res.title,
          detail: res.detail,
          time: res.time,
        };
        lastFetchAt = Date.now();
        return;
      }
    } catch {
      // 仅管理员在 /health 不可用时降级读取 getAiConfig；普通成员跳过避免触发 403 报错弹窗
      try {
        const roles = useUserStore().userRoles ?? [];
        const isAdmin = roles.some((r) => r === 'tenant_admin' || r === 'super_admin');
        if (!isAdmin) return;
        const cfg = await getAiConfig();
        state.value = {
          configured: Boolean(cfg.hasApiKey && cfg.llmModel),
          healthy: true,
          model: cfg.llmModel || '',
          deepModel: cfg.deepModel || '',
        };
        lastFetchAt = Date.now();
      } catch {
        // 无权限或未登录时保持静默
      }
    } finally {
      inflight = null;
    }
  })();
  return inflight;
}

export function useTenantAiStatus() {
  return {
    aiHealth: state,
    refreshTenantAiHealth,
    async dismissAlert() {
      state.value = { ...state.value, healthy: true, title: undefined, detail: undefined };
      try {
        await dismissAiHealth();
      } catch {
        // ignore
      }
    },
  };
}
</script>

<script lang="ts" setup>
import { computed, onMounted } from 'vue';
import { useRouter } from 'vue-router';

import { IconifyIcon } from '@vben/icons';
import { useUserStore } from '@vben/stores';

const emit = defineEmits<{
  openConfig: [];
}>();

const props = withDefaults(
  defineProps<{
    inlineConfig?: boolean;
  }>(),
  {
    inlineConfig: false,
  },
);

const router = useRouter();
const userStore = useUserStore();
const isAiAdmin = computed(() =>
  (userStore.userRoles ?? []).some((r) => r === 'tenant_admin' || r === 'super_admin'),
);
const { aiHealth, dismissAlert } = useTenantAiStatus();

onMounted(() => {
  refreshTenantAiHealth();
});

function goFix() {
  if (props.inlineConfig) {
    emit('openConfig');
    return;
  }
  router.push({ path: '/v3/agent', query: { openModel: '1' } });
}
</script>

<template>
  <div
    v-if="!aiHealth.healthy"
    class="mb-3 flex flex-wrap items-center justify-between gap-2 rounded-xl border border-solid border-[#F59E0B]/35 bg-[#FFFBEB] px-3.5 py-2 text-[12.5px] text-[#92400E]"
  >
    <div class="flex min-w-0 items-center gap-2">
      <IconifyIcon icon="lucide:triangle-alert" class="size-4 shrink-0 text-[#D97706]" />
      <span class="min-w-0 truncate">
        <b class="font-semibold">{{ aiHealth.title || '租户大模型接口调用异常' }}</b>
        <span v-if="aiHealth.detail" class="ml-1 opacity-85">（{{ aiHealth.detail }}）</span>
        <span class="ml-1 text-[#B45309]">· 已自动切换本地多语种词库兜底防丢单</span>
      </span>
    </div>
    <div class="flex shrink-0 items-center gap-2">
      <button
        v-if="isAiAdmin"
        type="button"
        class="cursor-pointer rounded-full border-0 bg-[#D97706] px-2.5 py-1 text-[11.5px] font-medium text-white transition hover:bg-[#B45309]"
        @click="goFix"
      >
        检查模型配置 ›
      </button>
      <span v-else class="text-[11.5px] text-[#B45309]">请联系管理员检查模型配置</span>
      <button
        type="button"
        class="cursor-pointer border-0 bg-transparent px-1 text-[11.5px] text-[#92400E]/75 hover:text-[#92400E]"
        @click="dismissAlert"
      >
        忽略
      </button>
    </div>
  </div>
</template>
