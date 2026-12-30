<script lang="ts" setup>
/**
 * 步骤 2 · 角色人设（Apple Intelligence / macOS 系统设置卡片风格）：
 * 1. 数字员工身份名片（改名实时同步右侧模拟器）+ 5 枚带选中勾标的沟通性格卡片
 * 2. 角色定位与职责（行业快捷模板胶囊 + 字数进度条）
 * 3. 默认工作语言（iOS 分组设置行）
 */
import type { ChannelAiApi } from '#/api/channel/ai';

import { computed, onMounted, ref } from 'vue';
import { useRouter } from 'vue-router';

import { IconifyIcon } from '@vben/icons';

import { Input, message, Select, Textarea } from 'ant-design-vue';

import { getAiConfig, saveAiConfig } from '#/api/channel/ai';

import { sharedAgentName, useAgentSettings } from './use-settings';

const router = useRouter();

const LANGUAGES = [
  ['auto', '自动跟随买家语言（推荐）'],
  ['English', '英语 (English)'],
  ['中文', '简体中文'],
  ['Español', '西班牙语 (Español)'],
  ['Français', '法语 (Français)'],
  ['Deutsch', '德语 (Deutsch)'],
  ['Português', '葡萄牙语 (Português)'],
  ['Italiano', '意大利语 (Italiano)'],
  ['日本語', '日语 (日本語)'],
  ['한국어', '韩语 (한국어)'],
  ['Русский', '俄语 (Русский)'],
  ['العربية', '阿拉伯语 (العربية)'],
].map(([value, label]) => ({ value, label }));

const { settings, load } = useAgentSettings();
const cfg = ref<ChannelAiApi.Config>({});
const editingName = ref(false);
const nameDraft = ref('');
const saving = ref(false);

const name = computed(() => cfg.value.agentName || 'Sales Assistant');
const dutyLen = computed(() => (cfg.value.extraInstructions || '').length);

async function persist(patch: Partial<ChannelAiApi.Config>, tip = '已保存') {
  saving.value = true;
  try {
    const latest = await getAiConfig().catch(() => cfg.value);
    const next = { ...latest, ...patch, llmApiKey: '' };
    Object.assign(cfg.value, next);
    if (patch.agentName) sharedAgentName.value = patch.agentName;
    await saveAiConfig(next);
    if (tip) message.success(tip);
  } finally {
    saving.value = false;
  }
}

function startName() {
  nameDraft.value = cfg.value.agentName || name.value;
  editingName.value = true;
}

async function saveName() {
  editingName.value = false;
  const v = nameDraft.value.trim();
  if (v && v !== cfg.value.agentName) await persist({ agentName: v });
}

let timer: any;
function onDuty(v: string) {
  cfg.value.extraInstructions = v;
  clearTimeout(timer);
  timer = setTimeout(() => persist({ extraInstructions: v }, ''), 700);
}

onMounted(async () => {
  cfg.value = await getAiConfig();
  if (cfg.value.agentName) sharedAgentName.value = cfg.value.agentName;
  load().catch(() => {});
});
</script>

