<script lang="ts" setup>
import type { OutreachNode } from '#/api/channel/outreach';

import { computed, onMounted, reactive, ref } from 'vue';

import { useAccess } from '@vben/access';

import {
  Button,
  Input,
  InputNumber,
  message,
  Modal,
  Popconfirm,
  Select,
  Spin,
  Switch,
  Tag,
  Textarea,
} from 'ant-design-vue';

import {
  deleteOutreachNode,
  listOutreachNodes,
  saveOutreachNode,
  toggleOutreachNode,
} from '#/api/channel/outreach';

const { hasAccessByCodes } = useAccess();
const canManage = computed(() =>
  hasAccessByCodes(['channel:quick-reply:manage', 'channel:ai:config']),
);

const loading = ref(false);
const saving = ref(false);
const nodes = ref<OutreachNode[]>([]);
const modalOpen = ref(false);

const form = reactive<OutreachNode>({
  id: undefined,
  strategyCode: 'new_inquiry_no_reply',
  stepNo: 1,
  name: '',
  offsetHours: 24,
  purpose: '',
  templateContent: '',
  assetHint: '',
  channelScope: 'all',
  execMode: 'ai_assist',
  enabled: true,
  sort: 1,
});

const CHANNEL_OPTIONS = [
  { label: '全渠道（优先原沟通渠道）', value: 'all' },
  { label: '仅 WhatsApp', value: 'whatsapp' },
  { label: '仅邮件', value: 'mail' },
  { label: '仅社媒（FB/IG）', value: 'social' },
];

const MODE_OPTIONS = [
  { label: 'AI 起草 + 人工确认（推荐）', value: 'ai_assist' },
  { label: '人工发送（仅提醒）', value: 'manual' },
  { label: '全自动发送（满足风控与渠道窗口时）', value: 'auto' },
];

const VARS = [
  { code: '{customerName}', desc: '客户姓名' },
  { code: '{companyName}', desc: '客户公司' },
  { code: '{product}', desc: '询盘产品' },
  { code: '{country}', desc: '客户国家' },
];

function fmtOffset(hours: number) {
  if (!hours) return '立即';
  if (hours < 48) return `${hours} 小时`;
  const days = Math.round((hours / 24) * 10) / 10;
  return `第 ${days} 天（${hours}h）`;
}

function modeLabel(mode?: string) {
  if (mode === 'auto') return '全自动';
  if (mode === 'manual') return '人工提醒';
  return 'AI 起草 + 人工确认';
}

function channelLabel(scope?: string) {
  if (scope === 'whatsapp') return 'WhatsApp';
  if (scope === 'mail') return '邮件';
  if (scope === 'social') return 'FB / IG';
  return '全渠道';
}

async function loadNodes() {
  loading.value = true;
  try {
    nodes.value = (await listOutreachNodes('new_inquiry_no_reply')) || [];
  } catch (err: any) {
    message.error(err?.message || '加载智能触达节点失败');
  } finally {
    loading.value = false;
  }
}

function openCreate() {
  const nextStep =
    nodes.value.length > 0
      ? Math.max(...nodes.value.map((n) => n.stepNo || 0)) + 1
      : 1;
  Object.assign(form, {
    id: undefined,
    strategyCode: 'new_inquiry_no_reply',
    stepNo: nextStep,
    name: `第 ${nextStep} 轮跟进`,
    offsetHours: nextStep <= 1 ? 24 : nextStep * 24 * 3,
    purpose: '',
    templateContent: '',
    assetHint: '',
    channelScope: 'all',
    execMode: 'ai_assist',
    enabled: true,
    sort: nextStep,
  });
  modalOpen.value = true;
}

function openEdit(node: OutreachNode) {
  Object.assign(form, {
    id: node.id,
    strategyCode: node.strategyCode || 'new_inquiry_no_reply',
    stepNo: node.stepNo,
    name: node.name,
    offsetHours: node.offsetHours,
    purpose: node.purpose || '',
    templateContent: node.templateContent || '',
    assetHint: node.assetHint || '',
    channelScope: node.channelScope || 'all',
    execMode: node.execMode || 'ai_assist',
    enabled: node.enabled !== false,
    sort: node.sort ?? node.stepNo,
  });
  modalOpen.value = true;
}

