<script lang="ts" setup>
import type { ChannelWaApi } from '#/api/channel/whatsapp';

import { computed, ref } from 'vue';

import { IconifyIcon } from '@vben/icons';

import { message } from 'ant-design-vue';

import { createCustomer } from '#/api/crm/customer';

interface ContactPhone {
  phone: string;
  waId?: string;
}

interface ContactCardItem {
  name: string;
  org?: string;
  email?: string;
  phones: ContactPhone[];
}

const props = defineProps<{
  message: ChannelWaApi.Message;
}>();

const emit = defineEmits<{
  (e: 'start-chat', payload: { digits: string; name: string }): void;
}>();

const contacts = computed<ContactCardItem[]>(() => {
  const raw = props.message.textBody?.trim();
  if (!raw) return [];
  try {
    const parsed = JSON.parse(raw);
    if (Array.isArray(parsed)) {
      return parsed.map((c: any) => ({
        name: String(c?.name || '联系人'),
        org: c?.org ? String(c.org) : undefined,
        email: c?.email ? String(c.email) : undefined,
        phones: Array.isArray(c?.phones)
          ? c.phones
              .map((p: any) => ({
                phone: String(p?.phone || ''),
                waId: p?.waId ? String(p.waId) : undefined,
              }))
              .filter((p: ContactPhone) => p.phone || p.waId)
          : [],
      }));
    }
  } catch {
    // 兼容历史纯文本 "[名片] xxx"
  }
  return [{ name: raw.replace(/^\[名片\]\s*/, '') || '联系人', phones: [] }];
});

function getDigits(p?: ContactPhone) {
  if (!p) return '';
  return (p.waId || p.phone || '').replaceAll(/\D/g, '');
}

async function copyPhone(text: string) {
  try {
    await navigator.clipboard.writeText(text);
    message.success('已复制号码');
  } catch {
    message.warning('复制失败，请手动选中复制');
  }
}

const savingIdx = ref<number | null>(null);
const savedSet = ref<Set<number>>(new Set());

async function saveToCrm(item: ContactCardItem, idx: number) {
  if (savingIdx.value !== null || savedSet.value.has(idx)) return;
  savingIdx.value = idx;
  try {
    const phone = item.phones[0]?.phone || (item.phones[0]?.waId ? `+${item.phones[0].waId}` : undefined);
    await createCustomer({
      name: item.name,
      companyName: item.org || undefined,
      whatsapp: phone,
      mobile: phone,
      email: item.email,
      remark: item.org ? `来自 WhatsApp 推荐名片（${item.org}）` : '来自 WhatsApp 推荐名片',
    } as any);
    savedSet.value = new Set([...savedSet.value, idx]);
    message.success(`已将「${item.name}」收录为客户`);
  } finally {
    savingIdx.value = null;
  }
}

function handleStartChat(item: ContactCardItem) {
  const digits = getDigits(item.phones[0]);
  if (!digits) {
    message.warning('这张名片没有包含有效号码');
    return;
  }
  emit('start-chat', { digits, name: item.name });
}
</script>

<template>
  <div class="flex flex-col gap-2">
    <div
      v-for="(item, idx) in contacts"
      :key="idx"
      class="w-[260px] max-w-full overflow-hidden rounded-xl border border-[#E5E5EA] bg-white text-[#1D1D1F] shadow-[0_1px_2px_rgba(0,0,0,0.04)]"
    >
      <div class="flex items-start gap-2.5 p-3">
        <div
          class="flex size-10 shrink-0 items-center justify-center rounded-full bg-[#0071E3]/10 text-[15px] font-semibold text-[#0071E3]"
        >
          {{ item.name.slice(0, 1).toUpperCase() }}
        </div>
        <div class="min-w-0 flex-1">
          <div class="flex items-center gap-1.5">
            <span class="truncate text-[14px] font-semibold text-[#1D1D1F]">
              {{ item.name }}
            </span>
            <span class="shrink-0 rounded bg-[#F2F2F7] px-1.5 py-0.5 text-[10px] font-medium text-[#636366]">
              名片
            </span>
          </div>
          <div v-if="item.org" class="mt-0.5 truncate text-[12px] text-[#636366]">
            {{ item.org }}
          </div>
          <div v-if="item.phones.length" class="mt-1.5 flex flex-col gap-1">
            <div
              v-for="(p, pIdx) in item.phones"
              :key="pIdx"
              class="flex items-center justify-between gap-1 text-[12px] text-[#1D1D1F] tabular-nums"
            >
              <span class="truncate">{{ p.phone || `+${p.waId}` }}</span>
              <button
                type="button"
                class="shrink-0 rounded p-0.5 text-[#636366] transition-colors hover:bg-black/[0.06] hover:text-[#1D1D1F]"
                title="复制号码"
                @click="copyPhone(p.phone || `+${p.waId}`)"
              >
                <IconifyIcon icon="lucide:copy" class="size-3.5" />
              </button>
            </div>
          </div>
          <div v-else class="mt-1 text-[12px] text-[#636366]">
            未附带电话号码
          </div>
          <div v-if="item.email" class="mt-1 truncate text-[12px] text-[#636366]">
            {{ item.email }}
          </div>
        </div>
      </div>

      <div class="grid grid-cols-2 divide-x divide-[#E5E5EA] border-t border-[#E5E5EA] text-[13px] font-medium">
        <button
          type="button"
          class="flex items-center justify-center gap-1 py-2 text-[#0071E3] transition-colors hover:bg-[#0071E3]/[0.06] disabled:cursor-not-allowed disabled:opacity-45"
          :disabled="!item.phones.length"
          @click="handleStartChat(item)"
        >
          <IconifyIcon icon="lucide:message-circle" class="size-3.5" />
          发消息
        </button>
        <button
          type="button"
          class="flex items-center justify-center gap-1 py-2 transition-colors hover:bg-black/[0.03] disabled:cursor-not-allowed disabled:opacity-60"
          :class="savedSet.has(idx) ? 'text-[#34C759]' : 'text-[#1D1D1F]'"
          :disabled="savingIdx === idx || savedSet.has(idx)"
          @click="saveToCrm(item, idx)"
        >
          <IconifyIcon
            :icon="savedSet.has(idx) ? 'lucide:check' : 'lucide:user-plus'"
            class="size-3.5"
          />
          {{ savedSet.has(idx) ? '已收录' : savingIdx === idx ? '收录中…' : '收录客户' }}
        </button>
      </div>
    </div>
  </div>
</template>