<template>
  <div class="ps">
    <header class="ps__head">
      <div>
        <h2 class="ps__title">角色人设</h2>
        <p class="ps__sub">
          定义数字员工对外接待时的自称身份、沟通语气与推进目标，修改后自动保存生效
        </p>
      </div>
      <span class="ps__autosave">
        <span class="ps__autosave-dot" :class="{ 'is-saving': saving }"></span>
        <span>{{ saving ? '正在保存…' : '自动保存已开启' }}</span>
      </span>
    </header>

    <!-- 卡片 1：身份名片 + 沟通性格 -->
    <section class="ps-card">
      <div class="ps-hero">
        <div class="ps-avatar">
          <IconifyIcon icon="lucide:sparkles" class="size-6" />
        </div>
        <div class="min-w-0 flex-1">
          <div class="flex flex-wrap items-center gap-2">
            <template v-if="editingName">
              <Input
                v-model:value="nameDraft"
                size="small"
                class="w-52"
                :maxlength="64"
                autofocus
                @press-enter="saveName"
                @keydown.esc="editingName = false"
              />
              <button
                type="button"
                class="ps-save-pill"
                @mousedown.prevent="saveName"
              >
                保存
              </button>
              <button
                type="button"
                class="ps-edit-btn"
                @mousedown.prevent="editingName = false"
              >
                取消
              </button>
            </template>
            <template v-else>
              <span class="ps-name">{{ name }}</span>
              <button
                type="button"
                class="ps-edit-btn"
                title="修改对外自称"
                @click="startName"
              >
                <IconifyIcon icon="lucide:pencil" class="size-3" />
                <span>修改自称</span>
              </button>
            </template>
          </div>
          <div class="ps-industry">
            <span>所属行业：</span>
            <span
              v-if="settings?.company?.industry"
              class="font-medium text-[#1D1D1F]"
            >
              {{ settings.company.industry }}
            </span>
            <button
              v-else
              type="button"
              class="ps-link"
              @click="router.replace({ query: { tab: 'knowledge' } })"
            >
              未填写 · 前往「知识库」补充企业信息 ›
            </button>
          </div>
        </div>
      </div>
    </section>

    <!-- 卡片 2：企业补充要求（选填） -->
    <section class="ps-card">
      <div class="flex flex-wrap items-center justify-between gap-2">
        <div>
          <div class="ps-card__title">企业补充要求（选填）</div>
          <div class="ps-card__desc">
            默认已加载「外贸工厂业务员」标准真人化销售策略；此处仅需填写贵司特殊业务规矩
          </div>
        </div>
        <span class="ps-count">{{ dutyLen }} / 500</span>
      </div>

      <Textarea
        :value="cfg.extraInstructions"
        :rows="4"
        :maxlength="500"
        class="ps-textarea mt-3"
        placeholder="选填：例如「报价默认使用 USD FOB 深圳；定制 Logo 起订量 500 件」"
        @update:value="onDuty"
      />
    </section>

    <!-- 卡片 3：默认工作语言 -->
    <section class="ps-card ps-card--row">
      <div class="flex min-w-0 flex-1 items-center gap-3.5">
        <span class="ps-lang-icon">
          <IconifyIcon icon="lucide:languages" class="size-5" />
        </span>
        <div class="min-w-0">
          <div class="ps-card__title">默认回复语言</div>
          <div class="ps-card__desc">
            {{ name }} 支持自动识别并按买家消息语言回复；仅当无法判断语种时使用此语言。
          </div>
        </div>
      </div>
      <Select
        :value="cfg.defaultLanguage || 'auto'"
        class="w-48 shrink-0"
        :options="LANGUAGES"
        @change="(v: any) => persist({ defaultLanguage: String(v) })"
      />
    </section>
  </div>
</template>

