<script lang="ts" setup>
/**
 * 租户到期前 30 天顶部倒计时提示条（全公司所有成员可见，非平台租户、非排查态）：
 * - 剩余 30~8 天：温和琥珀提醒；剩余 7~1 天：紧急浅红提醒；当天（0 天）：今日到期强提醒
 * - 每分钟自动刷新时钟，跨零点自动从 30 天 → 29 天 → … → 1 天 → 今天到期倒计时变化
 * - 支持关闭（按「租户 + 当日日期」记住，当天不再打扰，次日自动重新弹出）
 * - 点击「扫码续费」弹出客服微信二维码与微信号 Dove1038（支持一键复制）
 */
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue';

import { IconifyIcon } from '@vben/icons';
import { useAccessStore, useUserStore } from '@vben/stores';

import { Button, message, Modal } from 'ant-design-vue';
import dayjs from 'dayjs';

import { toDate } from '#/utils/datetime';

const props = defineProps<{
  /** 平台「进入客户后台」排查态时隐藏，避免打扰平台运营 */
  isPlatformVisit?: boolean;
}>();

const RENEW_WECHAT = 'Dove1038';
const RENEW_QR_SRC = '/brand/renew-wechat-qr.jpg';

const userStore = useUserStore();
const accessStore = useAccessStore();

const nowTick = ref(Date.now());
const dismissedDate = ref('');
const qrOpen = ref(false);
let tickTimer: ReturnType<typeof setInterval> | undefined;

const tenantId = computed(() => accessStore.tenantId ?? (userStore.userInfo as any)?.tenantId ?? 'default');
const todayKey = computed(() => dayjs(nowTick.value).format('YYYY-MM-DD'));
const storageKey = computed(() => `cgch:expiry-dismiss:${tenantId.value}`);

function syncDismissed() {
  try {
    dismissedDate.value = localStorage.getItem(storageKey.value) || '';
  } catch {
    dismissedDate.value = '';
  }
}

const rawExpireTime = computed(() => (userStore.userInfo as any)?.tenantExpireTime);
const isPlatformTenant = computed(() => Boolean((userStore.userInfo as any)?.tenantPlatform));

const expireDate = computed(() => toDate(rawExpireTime.value));

const daysLeft = computed<number | null>(() => {
  if (!expireDate.value) return null;
  return expireDate.value.endOf('day').diff(dayjs(nowTick.value).endOf('day'), 'day');
});

const expireDateText = computed(() =>
  expireDate.value ? expireDate.value.format('YYYY-MM-DD') : '',
);

const visible = computed(() => {
  if (props.isPlatformVisit || isPlatformTenant.value) return false;
  if (daysLeft.value === null || daysLeft.value < 0 || daysLeft.value > 30) return false;
  return dismissedDate.value !== todayKey.value;
});

const level = computed<'danger' | 'today' | 'warn'>(() => {
  if (daysLeft.value === 0) return 'today';
  if (daysLeft.value !== null && daysLeft.value <= 7) return 'danger';
  return 'warn';
});

const bannerMessage = computed(() => {
  const d = daysLeft.value;
  if (d === 0) {
    return `今日到期：您的企业服务将于今天（${expireDateText.value}）到期，请立即联系客服完成续费，以免中断消息收发与 AI 接待。`;
  }
  if (d !== null && d <= 7) {
    return `即将到期：您的企业服务仅剩 ${d} 天到期（${expireDateText.value}），到期后将暂停登录与自动接待，请尽快联系客服续费。`;
  }
  return `服务提醒：您的企业服务还剩 ${d} 天到期（${expireDateText.value}），请提前联系客服续费，以免影响业务使用。`;
});

function dismissToday() {
  dismissedDate.value = todayKey.value;
  try {
    localStorage.setItem(storageKey.value, todayKey.value);
  } catch {
    // ignore storage errors
  }
}

async function copyWechat() {
  try {
    await navigator.clipboard?.writeText(RENEW_WECHAT);
    message.success(`已复制客服微信号：${RENEW_WECHAT}`);
  } catch {
    message.info(`请手动添加客服微信：${RENEW_WECHAT}`);
  }
}

watch(storageKey, syncDismissed, { immediate: true });

onMounted(() => {
  tickTimer = setInterval(() => {
    nowTick.value = Date.now();
  }, 60_000);
});

onBeforeUnmount(() => {
  if (tickTimer) {
    clearInterval(tickTimer);
    tickTimer = undefined;
  }
});
</script>

