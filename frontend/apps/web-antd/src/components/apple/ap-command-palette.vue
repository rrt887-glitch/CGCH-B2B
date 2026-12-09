<script lang="ts" setup>
/**
 * Spotlight 风格全局快捷跳转（⌘K / Ctrl+K）
 * 支持拼音/关键词模糊搜索模块、子页与常用操作，键盘上下键选择、回车跳转。
 */
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue';
import { useRouter } from 'vue-router';

import { IconifyIcon } from '@vben/icons';
import { useAccessStore } from '@vben/stores';

import { searchCommands, type CommandItem } from './command-items';

const open = defineModel<boolean>('open', { default: false });

const router = useRouter();
const accessStore = useAccessStore();
const inputRef = ref<HTMLInputElement>();
const listRef = ref<HTMLElement>();
const query = ref('');
const selected = ref(0);

const isPlatform = computed(() =>
  (accessStore.accessCodes ?? []).includes('system:tenant:query'),
);

const filtered = computed(() =>
  searchCommands(query.value).filter(
    (c) => !c.platformOnly || isPlatform.value,
  ),
);

watch(filtered, () => {
  selected.value = 0;
  // 换关键词后结果变了，列表回到顶部，选中项才不会“藏在下面”
  if (listRef.value) listRef.value.scrollTop = 0;
});

/**
 * 上下键在长列表里移动时把选中项滚进视野。
 * 否则在空搜索框按 ↑ 会绕到最后一项（个人中心），但列表还停在顶部，用户看不到选了什么。
 */
watch(selected, async () => {
  await nextTick();
  const el = listRef.value?.querySelector<HTMLElement>(
    `[data-cmd-index="${selected.value}"]`,
  );
  el?.scrollIntoView({ block: 'nearest' });
});

watch(open, async (v) => {
  if (v) {
    query.value = '';
    selected.value = 0;
    await nextTick();
    inputRef.value?.focus();
  }
});

function run(item: CommandItem) {
  open.value = false;
  router.push({ path: item.path, query: item.query });
}

/** 方向键改完 selected 后，把 DOM 焦点也挪过去，避免“高亮在一个、焦点在另一个” */
function focusSelected() {
  listRef.value
    ?.querySelector<HTMLElement>(`[data-cmd-index="${selected.value}"]`)
    ?.focus();
}

function onKeydown(e: KeyboardEvent) {
  if ((e.metaKey || e.ctrlKey) && e.key.toLowerCase() === 'k') {
    e.preventDefault();
    open.value = !open.value;
    return;
  }
  if (!open.value) return;
  if (e.key === 'Escape') {
    e.preventDefault();
    open.value = false;
  } else if (e.key === 'ArrowDown') {
    e.preventDefault();
    selected.value = (selected.value + 1) % Math.max(1, filtered.value.length);
    focusSelected();
  } else if (e.key === 'ArrowUp') {
    e.preventDefault();
    selected.value =
      (selected.value - 1 + Math.max(1, filtered.value.length)) %
      Math.max(1, filtered.value.length);
    focusSelected();
  } else if (e.key === 'Enter' && filtered.value[selected.value]) {
    e.preventDefault();
    run(filtered.value[selected.value]!);
  }
}

onMounted(() => window.addEventListener('keydown', onKeydown));
onBeforeUnmount(() => window.removeEventListener('keydown', onKeydown));
</script>

<template>
  <Teleport to="body">
    <Transition name="ap-cmd">
      <div v-if="open" class="ap-cmd-mask" @click.self="open = false">
        <div class="ap-cmd" role="dialog" aria-label="快捷跳转">
          <div class="ap-cmd__bar">
            <IconifyIcon icon="lucide:search" class="ap-cmd__search-icon" />
            <input
              ref="inputRef"
              v-model="query"
              class="ap-cmd__input"
              placeholder="搜索页面、功能或设置…"
              autocomplete="off"
            />
            <kbd class="ap-cmd__kbd">ESC</kbd>
          </div>
          <div ref="listRef" class="ap-cmd__list">
            <div v-if="!filtered.length" class="ap-cmd__empty">
              没有找到匹配的页面
            </div>
            <button
              v-for="(item, idx) in filtered"
              :key="`${item.path}-${item.label}`"
              type="button"
              class="ap-cmd__item"
              :data-cmd-index="idx"
              :class="{ 'is-selected': idx === selected }"
              @focus="selected = idx"
              @mouseenter="selected = idx"
              @click="run(item)"
            >
              <span class="ap-cmd__icon">
                <IconifyIcon :icon="item.icon" class="size-4" />
              </span>
              <span class="ap-cmd__label">{{ item.label }}</span>
              <span class="ap-cmd__group">{{ item.group }}</span>
            </button>
          </div>
          <div class="ap-cmd__foot">
            <span><kbd>↑</kbd><kbd>↓</kbd> 选择</span>
            <span><kbd>↵</kbd> 打开</span>
            <span><kbd>⌘K</kbd> 随时唤起</span>
          </div>
        </div>
      </div>
    </Transition>
  </Teleport>