<style scoped>
.ps {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.ps__head {
  display: flex;
  flex-wrap: wrap;
  gap: 12px;
  align-items: flex-end;
  justify-content: space-between;
  padding: 2px 2px 4px;
}

.ps__title {
  margin: 0;
  font-size: 22px;
  font-weight: 700;
  color: #1d1d1f;
  letter-spacing: -0.015em;
}

.ps__sub {
  margin: 4px 0 0;
  font-size: 13px;
  color: #6e6e73;
}

.ps__autosave {
  display: inline-flex;
  gap: 6px;
  align-items: center;
  padding: 5px 12px;
  font-size: 12px;
  font-weight: 500;
  color: #6e6e73;
  background: rgb(255 255 255 / 78%);
  border-radius: 999px;
  box-shadow: var(--ap-shadow-rest);
}

.ps__autosave-dot {
  width: 6px;
  height: 6px;
  background: #34c759;
  border-radius: 50%;
}

.ps__autosave-dot.is-saving {
  background: #ff9500;
}

.ps-card {
  padding: 20px 22px;
  background: #fff;
  border-radius: 18px;
  box-shadow: var(--ap-shadow-rest);
}

.ps-card--row {
  display: flex;
  flex-wrap: wrap;
  gap: 16px;
  align-items: center;
  justify-content: space-between;
}

.ps-hero {
  display: flex;
  gap: 14px;
  align-items: center;
}

.ps-avatar {
  display: grid;
  flex: none;
  place-items: center;
  width: 52px;
  height: 52px;
  color: #fff;
  background: linear-gradient(135deg, #af52de 0%, #5856d6 50%, #007aff 100%);
  border-radius: 15px;
  box-shadow: 0 6px 16px rgb(88 86 214 / 26%);
}

.ps-name {
  font-size: 18px;
  font-weight: 700;
  color: #1d1d1f;
}

.ps-save-pill {
  height: 26px;
  padding: 0 11px;
  font-size: 12px;
  font-weight: 600;
  color: #fff;
  cursor: pointer;
  background: #007aff;
  border: 0;
  border-radius: 999px;
}

.ps-edit-btn {
  display: inline-flex;
  gap: 4px;
  align-items: center;
  height: 26px;
  padding: 0 10px;
  font-size: 12px;
  font-weight: 500;
  color: #3a3a3c;
  cursor: pointer;
  background: #f2f3f7;
  border: 0;
  border-radius: 999px;
  transition:
    background-color var(--ap-dur-fast),
    color var(--ap-dur-fast);
}

.ps-edit-btn:hover {
  color: #007aff;
  background: #e8f2ff;
}

.ps-industry {
  margin-top: 5px;
  font-size: 12.5px;
  color: #6e6e73;
}

.ps-link {
  padding: 0;
  font-size: 12.5px;
  font-weight: 500;
  color: #007aff;
  cursor: pointer;
  background: transparent;
  border: 0;
}

.ps-link:hover {
  text-decoration: underline;
}

.ps-divider {
  height: 0.5px;
  margin: 18px 0 14px;
  background: var(--ap-separator);
}

.ps-section-label {
  margin-bottom: 10px;
  font-size: 12.5px;
  font-weight: 600;
  color: #6e6e73;
}

.ps-tones {
  display: grid;
  grid-template-columns: repeat(5, minmax(0, 1fr));
  gap: 9px;
}

.ps-tone {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 12px;
  text-align: left;
  cursor: pointer;
  background: #f7f8fb;
  border: 1.5px solid transparent;
  border-radius: 14px;
  transition:
    background-color var(--ap-dur-fast),
    border-color var(--ap-dur-fast),
    transform var(--ap-dur-fast) var(--ap-ease),
    box-shadow var(--ap-dur-fast);
}

.ps-tone:hover:not(.is-active) {
  background: #eff1f6;
  transform: translateY(-1px);
}

.ps-tone:active {
  transform: scale(0.98);
}

.ps-tone.is-active {
  background: rgb(0 122 255 / 5.5%);
  border-color: #007aff;
  box-shadow: 0 4px 12px rgb(0 122 255 / 10%);
}

.ps-tone__top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 4px;
}

.ps-tone__badge {
  display: grid;
  place-items: center;
  width: 26px;
  height: 26px;
  color: #6e6e73;
  background: #fff;
  border-radius: 8px;
  box-shadow: 0 1px 2px rgb(0 0 0 / 6%);
}

.ps-tone.is-active .ps-tone__badge {
  color: #fff;
  background: #007aff;
}

.ps-tone__check {
  display: grid;
  place-items: center;
  width: 16px;
  height: 16px;
  color: #fff;
  background: #007aff;
  border-radius: 50%;
}

.ps-tone__name {
  font-size: 13px;
  font-weight: 600;
  color: #1d1d1f;
}

.ps-tone.is-active .ps-tone__name {
  color: #007aff;
}

.ps-tone__desc {
  font-size: 11.5px;
  line-height: 1.4;
  color: #86868b;
}

.ps-card__title {
  font-size: 15px;
  font-weight: 700;
  color: #1d1d1f;
}

.ps-card__desc {
  margin-top: 3px;
  font-size: 12.5px;
  line-height: 1.55;
  color: #6e6e73;
}

.ps-count {
  padding: 2px 9px;
  font-size: 11.5px;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
  color: #6e6e73;
  background: #f2f3f7;
  border-radius: 999px;
}

.ps-tpls {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  align-items: center;
  margin: 12px 0 10px;
}

.ps-tpls__label {
  display: inline-flex;
  gap: 4px;
  align-items: center;
  font-size: 12px;
  font-weight: 500;
  color: #6e6e73;
}

.ps-tpl {
  padding: 4.5px 11px;
  font-size: 12px;
  font-weight: 500;
  color: #3a3a3c;
  cursor: pointer;
  background: #f4f5f9;
  border: 0;
  border-radius: 999px;
  transition:
    background-color var(--ap-dur-fast),
    color var(--ap-dur-fast);
}

.ps-tpl:hover {
  color: #007aff;
  background: #e8f2ff;
}

.ps-textarea {
  padding: 12px 14px !important;
  font-size: 13.5px !important;
  line-height: 1.65 !important;
  background: #f7f8fb !important;
  border-radius: 14px !important;
}

.ps-textarea:focus {
  background: #fff !important;
}

.ps-lang-icon {
  display: grid;
  flex: none;
  place-items: center;
  width: 42px;
  height: 42px;
  color: #5856d6;
  background: #ededfc;
  border-radius: 12px;
}

@media (width <= 960px) {
  .ps-tones {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
</style>
