<script lang="ts" setup>
/**
 * 今日看板（精简版）：
 * 1. 今日概览：AI 自动值守表现、4 项核心跳转指标、待人工处理事项（支持内联展开全部）、近 7 天询盘曲线与渠道在线状态
 * 2. 经营报表：进线与发出趋势、获客渠道与国家转化分布、团队成员接待与成交产出明细
 */
import type { Dayjs } from 'dayjs';

import type { ChannelDashboardV3Api } from '#/api/channel/dashboard';

import { computed, defineAsyncComponent, onActivated, onMounted, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';

import { IconifyIcon } from '@vben/icons';
import { useUserStore } from '@vben/stores';

import { RangePicker, Spin, Tooltip } from 'ant-design-vue';
import dayjs from 'dayjs';

import { getDashboardV3 } from '#/api/channel/dashboard';
import { ApSkeleton } from '#/components/apple';

import AppleToday from './apple-today.vue';

defineOptions({ name: 'CgchV3Dashboard' });

const router = useRouter();
const route = useRoute();
const userStore = useUserStore();

const TABS = [
  { label: '今日概览', value: 'data', icon: 'lucide:sparkles' },
  { label: '经营报表', value: 'business', icon: 'lucide:bar-chart-3' },
];
const BusinessAnalysis = defineAsyncComponent({
  loader: () => import('#/views/cgch/board/overview/index.vue'),
  loadingComponent: ApSkeleton,
  delay: 120,
});

function resolveInitialTab(q?: unknown) {
  if (q === 'business' || q === 'customers') return 'business';
  return 'data';
}

const tab = ref(resolveInitialTab(route.query.tab));
watch(tab, (v) =>
  router.replace({
    query: { ...route.query, tab: v === 'data' ? undefined : v },
  }),
);

const WEEKDAYS = ['星期日', '星期一', '星期二', '星期三', '星期四', '星期五', '星期六'];
const todayDateStr = computed(
  () => `${dayjs().format('MM 月 DD 日')} · ${WEEKDAYS[dayjs().day()]}`,
);
const greetingPrefix = computed(() => {
  const h = dayjs().hour();
  if (h < 11) return '早上好';
  if (h < 14) return '中午好';
  if (h < 18) return '下午好';
  return '晚上好';
});
const nickname = computed(
  () => userStore.userInfo?.realName || (userStore.userInfo as any)?.nickname || '',
);

const range = ref<[Dayjs, Dayjs]>([dayjs(), dayjs()]);
const activePreset = ref<number | string>(1);
const PRESETS = [
  { label: '今天', value: 1 },
  { label: '近 7 天', value: 7 },
  { label: '近 30 天', value: 30 },
];
const loading = ref(false);
const data = ref<ChannelDashboardV3Api.Overview>();

function preset(days: number | string) {
  const n = Number(days);
  activePreset.value = n;
  range.value = [dayjs().subtract(n - 1, 'day'), dayjs()];
  load();
}
function onRangeChange() {
  activePreset.value = '';
  load();
}

const pendingCount = computed(
  () =>
    (data.value?.support.im.length ?? 0) +
    (data.value?.support.mail.length ?? 0),
);

const loadError = ref(false);
let requestSequence = 0;
let lastLoadedAt = 0;
async function load(silent?: boolean | Event) {
  const sequence = ++requestSequence;
  if (silent !== true) loading.value = true;
  loadError.value = false;
  try {
    const result = await getDashboardV3(
      range.value[0].format('YYYY-MM-DD'),
      range.value[1].format('YYYY-MM-DD'),
    );
    if (sequence === requestSequence) {
      data.value = result;
      lastLoadedAt = Date.now();
    }
  } catch {
    if (sequence === requestSequence) loadError.value = true;
  } finally {
    if (sequence === requestSequence) loading.value = false;
  }
}

const updated = computed(() =>
  data.value ? dayjs(data.value.updateTime).format('HH:mm') : '',
);

function openItem(i: ChannelDashboardV3Api.SupportItem) {
  router.push({
    path: '/v3/conversation',
    query: { channel: i.channel, ref: String(i.refId) },
  });
}

onMounted(() => void load());
onActivated(() => {
  // KeepAlive 瞬切回看板时，距上次刷新超过 15 秒则后台静默拉取最新数据（无 Loading 闪烁）
  if (lastLoadedAt > 0 && Date.now() - lastLoadedAt > 15_000) {
    void load(true);
  }
});
</script>

<template>
  <div class="v3-dash">
    <!-- 顶部板块切换胶囊栏（精简为「今日概览 + 经营报表」双视图） -->
    <div class="dash-nav-row">
      <div class="dash-tabs" role="tablist" aria-label="工作台视图">
        <button
          v-for="t in TABS"
          :key="t.value"
          type="button"
          role="tab"
          :aria-selected="tab === t.value"
          class="dash-tab"
          :class="{ on: tab === t.value }"
          @click="tab = t.value"
        >
          <IconifyIcon :icon="t.icon" class="size-3.5" />
          <span>{{ t.label }}</span>
        </button>
      </div>
    </div>

    <div :key="tab" class="dash-pane">
      <BusinessAnalysis v-if="tab === 'business'" />
      <div v-else>
        <!-- 今日问候与时段筛选栏 -->
        <div class="v3-dash__bar">
          <div class="today-heading">
            <div class="today-date">{{ todayDateStr }}</div>
            <h1>
              {{ greetingPrefix }}{{ nickname ? `，${nickname}` : '' }}
              <span v-if="pendingCount" class="pending-badge">
                {{ pendingCount }} 项待你处理
              </span>
            </h1>
            <div v-if="loadError && !data" class="mt-1 text-[12.5px] text-[#FF3B30]">
              今日数据加载失败，请
              <a class="cursor-pointer text-[#0071E3] underline" @click="load()">点击重试</a>
            </div>
          </div>

          <div class="v3-dash__controls">
            <div class="preset-seg" role="group" aria-label="快捷日期范围">
              <button
                v-for="p in PRESETS"
                :key="p.value"
                type="button"
                :class="{ on: activePreset === p.value }"
                @click="preset(p.value)"
              >
                {{ p.label }}
              </button>
            </div>

            <div class="range-pill">
              <IconifyIcon icon="lucide:calendar" class="size-3.5 shrink-0 text-[#8E8E93]" />
              <RangePicker
                v-model:value="range"
                :allow-clear="false"
                :bordered="false"
                size="small"
                format="MM月DD日"
                :disabled-date="(d: Dayjs) => d.isAfter(dayjs(), 'day')"
                class="w-44"
                @change="onRangeChange"
              />
            </div>

            <Tooltip :title="updated ? `数据更新于 ${updated}，点击刷新` : '刷新数据'">
              <button
                type="button"
                class="dash-refresh-btn"
                aria-label="刷新数据"
                @click="load"
              >
                <IconifyIcon
                  icon="lucide:refresh-cw"
                  class="size-3.5"
                  :class="{ 'animate-spin': loading }"
                />
                <span v-if="updated" class="tabular-nums">{{ updated }}</span>
              </button>
            </Tooltip>
          </div>
        </div>

        <ApSkeleton v-if="loading && !data" variant="cards" :rows="4" />
        <Spin v-else :spinning="loading">
          <AppleToday
            :data="data"
            @open="openItem"
            @go-report="tab = 'business'"
          />
        </Spin>
      </div>
    </div>
  </div>
</template>

<style scoped>
.v3-dash {
  padding: 18px 24px 28px;
}

.dash-nav-row {
  display: flex;
  gap: 8px;
  align-items: center;
  justify-content: space-between;
  min-width: 0;
  margin-bottom: 10px;
}

.dash-tabs {
  display: inline-flex;
  gap: 3px;
  max-width: 100%;
  padding: 3.5px;
  overflow-x: auto;
  scrollbar-width: none;
  background: rgb(118 118 128 / 11%);
  border-radius: 12px;
  -webkit-overflow-scrolling: touch;
}

.dash-tabs::-webkit-scrollbar {
  display: none;
}

.dash-tab {
  display: inline-flex;
  flex: 0 0 auto;
  gap: 6px;
  align-items: center;
  height: 31px;
  padding: 0 14px;
  font-size: 13px;
  font-weight: 500;
  color: #6e6e73;
  white-space: nowrap;
  cursor: pointer;
  background: transparent;
  border: 0;
  border-radius: 9px;
  transition: all var(--ap-dur-fast) var(--ap-ease);
}

.dash-tab:hover:not(.on) {
  color: #1d1d1f;
}

.dash-tab.on {
  font-weight: 600;
  color: #1d1d1f;
  background: #fff;
  box-shadow:
    0 1px 4px rgb(0 0 0 / 8%),
    0 0 0 0.5px rgb(0 0 0 / 4%);
}

.dash-pane {
  animation: ap-fade-up 220ms var(--ap-ease-out) both;
}

.v3-dash__bar {
  display: flex;
  flex-wrap: wrap;
  gap: 14px 20px;
  align-items: flex-end;
  justify-content: space-between;
  padding: 8px 2px 18px;
}

.today-date {
  font-size: 12.5px;
  font-weight: 600;
  color: #86868b;
  letter-spacing: 0.01em;
}

.today-heading h1 {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
  align-items: center;
  margin: 4px 0 0;
  font-size: 25px;
  font-weight: 700;
  color: #1d1d1f;
  letter-spacing: -0.02em;
}

.pending-badge {
  display: inline-flex;
  align-items: center;
  height: 26px;
  padding: 0 11px;
  font-size: 12.5px;
  font-weight: 600;
  color: #007aff;
  background: #e8f2ff;
  border-radius: 999px;
}

.v3-dash__controls {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  align-items: center;
}

.preset-seg {
  display: inline-flex;
  gap: 2px;
  padding: 3px;
  background: rgb(255 255 255 / 78%);
  border-radius: 999px;
  box-shadow:
    0 1px 2px rgb(0 0 0 / 4%),
    inset 0 0 0 0.5px rgb(0 0 0 / 8%);
}

.preset-seg button {
  height: 28px;
  padding: 0 12px;
  font-size: 12.5px;
  font-weight: 500;
  color: #6e6e73;
  cursor: pointer;
  background: transparent;
  border: 0;
  border-radius: 999px;
  transition: all var(--ap-dur-fast);
}

.preset-seg button.on {
  font-weight: 600;
  color: #fff;
  background: #1d1d1f;
}

.range-pill {
  display: inline-flex;
  gap: 4px;
  align-items: center;
  height: 34px;
  padding: 0 6px 0 12px;
  background: rgb(255 255 255 / 86%);
  border-radius: 999px;
  box-shadow:
    0 1px 2px rgb(0 0 0 / 4%),
    inset 0 0 0 0.5px rgb(0 0 0 / 8%);
}

.dash-refresh-btn {
  display: inline-flex;
  gap: 5px;
  align-items: center;
  height: 34px;
  padding: 0 12px;
  font-size: 12px;
  font-weight: 500;
  color: #6e6e73;
  cursor: pointer;
  background: rgb(255 255 255 / 86%);
  border: 0;
  border-radius: 999px;
  box-shadow:
    0 1px 2px rgb(0 0 0 / 4%),
    inset 0 0 0 0.5px rgb(0 0 0 / 8%);
  transition: all var(--ap-dur-fast);
}

.dash-refresh-btn:hover {
  color: #1d1d1f;
  background: #fff;
}
</style>