</template>

<style scoped>
.ap-cmd-mask {
  position: fixed;
  inset: 0;
  z-index: 1200;
  display: flex;
  align-items: flex-start;
  justify-content: center;
  padding-top: 13vh;
  background: rgb(0 0 0 / 24%);
  backdrop-filter: blur(8px);
}

.ap-cmd {
  display: flex;
  flex-direction: column;
  width: min(560px, calc(100vw - 32px));
  max-height: 66vh;
  overflow: hidden;
  background: var(--ap-glass-strong);
  border-radius: var(--ap-radius-xl);
  box-shadow: var(--ap-shadow-pop);
  backdrop-filter: var(--ap-blur);
}

.ap-cmd__bar {
  display: flex;
  gap: 10px;
  align-items: center;
  padding: 14px 18px;
  border-bottom: 0.5px solid var(--ap-separator);
}

.ap-cmd__search-icon {
  flex: none;
  width: 18px;
  height: 18px;
  color: var(--ap-label-3);
}

.ap-cmd__input {
  flex: 1;
  min-width: 0;
  font-size: 16px;
  color: var(--ap-label);
  background: transparent;
  border: 0;
  outline: none;
}

.ap-cmd__input::placeholder {
  color: var(--ap-label-4);
}

.ap-cmd__kbd {
  padding: 2px 6px;
  font-family: var(--ap-font-mono);
  font-size: 11px;
  color: var(--ap-label-3);
  background: var(--ap-fill-4);
  border-radius: 5px;
}

.ap-cmd__list {
  flex: 1;
  padding: 8px;
  overflow: auto;
}

.ap-cmd__empty {
  padding: 36px 0;
  font-size: var(--ap-text-subhead);
  color: var(--ap-label-3);
  text-align: center;
}

.ap-cmd__item {
  display: flex;
  gap: 10px;
  align-items: center;
  width: 100%;
  padding: 9px 12px;
  font-size: var(--ap-text-callout);
  color: var(--ap-label);
  text-align: left;
  cursor: pointer;
  background: transparent;
  border: 0;
  border-radius: 10px;
  transition: background-color 120ms linear;
}

.ap-cmd__item.is-selected {
  color: #fff;
  background: var(--ap-accent);
}

.ap-cmd__icon {
  display: grid;
  flex: none;
  place-items: center;
  width: 26px;
  height: 26px;
  color: var(--ap-accent);
  background: var(--ap-accent-soft);
  border-radius: 7px;
}

.ap-cmd__item.is-selected .ap-cmd__icon {
  color: #fff;
  background: rgb(255 255 255 / 20%);
}

.ap-cmd__label {
  flex: 1;
  font-weight: 500;
}

.ap-cmd__group {
  font-size: var(--ap-text-footnote);
  color: var(--ap-label-3);
}

.ap-cmd__item.is-selected .ap-cmd__group {
  color: rgb(255 255 255 / 78%);
}

.ap-cmd__foot {
  display: flex;
  gap: 16px;
  padding: 9px 18px;
  font-size: 11px;
  color: var(--ap-label-3);
  border-top: 0.5px solid var(--ap-separator);
}

.ap-cmd__foot kbd {
  padding: 1px 5px;
  margin-right: 4px;
  font-family: var(--ap-font-mono);
  background: var(--ap-fill-4);
  border-radius: 4px;
}

.ap-cmd-enter-active,
.ap-cmd-leave-active {
  transition: opacity 200ms var(--ap-ease);
}

.ap-cmd-enter-active .ap-cmd,
.ap-cmd-leave-active .ap-cmd {
  transition:
    transform 360ms var(--ap-spring),
    opacity 200ms var(--ap-ease);
}

.ap-cmd-enter-from,
.ap-cmd-leave-to {
  opacity: 0;
}

.ap-cmd-enter-from .ap-cmd,
.ap-cmd-leave-to .ap-cmd {
  opacity: 0;
  transform: scale(0.95) translateY(-10px);
}
</style>
