<script lang="ts" setup>
import type { ChannelWaApi } from '#/api/channel/whatsapp';

import { computed, ref } from 'vue';

import { useIntersectionObserver } from '@vueuse/core';

import { getWaMedia } from '#/api/channel/whatsapp';

const props = defineProps<{ message: ChannelWaApi.Message }>();

const preview = ref<HTMLElement>();
const fetchedUrl = ref<string>();
const failedUrl = ref<string>();
const loading = ref(false);
const downloadFailed = ref(false);
const errorText = ref('');
// 后端重新下载后的地址优先：历史消息里可能存着一个已失效的地址
const url = computed(() => fetchedUrl.value || props.message.fileUrl);
const canDownload = computed(() => !!props.message.mediaId);
const failed = computed(() =>
  url.value ? url.value === failedUrl.value : downloadFailed.value,
);

function extractErrorText(error: any) {
  return (
    error?.response?.data?.msg ||
    error?.data?.msg ||
    error?.msg ||
    error?.message ||
    '获取图片失败'
  );
}

async function loadImage() {
  if (loading.value) return;
  failedUrl.value = undefined;
  downloadFailed.value = false;
  if (url.value || !canDownload.value) return;

  loading.value = true;
  try {
    const media = await getWaMedia(props.message.id, {
      showErrorMessage: false,
    });
    fetchedUrl.value = media.fileUrl;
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
  errorText.value = '图片地址已失效，可点重试重新获取';
}

/** 重试：已存地址失效时强制后端重新下载，而不是拿同一条死链再试一次 */
async function retry() {
  if (loading.value) return;
  failedUrl.value = undefined;
  downloadFailed.value = false;
  errorText.value = '';
  if (!canDownload.value) {
    void loadImage();
    return;
  }
  loading.value = true;
  try {
    const media = await getWaMedia(props.message.id, {
      force: true,
      showErrorMessage: false,
    });
    fetchedUrl.value = media.fileUrl;
    downloadFailed.value = !media.fileUrl;
  } catch (error: any) {
    downloadFailed.value = true;
    errorText.value = extractErrorText(error);
  } finally {
    loading.value = false;
  }
}

// 只下载滚入可见区域的图片。每条消息首次进入时尝试一次，失败后由用户重试。
const { stop } = useIntersectionObserver(preview, ([entry]) => {
  if (!entry?.isIntersecting) return;
  stop();
  if (!url.value && canDownload.value) void loadImage();
});
</script>

<template>
  <div
    ref="preview"
    class="mb-1 flex aspect-[4/3] w-60 max-w-full items-center justify-center overflow-hidden rounded-lg bg-black/5"
  >
    <a
      v-if="url && !failed"
      :href="url"
      target="_blank"
      rel="noopener"
      class="block size-full"
    >
      <img
        :src="url"
        :alt="message.fileName || 'WhatsApp 图片'"
        class="block size-full object-contain"
        loading="lazy"
        @error="onImageError"
      />
    </a>
    <div
      v-else
      class="flex flex-col items-center gap-1 px-2 text-center text-xs"
    >
      <span role="status">{{
        failed ? '图片加载失败' : canDownload ? '正在加载图片…' : '图片暂不可用'
      }}</span>
      <span v-if="failed && errorText" class="text-[10px] text-[#86868B]">
        {{ errorText }}
      </span>
      <button
        v-if="failed"
        type="button"
        class="cursor-pointer border-0 bg-transparent font-medium text-inherit underline"
        @click="retry"
      >
        重试
      </button>
    </div>
  </div>
</template>