function insertVar(code: string) {
  form.templateContent = `${form.templateContent || ''}${code}`;
}

async function handleSave() {
  if (!form.name?.trim()) {
    message.warning('请填写节点名称');
    return;
  }
  if (!form.templateContent?.trim()) {
    message.warning('请填写话术模板正文');
    return;
  }
  saving.value = true;
  try {
    await saveOutreachNode({ ...form });
    message.success('节点配置已保存（仅影响未发送节点，不改写历史发送记录）');
    modalOpen.value = false;
    await loadNodes();
  } catch (err: any) {
    message.error(err?.message || '保存失败');
  } finally {
    saving.value = false;
  }
}

async function handleToggle(node: OutreachNode, checked: boolean) {
  if (!node.id) return;
  try {
    await toggleOutreachNode(node.id, checked);
    node.enabled = checked;
    message.success(checked ? '已启用该触达节点' : '已停用该触达节点');
  } catch (err: any) {
    message.error(err?.message || '更新失败');
  }
}

async function handleDelete(node: OutreachNode) {
  if (!node.id) return;
  try {
    await deleteOutreachNode(node.id);
    message.success('节点已删除');
    await loadNodes();
  } catch (err: any) {
    message.error(err?.message || '删除失败');
  }
}

onMounted(loadNodes);
</script>

