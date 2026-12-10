<script lang="ts" setup>
import type { ChannelWaApi } from '#/api/channel/whatsapp';

import { computed, ref } from 'vue';

import { IconifyIcon } from '@vben/icons';
import { useIntersectionObserver } from '@vueuse/core';

import { getWaMedia } from '#/api/channel/whatsapp';

const props = defineProps<{ message: ChannelWaApi.Message }>();

const root = ref<HTMLElement>();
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
    '语音加载失败'
  );
}

async function loadAudio(force = false) {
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

function onAudioError() {
  failedUrl.value = url.value;
  errorText.value = '语音地址已失效，可点重试';
}

const { stop } = useIntersectionObserver(root, ([entry]) => {
  if (!entry?.isIntersecting) return;
  stop();
  if (!url.value && canDownload.value) void loadAudio(false);
});
</script>

<template>
  <div ref="root" class="mb-1 flex flex-col gap-1">
    <audio
      v-if="url && !failed"
      :src="url"
      controls
      preload="metadata"
      class="h-9 w-[248px] max-w-full"
      @error="onAudioError"
    />
    <div
      v-else
      class="flex w-[220px] max-w-full items-center justify-between gap-2 rounded-xl px-3 py-2 text-xs"
      :class="
        message.direction === 2
          ? 'bg-white/18 text-white'
          : 'bg-[#F5F5F7] text-[#1D1D1F]'
      "
    >
      <div class="flex min-w-0 items-center gap-2">
        <IconifyIcon icon="lucide:mic" class="size-4 shrink-0 opacity-80" />
        <span class="truncate">
          {{ failed ? (errorText || '语音加载失败') : loading ? '正在加载语音…' : '语音消息' }}
        </span>
      </div>
      <button
        v-if="failed || (!url && canDownload && !loading)"
        type="button"
        class="shrink-0 font-semibold underline"
        :class="message.direction === 2 ? 'text-white' : 'text-[#0071E3]'"
        @click="loadAudio(failed)"
      >
        {{ failed ? '重试' : '播放' }}
      </button>
    </div>
  </div>
</template>
