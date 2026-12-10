<script lang="ts" setup>
import type { ChannelWaApi } from '#/api/channel/whatsapp';

import { computed } from 'vue';

import { IconifyIcon } from '@vben/icons';

const props = defineProps<{ message: ChannelWaApi.Message }>();

const parsed = computed(() => {
  const raw = props.message.textBody?.trim() || '';
  const coordMatch = raw.match(/[（(]\s*(-?\d+(?:\.\d+)?)\s*,\s*(-?\d+(?:\.\d+)?)\s*[）)]/);
  const lat = coordMatch?.[1] || '';
  const lng = coordMatch?.[2] || '';
  const title = raw
    .replace(/^位置[:：]\s*/, '')
    .replace(/[（(]\s*-?\d+(?:\.\d+)?\s*,\s*-?\d+(?:\.\d+)?\s*[）)]/, '')
    .trim();
  const mapUrl = lat && lng ? `https://www.google.com/maps?q=${encodeURIComponent(`${lat},${lng}`)}` : '';
  return {
    title: title || '共享位置',
    coords: lat && lng ? `${lat}, ${lng}` : '',
    mapUrl,
  };
});
</script>

<template>
  <div class="w-[248px] max-w-full overflow-hidden rounded-xl border border-[#E5E5EA] bg-white text-[#1D1D1F] shadow-[0_1px_2px_rgba(0,0,0,0.04)]">
    <div class="flex items-start gap-2.5 p-3">
      <div class="flex size-9 shrink-0 items-center justify-center rounded-full bg-[#34C759]/12 text-[#248A3D]">
        <IconifyIcon icon="lucide:map-pin" class="size-4.5" />
      </div>
      <div class="min-w-0 flex-1">
        <div class="truncate text-[13px] font-semibold text-[#1D1D1F]">
          {{ parsed.title }}
        </div>
        <div v-if="parsed.coords" class="mt-0.5 text-[11px] text-[#636366] tabular-nums">
          {{ parsed.coords }}
        </div>
      </div>
    </div>
    <a
      v-if="parsed.mapUrl"
      :href="parsed.mapUrl"
      target="_blank"
      rel="noopener noreferrer"
      class="flex items-center justify-center gap-1 border-t border-[#E5E5EA] py-2 text-[12px] font-medium !text-[#0071E3] !no-underline transition-colors hover:bg-[#0071E3]/[0.06]"
    >
      <IconifyIcon icon="lucide:external-link" class="size-3.5" />
      在地图中查看
    </a>
  </div>
</template>