<template>
  <div class="space-y-4">
    <div
      class="flex flex-wrap items-center justify-between gap-3 rounded-xl border border-[#e5e7eb] bg-[#f8fafc] px-4 py-3"
    >
      <div>
        <div class="flex items-center gap-2 text-[14px] font-semibold text-[#0f172a]">
          <span>新询盘未回复 · 7 轮智能触达节奏</span>
          <Tag color="blue">累计计时</Tag>
          <Tag color="green">修改不改写历史记录</Tag>
        </div>
        <p class="mt-1 text-[12px] text-[#64748b]">
          从我方首次有效回复成功起累计计时（24h / 第 3 天 / 第 7 天 / 第 14 天 / 第 20 天 / 第 25 天 / 第 30 天）。
          到期超 24 小时未发自动标红；客户发来任意非自动回执消息立即停发；30 天仍未回复自动归入「CRM 智枢 → 客户唤醒」。
        </p>
      </div>
      <Button v-if="canManage" type="primary" @click="openCreate">+ 新增触达节点</Button>
    </div>

    <Spin :spinning="loading">
      <div class="space-y-3">
        <div
          v-for="node in nodes"
          :key="node.id || node.stepNo"
          class="rounded-xl border border-[#e5e7eb] bg-white p-4 transition-shadow hover:shadow-sm"
          :class="node.enabled === false ? 'opacity-60' : ''"
        >
          <div class="flex flex-wrap items-start justify-between gap-3">
            <div class="flex items-start gap-3">
              <div
                class="flex h-7 w-7 shrink-0 items-center justify-center rounded-full bg-[#eff6ff] text-[13px] font-semibold text-[#2563eb]"
              >
                {{ node.stepNo }}
              </div>
              <div class="space-y-1">
                <div class="flex flex-wrap items-center gap-2">
                  <span class="text-[14px] font-semibold text-[#0f172a]">
                    {{ node.name }}
                  </span>
                  <Tag color="geekblue">{{ fmtOffset(node.offsetHours) }}</Tag>
                  <Tag>{{ modeLabel(node.execMode) }}</Tag>
                  <Tag color="default">{{ channelLabel(node.channelScope) }}</Tag>
                </div>
                <div v-if="node.purpose" class="text-[12.5px] text-[#475569]">
                  <span class="font-medium text-[#334155]">触达目的：</span>{{ node.purpose }}
                </div>
              </div>
            </div>

            <div v-if="canManage" class="flex items-center gap-2">
              <Switch
                :checked="node.enabled !== false"
                size="small"
                checked-children="启"
                un-checked-children="停"
                @change="(v) => handleToggle(node, Boolean(v))"
              />
              <Button size="small" @click="openEdit(node)">编辑</Button>
              <Popconfirm
                title="确定删除该触达节点？（不影响历史已发送记录）"
                @confirm="handleDelete(node)"
              >
                <Button size="small" danger>删除</Button>
              </Popconfirm>
            </div>
          </div>

          <div
            class="mt-3 rounded-lg bg-[#f8fafc] px-3 py-2.5 text-[12.5px] leading-relaxed whitespace-pre-wrap text-[#1e293b]"
          >
            {{ node.templateContent }}
          </div>
          <div v-if="node.assetHint" class="mt-2 text-[12px] text-[#64748b]">
            建议配套物料：{{ node.assetHint }}
          </div>
        </div>
      </div>
    </Spin>

    <Modal
      v-model:open="modalOpen"
      :title="form.id ? `编辑第 ${form.stepNo} 轮触达节点` : '新增触达节点'"
      :confirm-loading="saving"
      width="640px"
      ok-text="保存配置"
      cancel-text="取消"
      @ok="handleSave"
    >
      <div class="space-y-3 pt-2">
        <div class="grid grid-cols-3 gap-3">
          <div>
            <label class="mb-1 block text-[12px] font-medium text-[#334155]">轮次序号</label>
            <InputNumber v-model:value="form.stepNo" :min="1" :max="20" class="w-full" />
          </div>
          <div class="col-span-2">
            <label class="mb-1 block text-[12px] font-medium text-[#334155]">节点名称</label>
            <Input v-model:value="form.name" placeholder="例如：24h 快速确认" />
          </div>
        </div>

        <div class="grid grid-cols-2 gap-3">
          <div>
            <label class="mb-1 block text-[12px] font-medium text-[#334155]">
              累计触发时间（小时）
            </label>
            <InputNumber v-model:value="form.offsetHours" :min="1" :max="2160" class="w-full" />
            <div class="mt-0.5 text-[11px] text-[#94a3b8]">
              {{ fmtOffset(form.offsetHours) }}
            </div>
          </div>
          <div>
            <label class="mb-1 block text-[12px] font-medium text-[#334155]">适用渠道</label>
            <Select v-model:value="form.channelScope" :options="CHANNEL_OPTIONS" class="w-full" />
          </div>
        </div>

        <div>
          <label class="mb-1 block text-[12px] font-medium text-[#334155]">执行方式</label>
          <Select v-model:value="form.execMode" :options="MODE_OPTIONS" class="w-full" />
        </div>

        <div>
          <label class="mb-1 block text-[12px] font-medium text-[#334155]">触达目的</label>
          <Input
            v-model:value="form.purpose"
            placeholder="例如：确认对方是否收到首轮报价/回复，并降低回复门槛"
          />
        </div>

        <div>
          <div class="mb-1 flex flex-wrap items-center justify-between gap-2">
            <label class="text-[12px] font-medium text-[#334155]">话术模板正文</label>
            <div class="flex flex-wrap items-center gap-1">
              <span class="text-[11px] text-[#94a3b8]">点击插入变量：</span>
              <button
                v-for="v in VARS"
                :key="v.code"
                type="button"
                class="rounded bg-[#eff6ff] px-1.5 py-0.5 text-[11px] text-[#2563eb] hover:bg-[#dbeafe]"
                @click="insertVar(v.code)"
              >
                {{ v.desc }}
              </button>
            </div>
          </div>
          <Textarea
            v-model:value="form.templateContent"
            :rows="5"
            placeholder="输入外贸跟进话术模板，支持 {customerName}、{companyName}、{product}、{country}（缺失变量会自动自然降级，不露出占位符）"
          />
        </div>

        <div>
          <label class="mb-1 block text-[12px] font-medium text-[#334155]">建议配套物料 / 附件提示</label>
          <Input
            v-model:value="form.assetHint"
            placeholder="例如：产品参数表 PDF、同市场客户案例图、工厂实拍短视频"
          />
        </div>
      </div>
    </Modal>
  </div>
</template>
