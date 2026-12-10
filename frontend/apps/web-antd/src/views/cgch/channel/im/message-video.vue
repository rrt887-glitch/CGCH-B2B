<script lang="ts" setup>
import type { ChannelWaApi } from '#/api/channel/whatsapp';

import { computed, ref } from 'vue';

import { IconifyIcon } from '@vben/icons';

import { getWaMedia } from '#/api/channel/whatsapp';

const props = defineProps<{ message: ChannelWaApi.Message }>();

const fetchedUrl = ref<string>();
const failedUrl = ref<string>();
const loading = ref(false);
const downloadFailed = ref(false);
const errorText = ref('');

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
    '视频加载失败'
  );
}

async function loadVideo(force = false) {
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
    downloadFailed.value = !media.fileUrl;
  } catch (error: any) {
    downloadFailed.value = true;
    errorText.value = extractErrorText(error);
  } finally {
    loading.value = false;
  }
}

function onVideoError() {
  failedUrl.value = url.value;
  errorText.value = '视频地址已失效，可点重试';
}
</script>

<template>
  <div class="mb-1 overflow-hidden rounded-lg">
    <video
      v-if="url && !failed"
      :src="url"
      controls
      playsinline
      preload="metadata"
      class="block max-h-64 w-64 max-w-full rounded-lg bg-black"
      @error="onVideoError"
    />
    <button
      v-else
      type="button"
      class="flex aspect-video w-60 max-w-full flex-col items-center justify-center gap-1.5 rounded-lg bg-[#1D1D1F]/85 px-3 text-center text-white transition-opacity hover:opacity-95 disabled:cursor-wait"
      :disabled="loading || !canDownload"
      @click="loadVideo(failed)"
    >
      <span class="flex size-10 items-center justify-center rounded-full bg-white/20">
        <IconifyIcon
          :icon="loading ? 'lucide:loader-2' : 'lucide:play'"
          class="size-5"
          :class="loading ? 'animate-spin' : ''"
        />
      </span>
      <span class="text-xs font-medium">
        {{
          loading
            ? '正在加载视频…'
            : failed
              ? '视频加载失败，点此重试'
              : canDownload
                ? '点击加载并播放视频'
                : '视频暂不可用'
        }}
      </span>
      <span v-if="failed && errorText" class="max-w-full break-words text-[11px] text-white/75">
        {{ errorText }}
      </span>
    </button>
  </div>
</template>
