<script lang="ts" setup>
import type { ChannelWaApi } from '#/api/channel/whatsapp';

import { computed, nextTick, onBeforeUnmount, ref, watch } from 'vue';

import { useIntersectionObserver } from '@vueuse/core';

import { getWaMedia } from '#/api/channel/whatsapp';

const props = defineProps<{ message: ChannelWaApi.Message }>();

const preview = ref<HTMLElement>();
const lottieBox = ref<HTMLElement>();
const fetchedUrl = ref<string>();
const fetchedMime = ref<string>();
const failedUrl = ref<string>();
const loading = ref(false);
const downloadFailed = ref(false);
const errorText = ref('');

let lottieInstance: { destroy: () => void } | null = null;
let renderSeq = 0;

const url = computed(() => fetchedUrl.value || props.message.fileUrl);
const mime = computed(() => (fetchedMime.value || props.message.mimeType || '').toLowerCase());
const canDownload = computed(
  () => !!props.message.mediaId || props.message.type === 'lottieStickerMessage',
);
const isLottie = computed(() => {
  if (mime.value.includes('json') || mime.value.includes('lottie')) return true;
  if (url.value && /\.json(?:[?#].*)?$/i.test(url.value)) return true;
  return false;
});
const failed = computed(() =>
  url.value ? url.value === failedUrl.value : downloadFailed.value,
);

function destroyLottie() {
  if (lottieInstance) {
    lottieInstance.destroy();
    lottieInstance = null;
  }
}

function extractErrorText(error: any) {
  return (
    error?.response?.data?.msg ||
    error?.data?.msg ||
    error?.msg ||
    error?.message ||
    '获取表情失败'
  );
}

async function mountLottie(targetUrl: string) {
  const seq = ++renderSeq;
  destroyLottie();
  await nextTick();
  if (!lottieBox.value || seq !== renderSeq) return;
  try {
    const resp = await fetch(targetUrl);
    if (!resp.ok) throw new Error(`HTTP ${resp.status}`);
    const animationData = await resp.json();
    if (!lottieBox.value || seq !== renderSeq) return;
    const mod = await import('lottie-web/build/player/lottie_light');
    const lottie = (mod as any).default ?? mod;
    if (!lottieBox.value || seq !== renderSeq) return;
    lottieInstance = lottie.loadAnimation({
      container: lottieBox.value,
      renderer: 'svg',
      loop: true,
      autoplay: true,
      animationData,
    });
  } catch {
    if (seq !== renderSeq) return;
    failedUrl.value = targetUrl;
    errorText.value = '动态表情渲染失败，可点重试';
  }
}

watch(
  [url, isLottie, failed],
  ([curUrl, lottieFlag, isFailed]) => {
    if (curUrl && lottieFlag && !isFailed) {
      void mountLottie(curUrl);
    } else {
      destroyLottie();
    }
  },
  { immediate: true },
);

async function loadSticker(force = false) {
  if (loading.value) return;
  failedUrl.value = undefined;
  downloadFailed.value = false;
  errorText.value = '';
  if (!force && url.value) return;
  if (!canDownload.value) return;

  loading.value = true;
  try {
    const media = await getWaMedia(props.message.id, {
      force,
      showErrorMessage: false,
    });
    fetchedUrl.value = media.fileUrl;
    fetchedMime.value = media.mimeType;
    downloadFailed.value = !media.fileUrl;
  } catch (error: any) {
    downloadFailed.value = true;
    errorText.value = extractErrorText(error);
  } finally {
    loading.value = false;
  }
}

function onImageError() {
  failedUrl.value = url.value;
  errorText.value = '表情地址已失效，可点重试';
}

const { stop } = useIntersectionObserver(preview, ([entry]) => {
  if (!entry?.isIntersecting) return;
  stop();
  if (!url.value && canDownload.value) void loadSticker(false);
});

onBeforeUnmount(() => {
  renderSeq++;
  destroyLottie();
});
</script>

<template>
  <div
    ref="preview"
    class="mb-1 flex size-[136px] max-w-full items-center justify-center overflow-hidden rounded-lg"
    :class="!url || failed ? 'bg-black/5' : ''"
  >
    <div
      v-if="url && isLottie && !failed"
      ref="lottieBox"
      class="size-full"
      aria-label="WhatsApp 动态表情"
    />
    <img
      v-else-if="url && !failed"
      :src="url"
      :alt="message.fileName || 'WhatsApp 表情'"
      class="block size-full object-contain"
      loading="lazy"
      @error="onImageError"
    />
    <div
      v-else
      class="flex flex-col items-center gap-1 px-2 text-center text-xs text-[#636366]"
    >
      <span role="status">{{
        failed ? '表情加载失败' : canDownload ? '正在加载表情…' : '表情暂不可用'
      }}</span>
      <span v-if="failed && errorText" class="max-w-full break-words text-[11px] opacity-80">
        {{ errorText }}
      </span>
      <button
        v-if="failed"
        type="button"
        class="rounded px-2 py-0.5 text-[11px] font-medium text-[#0071E3] underline"
        @click="loadSticker(true)"
      >
        重试
      </button>
    </div>
  </div>
</template>