<template>
  <div
    v-if="visible"
    class="cgch-expiry-bar"
    :class="`is-${level}`"
    role="status"
  >
    <div class="cgch-expiry-bar__left">
      <IconifyIcon
        :icon="level === 'warn' ? 'lucide:clock-alert' : 'lucide:alert-triangle'"
        class="size-4 shrink-0"
      />
      <span>{{ bannerMessage }}</span>
    </div>
    <div class="cgch-expiry-bar__actions">
      <button
        type="button"
        class="cgch-expiry-bar__btn"
        @click="qrOpen = true"
      >
        <IconifyIcon icon="lucide:qr-code" class="size-3.5" />
        <span>扫码续费（微信：{{ RENEW_WECHAT }}）</span>
      </button>
      <button
        type="button"
        class="cgch-expiry-bar__close"
        aria-label="今天不再提示"
        title="关闭（明天再次提醒）"
        @click="dismissToday"
      >
        <IconifyIcon icon="lucide:x" class="size-3.5" />
      </button>
    </div>
  </div>

  <Modal
    v-model:open="qrOpen"
    title="联系客服续费"
    :width="380"
    centered
    :footer="null"
  >
    <div class="flex flex-col items-center gap-3 py-2 text-center">
      <div class="text-[13px] text-[#6E6E73]">
        当前服务到期日：<b class="text-[#1D1D1F]">{{ expireDateText }}</b>
        <span v-if="daysLeft !== null" class="ml-1 text-[#C93400]">
          （{{ daysLeft === 0 ? '今天到期' : `还剩 ${daysLeft} 天` }}）
        </span>
      </div>
      <div class="rounded-2xl border border-black/[0.08] bg-white p-3 shadow-sm">
        <img
          :src="RENEW_QR_SRC"
          alt="客服续费微信二维码"
          class="block h-52 w-52 rounded-lg object-contain"
        />
      </div>
      <div class="flex items-center gap-2 rounded-xl bg-[#F5F5F7] px-3.5 py-2 text-[13px]">
        <span class="text-[#6E6E73]">客服微信号：</span>
        <b class="select-all font-mono text-[#1D1D1F]">{{ RENEW_WECHAT }}</b>
        <Button type="link" size="small" class="!px-1" @click="copyWechat">
          复制
        </Button>
      </div>
      <div class="text-[12px] text-[#86868B]">
        扫码或添加微信联系续费，续费后立即顺延服务时间，无需重新配置渠道。
      </div>
    </div>
  </Modal>
</template>

<style scoped>
.cgch-expiry-bar {
  position: sticky;
  top: 0;
  z-index: 19;
  display: flex;
  flex-wrap: wrap;
  gap: 8px 14px;
  align-items: center;
  justify-content: space-between;
  padding: 8px 16px;
  font-size: 12.5px;
  line-height: 1.45;
  border-bottom: 1px solid rgb(0 0 0 / 6%);
}

.cgch-expiry-bar.is-warn {
  color: #8a5200;
  background: rgb(255 246 229 / 96%);
}

.cgch-expiry-bar.is-danger {
  color: #b42318;
  background: rgb(255 240 240 / 96%);
}

.cgch-expiry-bar.is-today {
  font-weight: 500;
  color: #912018;
  background: rgb(254 228 226 / 98%);
  border-bottom-color: rgb(217 45 32 / 22%);
}

.cgch-expiry-bar__left {
  display: flex;
  gap: 7px;
  align-items: center;
  min-width: 0;
}

.cgch-expiry-bar__actions {
  display: flex;
  gap: 8px;
  align-items: center;
  margin-left: auto;
}

.cgch-expiry-bar__btn {
  display: inline-flex;
  gap: 5px;
  align-items: center;
  padding: 3px 10px;
  font-size: 12px;
  font-weight: 500;
  color: #fff;
  cursor: pointer;
  background: #0071e3;
  border: 0;
  border-radius: 6px;
  transition: opacity 0.15s ease;
}

.cgch-expiry-bar.is-danger .cgch-expiry-bar__btn,
.cgch-expiry-bar.is-today .cgch-expiry-bar__btn {
  background: #d92d20;
}

.cgch-expiry-bar__btn:hover {
  opacity: 0.9;
}

.cgch-expiry-bar__close {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 24px;
  height: 24px;
  color: currentcolor;
  cursor: pointer;
  background: transparent;
  border: 0;
  border-radius: 6px;
  opacity: 0.72;
  transition: background-color 0.15s ease, opacity 0.15s ease;
}

.cgch-expiry-bar__close:hover {
  background: rgb(0 0 0 / 6%);
  opacity: 1;
}
</style>
