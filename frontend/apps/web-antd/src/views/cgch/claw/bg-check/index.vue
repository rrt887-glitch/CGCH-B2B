<script lang="ts" setup>
/**
 * 深度背调（方案 A · Apple Spotlight 万能线索条 + 极简历史轨 + 全宽决策报告）：
 * 1. 顶部万能线索栏：粘贴任意 1 条或多条线索（电话/WhatsApp、邮箱、官网、公司名、社媒链接或邮件签名），
 *    实时识别线索类型，回车即触发后端两阶段全网反查；也支持一键关联 CRM 客户 / 线索。
 * 2. 左侧 244px 纯净历史背调档案（支持搜索过滤，不再被表单挤压）。
 * 3. 右侧全宽三段式决策报告：10 秒定性 + 顶置风险警报 → 报价/付款/破冰话术（一键复制）→ 仅展示有内容维度。
 */
import type { ChannelResearchApi } from '#/api/channel/research';

import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';

import { IconifyIcon } from '@vben/icons';

import { message, Popconfirm, Popover, Select } from 'ant-design-vue';

import {
  applyResearch,
  createResearch,
  deleteResearch,
  getResearch,
  getResearchPage,
} from '#/api/channel/research';
import { getAgentSettings } from '#/api/channel/agent';
import { getCluePage } from '#/api/crm/clue';
import { getCustomerSimpleList } from '#/api/crm/customer';
import { fmtDateTime } from '#/utils/datetime';
import {
  countryName,
  crmAvatarBg,
  crmInitial,
} from '#/views/cgch/v3/crm/components/shared';

defineOptions({ name: 'CgchClawBgCheck' });

const route = useRoute();
const router = useRouter();

const BUSINESS_TYPE: Record<string, string> = {
  manufacturer: '生产商',
  brand: '品牌商',
  distributor: '分销商',
  wholesaler: '批发商',
  retailer: '零售商',
  'e-commerce': '电商卖家',
  trading: '贸易商',
  other: '其他',
};

const CONFIDENCE: Record<string, { label: string; pill: string }> = {
  high: { pill: 'ap-crm-pill--green', label: '资料充分' },
  medium: { pill: 'ap-crm-pill--blue', label: '资料一般' },
  low: { pill: 'ap-crm-pill--amber', label: '资料较少' },
};

const BUYER_KIND: Record<string, { label: string; pill: string }> = {
  trader: { pill: 'ap-crm-pill--purple', label: '贸易商' },
  end_user: { pill: 'ap-crm-pill--green', label: '终端工厂 / 自用' },
  unknown: { pill: 'ap-crm-pill--gray', label: '类型待定' },
};

const SOURCE_TYPE: Record<string, { label: string; pill: string }> = {
  website: { pill: 'ap-crm-pill--gray', label: '客户官网' },
  search: { pill: 'ap-crm-pill--blue', label: '联网检索' },
};

// ===== 万能线索发起栏 =====
const rawQuery = ref('');
const linkPopOpen = ref(false);
const linkType = ref<'clue' | 'customer'>('customer');
const selectedCustomerId = ref<number | undefined>();
const selectedClueId = ref<number | undefined>();
const customers = ref<{ id: number; name: string }[]>([]);
const clues = ref<{ id: number; name: string }[]>([]);
const creating = ref(false);

const selectedCustomerName = computed(
  () => customers.value.find((c) => c.id === selectedCustomerId.value)?.name,
);
const selectedClueName = computed(
  () => clues.value.find((c) => c.id === selectedClueId.value)?.name,
);

/** 实时解析万能输入框中的多维线索（邮箱 / 电话 / 官网 / 社媒 / 公司名） */
const detectedClues = computed(() => {
  const raw = rawQuery.value.trim();
  if (!raw) return [] as { icon: string; kind: string; label: string; value: string }[];
  let leftover = raw;
  const out: { icon: string; kind: string; label: string; value: string }[] = [];

  const emailMatch = leftover.match(/[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}/);
  if (emailMatch) {
    out.push({ kind: 'email', label: '邮箱', value: emailMatch[0], icon: 'lucide:mail' });
    leftover = leftover.replace(emailMatch[0], ' ');
  }

  const urlRegex = /(?:https?:\/\/)?(?:www\.)?[a-z0-9-]+(?:\.[a-z0-9-]+)+(?:\/[^\s,，;；]*)?/gi;
  const urls = leftover.match(urlRegex) || [];
  for (const u of urls) {
    const lower = u.toLowerCase();
    if (lower.includes('facebook.com') || lower.includes('fb.com')) {
      out.push({ kind: 'facebook', label: 'Facebook', value: u, icon: 'lucide:share-2' });
      leftover = leftover.replace(u, ' ');
    } else if (lower.includes('linkedin.com')) {
      out.push({ kind: 'linkedin', label: 'LinkedIn', value: u, icon: 'lucide:linkedin' });
      leftover = leftover.replace(u, ' ');
    } else if (!u.includes('@') && /\.[a-z]{2,10}(?:\/|$)/i.test(u)) {
      out.push({ kind: 'website', label: '官网', value: u, icon: 'lucide:globe' });
      leftover = leftover.replace(u, ' ');
    }
  }

  const phoneMatch = leftover.match(/(?:\+?\d{1,3}[\s\-.]?)?(?:\(?\d{2,4}\)?[\s\-.]?)?\d{3,4}[\s\-.]?\d{3,5}/);
  if (phoneMatch) {
    const digits = phoneMatch[0].replace(/\D/g, '');
    if (digits.length >= 7 && digits.length <= 16) {
      out.push({ kind: 'phone', label: '电话 / WA', value: phoneMatch[0].trim(), icon: 'lucide:phone' });
      leftover = leftover.replace(phoneMatch[0], ' ');
    }
  }

  const rest = leftover.replace(/[\s,，;；|]+/g, ' ').trim();
  if (rest) {
    out.push({ kind: 'company', label: '公司 / 关键词', value: rest, icon: 'lucide:building-2' });
  }
  return out;
});

async function searchClues(kw: string) {
  clues.value = (
    await getCluePage({ pageNo: 1, pageSize: 20, name: kw, sceneType: 1 } as any)
  ).list as any;
}

function clearLinkedTarget() {
  selectedCustomerId.value = undefined;
  selectedClueId.value = undefined;
}

async function start(overrideReq?: ChannelResearchApi.CreateReq) {
  const req: ChannelResearchApi.CreateReq = overrideReq ?? {
    rawQuery: rawQuery.value.trim() || undefined,
    customerId: selectedCustomerId.value,
    clueId: selectedClueId.value,
  };
  if (
    !req.rawQuery &&
    !req.website &&
    !req.companyName &&
    !req.facebookUrl &&
    !req.linkedinUrl &&
    !req.email &&
    !req.phone &&
    !req.customerId &&
    !req.clueId
  ) {
    message.warning('请输入任意线索（电话、邮箱、公司名、官网或社媒），或关联一位 CRM 客户');
    return;
  }
  creating.value = true;
  try {
    const id = await createResearch(req);
    message.success('已启动 AI 全网深度背调，通常需要 20～40 秒');
    if (!overrideReq) {
      rawQuery.value = '';
    }
    await loadList();
    await open(id);
  } finally {
    creating.value = false;
  }
}

function retryCurrent() {
  if (!current.value) return;
  void start({
    website: current.value.website || undefined,
    companyName: current.value.companyName || undefined,
    facebookUrl: current.value.facebookUrl || undefined,
    linkedinUrl: current.value.linkedinUrl || undefined,
    customerId: current.value.customerId,
    clueId: current.value.clueId,
    force: true,
  });
}

// ===== 历史列表与详情 =====
/** 联网搜索密钥是否缺失：缺失时背调/全网反查只能依靠官网与往来记录（AI-04） */
const searchKeyMissing = ref(false);
async function loadSearchKeyState() {
  try {
    const settings = await getAgentSettings();
    searchKeyMissing.value = !settings?.webSearch?.hasKey;
  } catch {
    searchKeyMissing.value = false;
  }
}

const list = ref<ChannelResearchApi.Research[]>([]);
const historyKeyword = ref('');
/** 只看客户：过滤营销/系统域名，并按官网/公司名去重（ZHISHU-04） */
const onlyCustomer = ref(true);
const filteredList = computed(() => {
  const kw = historyKeyword.value.trim().toLowerCase();
  const seen = new Set<string>();
  const out: ChannelResearchApi.Research[] = [];
  for (const r of list.value) {
    // 同一官网/公司只保留最新一条（列表按 id 倒序）
    const key = `${(r.website || '').toLowerCase()}|${(r.companyName || '').toLowerCase()}`;
    if (key !== '|' && seen.has(key)) continue;
    seen.add(key);
    if (kw) {
      const text = `${r.companyName || ''} ${r.website || ''} ${r.facebookUrl || ''} ${r.linkedinUrl || ''}`.toLowerCase();
      if (!text.includes(kw)) continue;
    }
    out.push(r);
  }
  return out;
});

async function loadList() {
  list.value = (
    await getResearchPage({
      pageNo: 1,
      pageSize: 50,
      onlyCustomer: onlyCustomer.value || undefined,
    })
  ).list;
}

function toggleOnlyCustomer() {
  onlyCustomer.value = !onlyCustomer.value;
  void loadList();
}

const current = ref<ChannelResearchApi.Research>();
const loading = ref(false);
const elapsedSec = ref(0);
let timer: ReturnType<typeof setInterval> | undefined;
let elapsedTimer: ReturnType<typeof setInterval> | undefined;
let openSeq = 0;

function stopTimers() {
  if (timer) {
    clearInterval(timer);
    timer = undefined;
  }
  if (elapsedTimer) {
    clearInterval(elapsedTimer);
    elapsedTimer = undefined;
  }
}

async function open(id: number) {
  const seq = ++openSeq;
  stopTimers();
  loading.value = true;
  try {
    const data = await getResearch(id);
    if (seq !== openSeq) return;
    current.value = data;
  } finally {
    if (seq === openSeq) loading.value = false;
  }
  if (current.value?.status === 'running') {
    elapsedSec.value = 1;
    elapsedTimer = setInterval(() => {
      elapsedSec.value += 1;
    }, 1000);
    let attempts = 0;
    timer = setInterval(async () => {
      attempts++;
      // 背调 LLM 单次超时 150s、超时还会重试一次（最坏 ~5 分钟），轮询上限放到 7 分钟，避免提前停轮询界面一直卡「背调中」
      if (attempts > 210 || seq !== openSeq) {
        stopTimers();
        return;
      }
      try {
        const latest = await getResearch(id);
        if (seq !== openSeq) return;
        current.value = latest;
        if (latest.status !== 'running') {
          stopTimers();
          loadList();
        }
      } catch {
        // 瞬时网络波动不中断轮询
      }
    }, 2000);
  }
}

onBeforeUnmount(stopTimers);

const runningStage = computed(() => {
  if (elapsedSec.value < 8) return 0;
  if (elapsedSec.value < 18) return 1;
  return 2;
});

const rep = computed(() => current.value?.report);

/** 除风险和破冰外（已提权到首屏与行动区），其余深度洞察维度按需渲染 */
const extraSections = [
  {
    key: 'painPoints' as const,
    title: '核心痛点推测',
    tip: '交期、价格、新品开发还是行业认证',
    icon: 'lucide:flame',
    tint: 'amber',
  },
  {
    key: 'purchasingSignals' as const,
    title: '采购意向信号',
    tip: '对方近期可能向我方采购的品类方向',
    icon: 'lucide:shopping-bag',
    tint: 'green',
  },
  {
    key: 'creditSignals' as const,
    title: '付款与信用线索',
    tip: '成立年限、团队规模与公开履约线索',
    icon: 'lucide:landmark',
    tint: 'indigo',
  },
  {
    key: 'modelKnowledge' as const,
    title: 'AI 补充认知（需核实）',
    tip: '大模型公开知识库补充信息，未经一手网页验证',
    icon: 'lucide:sparkles',
    tint: 'purple',
  },
];

const filledSections = computed(() =>
  extraSections.filter((s) => (rep.value?.[s.key]?.length ?? 0) > 0),
);
const emptySectionTitles = computed(() =>
  extraSections
    .filter((s) => !(rep.value?.[s.key]?.length ?? 0))
    .map((s) => s.title),
);

function recordTitle(r: ChannelResearchApi.Research) {
  return (
    r.companyName ||
    r.website ||
    r.facebookUrl ||
    r.linkedinUrl ||
    `背调 #${r.id}`
  );
}

function recordSub(r: ChannelResearchApi.Research) {
  return r.website || r.facebookUrl || r.linkedinUrl || '全网线索核验';
}

function ensureHref(url?: string) {
  if (!url) return '';
  return /^https?:\/\//i.test(url) ? url : `https://${url}`;
}

const REPORT_OBJ_LABELS: Record<string, string> = {
  email: '邮箱',
  mail: '邮箱',
  phone: '电话',
  tel: '电话',
  telephone: '电话',
  mobile: '手机',
  whatsapp: 'WhatsApp',
  address: '地址',
  website: '官网',
  url: '链接',
  linkedin: 'LinkedIn',
  facebook: 'Facebook',
  contact: '联系',
  name: '名称',
  title: '标题',
  detail: '详情',
  description: '说明',
  reason: '依据',
};

/** 兜底格式化背调报告条目：兼容大模型偶发返回对象（如 {type, value} / {email, phone}），杜绝 [object Object] */
function fmtReportItem(v: unknown): string {
  if (v == null) return '';
  if (typeof v === 'string') return v.trim();
  if (typeof v === 'number' || typeof v === 'boolean') return String(v);
  if (Array.isArray(v)) {
    return v.map(fmtReportItem).filter(Boolean).join('、');
  }
  if (typeof v === 'object') {
    const obj = v as Record<string, unknown>;
    const nonEmptyEntries = Object.entries(obj).filter(([, val]) => Boolean(fmtReportItem(val)));
    if (nonEmptyEntries.length <= 2) {
      const labelKey = ['type', 'label', 'channel', 'platform', 'name', 'title', 'key'].find(
        (k) => typeof obj[k] === 'string' && String(obj[k]).trim(),
      );
      const valKey = ['value', 'contact', 'detail', 'text', 'content', 'info', 'email', 'phone', 'address', 'url'].find(
        (k) => k !== labelKey && obj[k] != null && String(obj[k]).trim(),
      );
      if (labelKey && valKey) {
        const l = fmtReportItem(obj[labelKey]);
        const val = fmtReportItem(obj[valKey]);
        return l && val ? `${l}：${val}` : l || val;
      }
    }
    const parts = nonEmptyEntries
      .map(([k, val]) => {
        const text = fmtReportItem(val);
        const label = REPORT_OBJ_LABELS[k.toLowerCase()];
        return label ? `${label}：${text}` : text;
      })
      .filter(Boolean);
    return parts.join('，');
  }
  return String(v);
}

function fmtReportList(arr: unknown, sep = '、'): string {
  if (!Array.isArray(arr)) return fmtReportItem(arr);
  return arr.map(fmtReportItem).filter(Boolean).join(sep);
}

async function copyText(text: string, label = '已复制到剪贴板') {
  try {
    await navigator.clipboard.writeText(text);
    message.success(label);
  } catch {
    message.warning('复制失败，请手动选中复制');
  }
}

function copyBrief() {
  if (!rep.value) return;
  const lines = [
    `【买家背调】${rep.value.companyName || current.value?.companyName || ''}`,
    rep.value.summary ? `概况：${rep.value.summary}` : '',
    rep.value.quoteAdvice ? `报价建议：${rep.value.quoteAdvice}` : '',
    rep.value.paymentAdvice ? `付款建议：${rep.value.paymentAdvice}` : '',
    rep.value.risks?.length ? `风险提示：${fmtReportList(rep.value.risks, '；')}` : '',
  ].filter(Boolean);
  void copyText(lines.join('\n'), '已复制背调摘要');
}

async function apply() {
  if (!current.value) return;
  const changed = await applyResearch(current.value.id);
  message.success(
    changed.length
      ? `已同步至客户档案：${changed.join('、')}`
      : '客户资料已是最新，无需更新',
  );
}

async function remove(id?: number) {
  const targetId = id ?? current.value?.id;
  if (!targetId) return;
  await deleteResearch(targetId);
  if (current.value?.id === targetId) {
    current.value = undefined;
  }
  message.success('背调记录已删除');
  await loadList();
  if (!current.value && list.value[0]) await open(list.value[0].id);
}

watch(
  () => route.query.researchId,
  (v) => {
    const id = Number(v);
    if (id && id !== current.value?.id) open(id);
  },
);

onMounted(async () => {
  void loadSearchKeyState();
  customers.value = (await getCustomerSimpleList()) as any;
  await loadList();
  const cid = Number(route.query.customerId);
  const lid = Number(route.query.clueId);
  if (cid) {
    selectedCustomerId.value = cid;
    linkType.value = 'customer';
  } else if (lid) {
    selectedClueId.value = lid;
    linkType.value = 'clue';
    await searchClues('');
  }
  const rid = Number(route.query.researchId);
  if (rid) await open(rid);
  else if (list.value[0]) await open(list.value[0].id);
});
</script>

<template>
  <div class="bgc">
    <!-- 顶部 Spotlight 万能线索输入条 -->
    <header class="bgc-spot">
      <div class="bgc-spot__bar">
        <span class="bgc-spot__icon">
          <IconifyIcon icon="lucide:radar" class="size-4" />
        </span>

        <input
          v-model="rawQuery"
          type="text"
          class="bgc-spot__input"
          placeholder="粘贴任意线索：电话 / WhatsApp、邮箱、官网、公司名、LinkedIn / Facebook 链接，回车即全网反查…"
          aria-label="输入任意买家线索发起全网背调"
          @keydown.enter="start()"
        />

        <!-- 已关联的 CRM 客户/线索胶囊 -->
        <span v-if="selectedCustomerId || selectedClueId" class="bgc-link-chip">
          <IconifyIcon icon="lucide:user-check" class="size-3.5" />
          <span class="max-w-[120px] truncate">
            {{ selectedCustomerName || selectedClueName || '已关联档案' }}
          </span>
          <button
            type="button"
            class="bgc-link-chip__x"
            aria-label="取消关联"
            @click="clearLinkedTarget"
          >
            <IconifyIcon icon="lucide:x" class="size-3" />
          </button>
        </span>

        <!-- 关联 CRM 客户/线索浮窗 -->
        <Popover
          v-model:open="linkPopOpen"
          trigger="click"
          placement="bottomRight"
        >
          <template #content>
            <div class="flex w-72 flex-col gap-3 p-1">
              <div class="bgc-seg">
                <button
                  type="button"
                  :class="{ on: linkType === 'customer' }"
                  @click="linkType = 'customer'"
                >
                  CRM 客户
                </button>
                <button
                  type="button"
                  :class="{ on: linkType === 'clue' }"
                  @click="
                    linkType = 'clue';
                    searchClues('');
                  "
                >
                  线索
                </button>
              </div>
              <Select
                v-if="linkType === 'customer'"
                v-model:value="selectedCustomerId"
                allow-clear
                show-search
                option-filter-prop="label"
                placeholder="搜索并关联 CRM 客户…"
                :options="customers.map((c) => ({ value: c.id, label: c.name }))"
                class="w-full"
                @change="
                  () => {
                    selectedClueId = undefined;
                    if (selectedCustomerId) linkPopOpen = false;
                  }
                "
              />
              <Select
                v-else
                v-model:value="selectedClueId"
                allow-clear
                show-search
                :filter-option="false"
                placeholder="输入线索名称搜索…"
                :options="clues.map((c) => ({ value: c.id, label: c.name }))"
                class="w-full"
                @search="searchClues"
                @change="
                  () => {
                    selectedCustomerId = undefined;
                    if (selectedClueId) linkPopOpen = false;
                  }
                "
              />
              <div class="text-[11.5px] leading-relaxed text-[#636366]">
                关联后会自动带入该客户的电话、WhatsApp、邮箱、官网与历史聊天记录一并全网核验。
              </div>
            </div>
          </template>
          <button
            type="button"
            class="bgc-spot__ghost"
            :class="{ on: Boolean(selectedCustomerId || selectedClueId) }"
          >
            <IconifyIcon icon="lucide:users" class="size-3.5" />
            <span>关联客户</span>
          </button>
        </Popover>

        <button
          type="button"
          class="bgc-spot__submit"
          :disabled="creating"
          @click="start()"
        >
          <IconifyIcon
            :icon="creating ? 'lucide:loader-2' : 'lucide:sparkles'"
            class="size-3.5"
            :class="{ 'animate-spin': creating }"
          />
          <span>{{ creating ? '启动中…' : '全网背调' }}</span>
        </button>
      </div>

      <!-- 实时识别线索胶囊反馈 -->
      <div v-if="detectedClues.length" class="bgc-spot__clues">
        <span class="text-[11.5px] text-[#636366]">已识别线索：</span>
        <span
          v-for="(c, idx) in detectedClues"
          :key="idx"
          class="bgc-clue-pill"
        >
          <IconifyIcon :icon="c.icon" class="size-3" />
          <b>{{ c.label }}</b>
          <span class="max-w-[200px] truncate">{{ c.value }}</span>
        </span>
      </div>
    </header>

    <!-- AI-04：联网搜索密钥缺失提示（背调全网反查没有真实数据） -->
    <div v-if="searchKeyMissing" class="bgc-search-warn" role="status">
      <IconifyIcon icon="lucide:triangle-alert" class="size-3.5 shrink-0" />
      <span class="min-w-0 flex-1">
        未配置联网搜索密钥（Tavily）：背调只能依据官网与往来记录，电话/邮箱/公司名的全网反查不会返回真实数据。
      </span>
      <button
        type="button"
        class="bgc-search-warn__btn"
        @click="router.push({ path: '/v3/agent', query: { openModel: '1' } })"
      >
        去配置
      </button>
    </div>

    <!-- 主体双栏：左 244px 纯净历史轨 + 右全宽决策报告 -->
    <div class="bgc-body">
      <aside class="bgc__left">
        <div class="bgc-list-head">
          <span class="font-semibold text-[#1D1D1F]">历史档案</span>
          <span class="bgc-count">{{ filteredList.length }}</span>
        </div>

        <div class="bgc-list-filter">
          <button
            type="button"
            class="bgc-filter-chip"
            :class="{ on: !onlyCustomer }"
            @click="onlyCustomer && toggleOnlyCustomer()"
          >
            全部记录
          </button>
          <button
            type="button"
            class="bgc-filter-chip"
            :class="{ on: onlyCustomer }"
            title="过滤营销/系统域名的背调记录，按官网/公司名去重"
            @click="!onlyCustomer && toggleOnlyCustomer()"
          >
            只看客户
          </button>
        </div>

        <div class="bgc-history-search">
          <IconifyIcon icon="lucide:search" class="size-3.5 text-[#636366]" />
          <input
            v-model="historyKeyword"
            type="search"
            placeholder="筛选历史背调…"
            aria-label="筛选历史背调"
          />
        </div>

        <div class="bgc-list-scroll">
          <div v-if="filteredList.length === 0" class="bgc-empty-mini">
            <IconifyIcon icon="lucide:inbox" class="size-5 opacity-50" />
            <span>{{
              historyKeyword
                ? '没有匹配的记录'
                : onlyCustomer
                  ? '暂无客户类背调记录，可点「全部记录」查看'
                  : '暂无背调记录'
            }}</span>
          </div>

          <div
            v-for="r in filteredList"
            :key="r.id"
            class="bgc-item-wrap"
            :class="{ on: r.id === current?.id }"
          >
            <button
              type="button"
              class="bgc-item"
              :class="{ on: r.id === current?.id }"
              @click="open(r.id)"
            >
              <span
                class="ap-crm-avatar"
                :style="{ background: crmAvatarBg(recordTitle(r)) }"
              >
                {{ crmInitial(recordTitle(r)) }}
              </span>
              <div class="min-w-0 flex-1 text-left">
                <div class="flex items-center justify-between gap-1.5">
                  <span class="bgc-item__title">{{ recordTitle(r) }}</span>
                  <span
                    v-if="r.status === 'running'"
                    class="ap-crm-pill ap-crm-pill--blue"
                  >
                    背调中
                  </span>
                  <span
                    v-else-if="r.status === 'failed'"
                    class="ap-crm-pill ap-crm-pill--red"
                  >
                    失败
                  </span>
                </div>
                <div class="bgc-item__sub">
                  <span class="truncate">{{ recordSub(r) }}</span>
                  <span>· {{ fmtDateTime(r.createTime, 'MM-DD') }}</span>
                </div>
              </div>
            </button>
            <Popconfirm
              title="确认删除这条背调记录？"
              ok-text="删除"
              cancel-text="取消"
              @confirm="remove(r.id)"
            >
              <button
                type="button"
                class="bgc-item__del"
                aria-label="删除这条背调记录"
                title="删除记录"
                @click.stop
              >
                <IconifyIcon icon="lucide:trash-2" class="size-3.5" />
              </button>
            </Popconfirm>
          </div>
        </div>
      </aside>

      <!-- 右栏：全宽决策报告 -->
      <section class="bgc__right">
        <!-- 空态 -->
        <div v-if="!current && !loading" class="bgc-empty-stage">
          <div class="bgc-empty-stage__orb">
            <IconifyIcon icon="lucide:radar" class="size-7" />
          </div>
          <h3>任意 1 条线索，AI 全网还原买家底细</h3>
          <p>
            只需在顶部粘贴买家电话 / WhatsApp、邮箱、公司名、官网或社交主页，AI 自动联网顺藤摸瓜抓取官网与公开情报，30 秒内输出定性结论、风险警报、报价建议与破冰话术。
          </p>
        </div>

        <!-- 正在全网背调 · 三阶段进度卡（不遮挡操作） -->
        <div v-else-if="current?.status === 'running'" class="bgc-progress-card">
          <div class="flex items-center justify-between gap-3">
            <div class="flex items-center gap-3">
              <span class="bgc-progress-orb">
                <IconifyIcon icon="lucide:radar" class="size-5 animate-spin" />
              </span>
              <div>
                <div class="text-[15px] font-bold text-[#1D1D1F]">
                  正在全网深度背调「{{ recordTitle(current) }}」
                </div>
                <div class="mt-0.5 text-[12px] text-[#636366]">
                  AI 正在串联多维线索、反查企业官网与公开商业情报… 已耗时 {{ elapsedSec }}s
                </div>
              </div>
            </div>
          </div>

          <div class="bgc-steps">
            <div
              v-for="(label, idx) in [
                '① 多线索全网定向反查（电话 / 邮箱 / 社媒）',
                '② 自动发现并抓取企业官网与往来记录',
                '③ 深度模型研判买家身份、风险与报价策略',
              ]"
              :key="label"
              class="bgc-step"
              :class="{
                done: runningStage > idx,
                active: runningStage === idx,
              }"
            >
              <IconifyIcon
                :icon="
                  runningStage > idx
                    ? 'lucide:check-circle-2'
                    : runningStage === idx
                      ? 'lucide:loader-2'
                      : 'lucide:circle'
                "
                class="size-4 shrink-0"
                :class="{ 'animate-spin': runningStage === idx }"
              />
              <span>{{ label }}</span>
            </div>
          </div>
        </div>

        <!-- 报告详情 -->
        <div v-else-if="current" class="bgc-report">
          <!-- 失败/警告提示条（带一键重试 + 一键去配联网搜索） -->
          <div v-if="current.status === 'failed'" class="bgc-banner is-error">
            <IconifyIcon icon="lucide:octagon-alert" class="size-4 shrink-0" />
            <span class="flex-1">
              背调未能完成：{{ current.reasonDetail || '请检查线索或稍后重试' }}
            </span>
            <button
              v-if="current.reasonDetail?.includes('联网搜索')"
              type="button"
              class="bgc-banner__btn bgc-banner__btn--blue"
              @click="router.push({ path: '/v3/agent', query: { openModel: '1' } })"
            >
              去配联网搜索 ›
            </button>
            <button
              type="button"
              class="bgc-banner__btn"
              @click="retryCurrent"
            >
              重新背调
            </button>
            <Popconfirm
              title="确认删除这条失败的背调记录？"
              ok-text="删除"
              cancel-text="取消"
              @confirm="remove()"
            >
              <button type="button" class="bgc-banner__btn bgc-banner__btn--ghost">
                删除
              </button>
            </Popconfirm>
          </div>
          <div v-else-if="current.reasonDetail" class="bgc-banner is-warn">
            <IconifyIcon icon="lucide:info" class="size-4 shrink-0" />
            <span class="flex-1">{{ current.reasonDetail }}</span>
            <button
              v-if="current.reasonDetail?.includes('联网搜索')"
              type="button"
              class="bgc-banner__btn bgc-banner__btn--blue"
              @click="router.push({ path: '/v3/agent', query: { openModel: '1' } })"
            >
              去配联网搜索 ›
            </button>
          </div>

          <!-- ========== 第 1 段：10 秒定性结论卡 ========== -->
          <div v-if="rep" class="bgc-hero">
            <div class="bgc-hero__top">
              <div class="flex min-w-0 items-start gap-3.5">
                <span
                  class="ap-crm-avatar bgc-hero__avatar"
                  :style="{
                    background: crmAvatarBg(
                      rep.companyName || current.companyName || current.website,
                    ),
                  }"
                >
                  {{
                    crmInitial(
                      rep.companyName || current.companyName || current.website,
                    )
                  }}
                </span>
                <div class="min-w-0">
                  <h2 class="bgc-hero__name">
                    {{ rep.companyName || current.companyName || '买家深度背调报告' }}
                  </h2>
                  <div class="mt-2 flex flex-wrap items-center gap-1.5">
                    <span
                      v-if="rep.buyerKind?.kind"
                      class="ap-crm-pill"
                      :class="BUYER_KIND[rep.buyerKind.kind]?.pill ?? 'ap-crm-pill--gray'"
                    >
                      {{ BUYER_KIND[rep.buyerKind.kind]?.label ?? rep.buyerKind.kind }}
                    </span>
                    <span
                      v-if="rep.businessType"
                      class="ap-crm-pill ap-crm-pill--blue"
                    >
                      {{ BUSINESS_TYPE[rep.businessType] ?? rep.businessType }}
                    </span>
                    <span
                      v-if="rep.countryCode"
                      class="ap-crm-pill ap-crm-pill--gray"
                    >
                      <IconifyIcon icon="lucide:map-pin" class="size-3" />
                      {{ countryName(rep.countryCode) || rep.countryCode.toUpperCase() }}
                    </span>
                    <span
                      v-if="rep.confidence"
                      class="ap-crm-pill"
                      :class="CONFIDENCE[rep.confidence]?.pill ?? 'ap-crm-pill--gray'"
                    >
                      {{ CONFIDENCE[rep.confidence]?.label }}
                    </span>
                  </div>
                </div>
              </div>

              <div class="bgc-hero__actions">
                <button
                  type="button"
                  class="bgc-btn"
                  @click="copyBrief"
                >
                  <IconifyIcon icon="lucide:copy" class="size-3.5" />
                  <span>复制摘要</span>
                </button>
                <button
                  v-if="current.customerId"
                  type="button"
                  class="bgc-btn"
                  @click="router.push(`/crm/customer/detail/${current.customerId}`)"
                >
                  <IconifyIcon icon="lucide:external-link" class="size-3.5" />
                  <span>查看客户</span>
                </button>
                <button
                  v-if="current.clueId"
                  type="button"
                  class="bgc-btn"
                  @click="router.push(`/crm/clue/detail/${current.clueId}`)"
                >
                  <IconifyIcon icon="lucide:external-link" class="size-3.5" />
                  <span>查看线索</span>
                </button>
                <button
                  v-if="current.customerId || current.clueId"
                  type="button"
                  class="bgc-btn bgc-btn--primary"
                  @click="apply"
                >
                  <IconifyIcon icon="lucide:check" class="size-3.5" />
                  <span>同步到客户资料</span>
                </button>
                <Popconfirm
                  title="确认删除这份背调报告？"
                  ok-text="删除"
                  cancel-text="取消"
                  @confirm="remove()"
                >
                  <button type="button" class="bgc-btn bgc-btn--danger">
                    <IconifyIcon icon="lucide:trash-2" class="size-3.5" />
                    <span>删除</span>
                  </button>
                </Popconfirm>
              </div>
            </div>

            <!-- 顶置风险警报条（有风险时首屏一眼可见） -->
            <div v-if="rep.risks?.length" class="bgc-risk-strip">
              <div class="bgc-risk-strip__head">
                <IconifyIcon icon="lucide:triangle-alert" class="size-4 shrink-0" />
                <span>签约与报价前风险提示（{{ rep.risks.length }}）</span>
              </div>
              <ul class="bgc-risk-strip__list">
                <li v-for="(rk, i) in rep.risks" :key="i">{{ fmtReportItem(rk) }}</li>
              </ul>
            </div>

            <!-- 核心综述 -->
            <div v-if="rep.summary" class="bgc-summary">
              <div class="bgc-summary__tag">
                <IconifyIcon icon="lucide:sparkles" class="size-3.5" />
                <span>10 秒核心研判</span>
              </div>
              <p>{{ rep.summary }}</p>
            </div>

            <!-- 紧凑画像属性格 -->
            <div class="bgc-kv-grid">
              <div v-if="rep.buyerKind?.reason" class="bgc-kv-item bgc-kv-item--span">
                <div class="bgc-kv-label">身份定性依据</div>
                <div class="bgc-kv-val">{{ rep.buyerKind.reason }}</div>
              </div>

              <div
                v-if="
                  rep.purchasing &&
                  (rep.purchasing.suppliers?.length ||
                    rep.purchasing.products?.length ||
                    rep.purchasing.volume)
                "
                class="bgc-kv-item bgc-kv-item--span"
              >
                <div class="bgc-kv-label">近期采购线索</div>
                <div class="bgc-kv-val">
                  <div class="flex flex-wrap gap-x-5 gap-y-1">
                    <span v-if="rep.purchasing.suppliers?.length">
                      <b>采购来源：</b>{{ fmtReportList(rep.purchasing.suppliers, '、') }}
                    </span>
                    <span v-if="rep.purchasing.products?.length">
                      <b>采购品类：</b>{{ fmtReportList(rep.purchasing.products, '、') }}
                    </span>
                    <span v-if="rep.purchasing.volume">
                      <b>预估采购量：</b>{{ fmtReportItem(rep.purchasing.volume) }}
                    </span>
                  </div>
                  <div v-if="rep.purchasing.basis" class="mt-1 text-xs text-[#636366]">
                    依据：{{ fmtReportItem(rep.purchasing.basis) }}
                  </div>
                </div>
              </div>

              <div v-if="rep.mainProducts?.length" class="bgc-kv-item">
                <div class="bgc-kv-label">主营产品</div>
                <div class="bgc-kv-val">{{ fmtReportList(rep.mainProducts, '、') }}</div>
              </div>
              <div v-if="rep.markets?.length" class="bgc-kv-item">
                <div class="bgc-kv-label">覆盖市场</div>
                <div class="bgc-kv-val">{{ fmtReportList(rep.markets, '、') }}</div>
              </div>
              <div v-if="rep.scale" class="bgc-kv-item">
                <div class="bgc-kv-label">企业规模线索</div>
                <div class="bgc-kv-val">{{ fmtReportItem(rep.scale) }}</div>
              </div>
              <div v-if="rep.certifications?.length" class="bgc-kv-item">
                <div class="bgc-kv-label">行业认证资质</div>
                <div class="bgc-kv-val">{{ fmtReportList(rep.certifications, '、') }}</div>
              </div>
              <div
                v-if="current.website || current.facebookUrl || current.linkedinUrl"
                class="bgc-kv-item"
              >
                <div class="bgc-kv-label">官网与社媒</div>
                <div class="bgc-kv-val flex flex-wrap gap-2">
                  <a
                    v-if="current.website"
                    :href="ensureHref(current.website)"
                    target="_blank"
                    rel="noopener noreferrer"
                    class="bgc-ext-link"
                  >
                    <IconifyIcon icon="lucide:globe" class="size-3" />
                    <span>官网 ↗</span>
                  </a>
                  <a
                    v-if="current.facebookUrl"
                    :href="ensureHref(current.facebookUrl)"
                    target="_blank"
                    rel="noopener noreferrer"
                    class="bgc-ext-link"
                  >
                    <span>Facebook ↗</span>
                  </a>
                  <a
                    v-if="current.linkedinUrl"
                    :href="ensureHref(current.linkedinUrl)"
                    target="_blank"
                    rel="noopener noreferrer"
                    class="bgc-ext-link"
                  >
                    <span>LinkedIn ↗</span>
                  </a>
                </div>
              </div>
              <div v-if="rep.companyContacts?.length" class="bgc-kv-item">
                <div class="bgc-kv-label">公开联系方式</div>
                <div class="bgc-kv-val">{{ fmtReportList(rep.companyContacts, '；') }}</div>
              </div>
            </div>
          </div>

          <!-- ========== 第 2 段：外贸商务行动区（报价 / 付款 / 破冰话术一键复制） ========== -->
          <div
            v-if="
              rep &&
              (rep.quoteAdvice || rep.paymentAdvice || rep.talkingPoints?.length)
            "
            class="bgc-advice-grid"
          >
            <div class="bgc-subcard">
              <div class="bgc-subcard__head">
                <span class="bgc-subcard__icon is-blue">
                  <IconifyIcon icon="lucide:badge-dollar-sign" class="size-4" />
                </span>
                <span>报价策略建议</span>
              </div>
              <p class="bgc-subcard__text">
                {{ rep.quoteAdvice || '资料不足，暂无具体报价梯度建议' }}
              </p>
            </div>

            <div class="bgc-subcard">
              <div class="bgc-subcard__head">
                <span class="bgc-subcard__icon is-green">
                  <IconifyIcon icon="lucide:shield-check" class="size-4" />
                </span>
                <span>账期与付款建议</span>
              </div>
              <p class="bgc-subcard__text">
                {{ rep.paymentAdvice || '资料不足，建议按常规预付款条件执行' }}
              </p>
            </div>

            <div class="bgc-subcard">
              <div class="bgc-subcard__head">
                <span class="bgc-subcard__icon is-purple">
                  <IconifyIcon icon="lucide:message-circle-heart" class="size-4" />
                </span>
                <span>破冰沟通切入点</span>
              </div>
              <ul v-if="rep.talkingPoints?.length" class="bgc-talk-list">
                <li v-for="(tp, i) in rep.talkingPoints" :key="i">
                  <span class="flex-1">{{ fmtReportItem(tp) }}</span>
                  <button
                    type="button"
                    class="bgc-copy-mini"
                    title="复制这条切入话术"
                    @click="copyText(fmtReportItem(tp), '已复制破冰切入点')"
                  >
                    <IconifyIcon icon="lucide:copy" class="size-3" />
                  </button>
                </li>
              </ul>
              <p v-else class="bgc-subcard__empty">暂无建议切入话术</p>
            </div>
          </div>

          <!-- 推荐主推产品（有内容才展示） -->
          <div v-if="rep?.recommendedProducts?.length" class="bgc-subcard">
            <div class="bgc-subcard__head">
              <span class="bgc-subcard__icon is-blue">
                <IconifyIcon icon="lucide:package-check" class="size-4" />
              </span>
              <span>推荐主推我方产品</span>
            </div>
            <ul class="bgc-bullets">
              <li v-for="(p, i) in rep.recommendedProducts" :key="i">
                <template v-if="typeof p === 'string'">
                  <span>{{ p }}</span>
                </template>
                <template v-else>
                  <b>{{ p.name }}</b>
                  <span v-if="p.reason" class="text-[#636366]">：{{ p.reason }}</span>
                </template>
              </li>
            </ul>
          </div>

          <!-- ========== 第 3 段：按需展示深度洞察（不渲染空卡片墙） ========== -->
          <div v-if="filledSections.length" class="bgc-insight-grid">
            <div v-for="s in filledSections" :key="s.key" class="bgc-subcard">
              <div class="bgc-subcard__head">
                <span class="bgc-subcard__icon" :class="`is-${s.tint}`">
                  <IconifyIcon :icon="s.icon" class="size-4" />
                </span>
                <div class="min-w-0">
                  <div>{{ s.title }}</div>
                  <small>{{ s.tip }}</small>
                </div>
              </div>
              <ul class="bgc-bullets">
                <li v-for="(x, i) in rep?.[s.key]" :key="i">{{ fmtReportItem(x) }}</li>
              </ul>
            </div>
          </div>

          <div
            v-if="rep && emptySectionTitles.length"
            class="px-1 text-[12px] text-[#636366]"
          >
            暂未检索到公开线索的维度：{{ emptySectionTitles.join('、') }}
          </div>

          <!-- 参考来源溯源 -->
          <div v-if="current.sources?.length" class="bgc-subcard">
            <div class="bgc-subcard__head mb-3">
              <span class="bgc-subcard__icon is-blue">
                <IconifyIcon icon="lucide:link-2" class="size-4" />
              </span>
              <div>
                <div>情报参考来源（{{ current.sources.length }}）</div>
                <small>点击可查看原始公开网页与检索摘要</small>
              </div>
            </div>
            <div class="bgc-sources">
              <a
                v-for="src in current.sources"
                :key="src.url"
                :href="src.url"
                target="_blank"
                rel="noopener noreferrer"
                class="bgc-source"
              >
                <div class="flex items-center justify-between gap-2">
                  <div class="flex min-w-0 items-center gap-2">
                    <span
                      v-if="src.type"
                      class="ap-crm-pill"
                      :class="SOURCE_TYPE[src.type]?.pill ?? 'ap-crm-pill--gray'"
                    >
                      {{ SOURCE_TYPE[src.type]?.label ?? src.type }}
                    </span>
                    <span class="truncate text-[13px] font-semibold text-[#1D1D1F]">
                      {{ src.title || src.url }}
                    </span>
                  </div>
                  <IconifyIcon
                    icon="lucide:arrow-up-right"
                    class="size-3.5 shrink-0 text-[#636366]"
                  />
                </div>
                <div class="mt-1 truncate text-[11.5px] text-[#0071E3]">
                  {{ src.url }}
                </div>
                <div
                  v-if="src.snippet"
                  class="mt-1 line-clamp-2 text-xs leading-5 text-[#636366]"
                >
                  {{ src.snippet }}
                </div>
              </a>
            </div>
          </div>
        </div>
      </section>
    </div>
  </div>
</template>

<style scoped>
.bgc {
  display: flex;
  flex-direction: column;
  gap: 14px;
  height: 100%;
  min-height: 0;
  padding: 14px 18px 16px;
}

/* 顶部 Spotlight 万能线索输入条 */
.bgc-spot {
  flex: none;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.bgc-spot__bar {
  display: flex;
  gap: 8px;
  align-items: center;
  padding: 6px 8px 6px 12px;
  background: rgb(255 255 255 / 94%);
  border: 0.5px solid rgb(60 60 67 / 12%);
  border-radius: 16px;
  box-shadow: 0 2px 12px rgb(15 23 42 / 5%);
  backdrop-filter: blur(20px);
  transition:
    border-color 160ms cubic-bezier(0.16, 1, 0.3, 1),
    box-shadow 160ms cubic-bezier(0.16, 1, 0.3, 1);
}

.bgc-spot__bar:focus-within {
  border-color: rgb(0 113 227 / 45%);
  box-shadow:
    0 0 0 3px rgb(0 113 227 / 14%),
    0 4px 16px rgb(15 23 42 / 7%);
}

.bgc-spot__icon {
  display: grid;
  flex: none;
  place-items: center;
  width: 30px;
  height: 30px;
  color: #0071e3;
  background: rgb(0 113 227 / 10%);
  border-radius: 9px;
}

.bgc-spot__input {
  flex: 1;
  min-width: 0;
  height: 34px;
  font-size: 13.5px;
  color: #1d1d1f;
  background: transparent;
  border: 0;
  outline: none;
}

.bgc-spot__input::placeholder {
  color: #636366;
}

.bgc-link-chip {
  display: inline-flex;
  flex: none;
  gap: 5px;
  align-items: center;
  height: 28px;
  padding: 0 6px 0 9px;
  font-size: 12px;
  font-weight: 600;
  color: #0071e3;
  background: #e8f2ff;
  border-radius: 999px;
}

.bgc-link-chip__x {
  display: grid;
  place-items: center;
  width: 18px;
  height: 18px;
  color: #0071e3;
  cursor: pointer;
  background: transparent;
  border: 0;
  border-radius: 50%;
}

.bgc-link-chip__x:hover {
  background: rgb(0 113 227 / 14%);
}

.bgc-spot__ghost {
  display: inline-flex;
  flex: none;
  gap: 5px;
  align-items: center;
  height: 34px;
  padding: 0 11px;
  font-size: 12.5px;
  font-weight: 600;
  color: #3a3a3c;
  cursor: pointer;
  background: #f2f2f7;
  border: 0;
  border-radius: 10px;
  transition:
    background-color 160ms cubic-bezier(0.16, 1, 0.3, 1),
    color 160ms cubic-bezier(0.16, 1, 0.3, 1),
    transform 140ms cubic-bezier(0.16, 1, 0.3, 1);
}

.bgc-spot__ghost:hover,
.bgc-spot__ghost.on {
  color: #0071e3;
  background: #e8f2ff;
}

.bgc-spot__ghost:active {
  transform: scale(0.97);
}

.bgc-spot__submit {
  display: inline-flex;
  flex: none;
  gap: 6px;
  align-items: center;
  height: 34px;
  padding: 0 15px;
  font-size: 13px;
  font-weight: 600;
  color: #fff;
  cursor: pointer;
  background: #0071e3;
  border: 0;
  border-radius: 10px;
  box-shadow: 0 2px 8px rgb(0 113 227 / 26%);
  transition:
    background-color 160ms cubic-bezier(0.16, 1, 0.3, 1),
    transform 140ms cubic-bezier(0.16, 1, 0.3, 1),
    opacity 160ms ease;
}

.bgc-spot__submit:hover:not(:disabled) {
  background: #0066cc;
}

.bgc-spot__submit:active:not(:disabled) {
  transform: scale(0.97);
}

.bgc-spot__submit:disabled {
  cursor: not-allowed;
  opacity: 0.55;
}

.bgc-spot__clues {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  align-items: center;
  padding: 0 4px;
  animation: bgcFadeIn 180ms cubic-bezier(0.16, 1, 0.3, 1);
}

.bgc-clue-pill {
  display: inline-flex;
  gap: 4px;
  align-items: center;
  padding: 2px 9px;
  font-size: 11.5px;
  color: #1d1d1f;
  background: rgb(255 255 255 / 92%);
  border: 0.5px solid rgb(0 113 227 / 22%);
  border-radius: 999px;
}

.bgc-clue-pill b {
  font-weight: 600;
  color: #0071e3;
}

.bgc-seg {
  display: grid;
  grid-template-columns: repeat(2, 1fr);
  gap: 3px;
  padding: 3px;
  background: #f2f3f7;
  border-radius: 10px;
}

.bgc-seg button {
  height: 28px;
  font-size: 12px;
  font-weight: 500;
  color: #636366;
  cursor: pointer;
  background: transparent;
  border: 0;
  border-radius: 8px;
  transition:
    background-color 160ms cubic-bezier(0.16, 1, 0.3, 1),
    color 160ms cubic-bezier(0.16, 1, 0.3, 1),
    box-shadow 160ms cubic-bezier(0.16, 1, 0.3, 1);
}

.bgc-seg button.on {
  font-weight: 600;
  color: #1d1d1f;
  background: #fff;
  box-shadow: 0 1px 4px rgb(0 0 0 / 8%);
}

/* 主体双栏 */
.bgc-body {
  display: flex;
  flex: 1;
  gap: 14px;
  min-height: 0;
}

.bgc__left {
  display: flex;
  flex: 0 0 244px;
  width: 244px;
  max-width: 244px;
  min-width: 0;
  flex-direction: column;
  gap: 10px;
  min-height: 0;
  overflow: hidden;
  padding: 14px 10px 10px;
  background: rgb(255 255 255 / 88%);
  border: 0.5px solid rgb(60 60 67 / 9%);
  border-radius: 18px;
  box-shadow: var(--ap-shadow-rest);
  backdrop-filter: blur(20px);
}

.bgc-list-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 0 4px;
  font-size: 13px;
}

.bgc-count {
  padding: 1px 7px;
  font-size: 11px;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
  color: #636366;
  background: #f2f2f7;
  border-radius: 999px;
}

.bgc-history-search {
  display: flex;
  gap: 6px;
  align-items: center;
  height: 32px;
  padding: 0 9px;
  background: #f2f3f7;
  border-radius: 9px;
}

.bgc-history-search:focus-within {
  box-shadow: 0 0 0 2px rgb(0 113 227 / 22%);
}

.bgc-history-search input {
  flex: 1;
  min-width: 0;
  font-size: 12px;
  color: #1d1d1f;
  background: transparent;
  border: 0;
  outline: none;
}

.bgc-history-search input::placeholder {
  color: #636366;
}

.bgc-list-scroll {
  display: flex;
  flex: 1;
  flex-direction: column;
  gap: 3px;
  min-height: 0;
  overflow-y: auto;
}

.bgc-empty-mini {
  display: flex;
  flex-direction: column;
  gap: 6px;
  align-items: center;
  padding: 36px 8px;
  font-size: 12px;
  color: #636366;
}

.bgc-item-wrap {
  position: relative;
  display: flex;
  align-items: center;
  min-width: 0;
  overflow: hidden;
  border-radius: 12px;
  transition:
    background-color 160ms cubic-bezier(0.16, 1, 0.3, 1),
    box-shadow 160ms cubic-bezier(0.16, 1, 0.3, 1);
}

.bgc-item-wrap:hover:not(.on) {
  background: rgb(0 0 0 / 3.5%);
}

.bgc-item-wrap.on {
  background: #f0f6ff;
  box-shadow: inset 0 0 0 1px rgb(0 113 227 / 22%);
}

.bgc-item {
  display: flex;
  flex: 1;
  gap: 9px;
  align-items: center;
  min-width: 0;
  padding: 9px 6px 9px 9px;
  cursor: pointer;
  background: transparent;
  border: 0;
  border-radius: 12px;
}

.bgc-item__del {
  display: grid;
  flex: none;
  place-items: center;
  width: 24px;
  height: 24px;
  margin-right: 6px;
  color: #636366;
  cursor: pointer;
  background: transparent;
  border: 0;
  border-radius: 7px;
  opacity: 0;
  transition:
    opacity 150ms cubic-bezier(0.16, 1, 0.3, 1),
    background-color 150ms cubic-bezier(0.16, 1, 0.3, 1),
    color 150ms cubic-bezier(0.16, 1, 0.3, 1);
}

.bgc-item-wrap:hover .bgc-item__del,
.bgc-item-wrap:focus-within .bgc-item__del {
  opacity: 1;
}

.bgc-item__del:hover {
  color: #d70015;
  background: #ffeceb;
}

@media (hover: none) {
  .bgc-item__del {
    opacity: 1;
  }
}

.bgc-item__title {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  font-size: 12.5px;
  font-weight: 600;
  color: #1d1d1f;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.bgc-item.on .bgc-item__title {
  color: #0071e3;
}

.bgc-item__sub {
  display: flex;
  gap: 4px;
  margin-top: 2px;
  font-size: 11px;
  color: #636366;
}

/* 右栏全宽报告 */
.bgc__right {
  flex: 1;
  min-width: 0;
  min-height: 0;
  overflow-y: auto;
  padding-right: 2px;
}

.bgc-empty-stage {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  min-height: 420px;
  padding: 40px 28px;
  text-align: center;
  background: rgb(255 255 255 / 88%);
  border: 0.5px solid rgb(60 60 67 / 9%);
  border-radius: 20px;
  box-shadow: var(--ap-shadow-rest);
}

.bgc-empty-stage__orb {
  display: grid;
  place-items: center;
  width: 58px;
  height: 58px;
  margin-bottom: 16px;
  color: #0071e3;
  background: #e8f2ff;
  border-radius: 18px;
}

.bgc-empty-stage h3 {
  margin: 0 0 8px;
  font-size: 17px;
  font-weight: 700;
  color: #1d1d1f;
}

.bgc-empty-stage p {
  max-width: 480px;
  margin: 0;
  font-size: 13px;
  line-height: 1.65;
  color: #636366;
}

/* 30 秒内联阶段进度卡 */
.bgc-progress-card {
  padding: 22px 24px;
  background: #fff;
  border: 0.5px solid rgb(0 113 227 / 18%);
  border-radius: 20px;
  box-shadow: var(--ap-shadow-rest);
  animation: bgcFadeIn 200ms cubic-bezier(0.16, 1, 0.3, 1);
}

.bgc-progress-orb {
  display: grid;
  flex: none;
  place-items: center;
  width: 42px;
  height: 42px;
  color: #0071e3;
  background: #e8f2ff;
  border-radius: 12px;
}

.bgc-steps {
  display: flex;
  flex-direction: column;
  gap: 8px;
  margin-top: 18px;
}

.bgc-step {
  display: flex;
  gap: 10px;
  align-items: center;
  padding: 10px 13px;
  font-size: 13px;
  color: #636366;
  background: #f7f8fb;
  border-radius: 11px;
  transition:
    background-color 200ms cubic-bezier(0.16, 1, 0.3, 1),
    color 200ms cubic-bezier(0.16, 1, 0.3, 1);
}

.bgc-step.active {
  font-weight: 600;
  color: #0071e3;
  background: #eef5ff;
}

.bgc-step.done {
  color: #1e7e34;
  background: #eaf9ee;
}

.bgc-report {
  display: flex;
  flex-direction: column;
  gap: 14px;
  padding-bottom: 16px;
  animation: bgcFadeIn 200ms cubic-bezier(0.16, 1, 0.3, 1);
}

.bgc-banner {
  display: flex;
  gap: 9px;
  align-items: center;
  padding: 11px 14px;
  font-size: 12.5px;
  border-radius: 13px;
}

.bgc-banner.is-error {
  color: #d70015;
  background: #ffeceb;
}

.bgc-banner.is-warn {
  color: #9a4400;
  background: #fff4e0;
}

.bgc-banner__btn {
  flex: none;
  height: 26px;
  padding: 0 11px;
  font-size: 12px;
  font-weight: 600;
  color: #fff;
  cursor: pointer;
  background: #d70015;
  border: 0;
  border-radius: 999px;
}

.bgc-banner__btn--blue {
  background: #0071e3;
}

.bgc-banner__btn--ghost {
  color: #d70015;
  background: rgb(255 255 255 / 88%);
}

.bgc-hero {
  padding: 20px 22px;
  background: #fff;
  border: 0.5px solid rgb(60 60 67 / 9%);
  border-radius: 20px;
  box-shadow: var(--ap-shadow-rest);
}

.bgc-hero__top {
  display: flex;
  flex-wrap: wrap;
  gap: 12px;
  align-items: flex-start;
  justify-content: space-between;
}

.bgc-hero__avatar {
  width: 44px;
  height: 44px;
  font-size: 17px;
  border-radius: 13px;
}

.bgc-hero__name {
  margin: 0;
  font-size: 19px;
  font-weight: 700;
  line-height: 1.25;
  color: #1d1d1f;
  letter-spacing: -0.015em;
}

.bgc-hero__actions {
  display: flex;
  flex-wrap: wrap;
  gap: 7px;
  align-items: center;
}

.bgc-btn {
  display: inline-flex;
  gap: 5px;
  align-items: center;
  height: 31px;
  padding: 0 12px;
  font-size: 12px;
  font-weight: 600;
  color: #1d1d1f;
  cursor: pointer;
  background: #f2f2f7;
  border: 0;
  border-radius: 999px;
  transition:
    background-color 150ms cubic-bezier(0.16, 1, 0.3, 1),
    color 150ms cubic-bezier(0.16, 1, 0.3, 1),
    transform 120ms cubic-bezier(0.16, 1, 0.3, 1);
}

.bgc-btn:hover {
  background: #e5e5ea;
}

.bgc-btn:active {
  transform: scale(0.97);
}

.bgc-btn--primary {
  color: #fff;
  background: #0071e3;
}

.bgc-btn--primary:hover {
  background: #0066cc;
}

.bgc-btn--danger {
  color: #d70015;
  background: #ffeceb;
}

.bgc-btn--danger:hover {
  background: #ffd9d6;
}

/* 顶置风险警报条 */
.bgc-risk-strip {
  padding: 12px 15px;
  margin-top: 14px;
  background: #fff5f4;
  border: 0.5px solid rgb(215 0 21 / 22%);
  border-radius: 12px;
}

.bgc-risk-strip__head {
  display: flex;
  gap: 6px;
  align-items: center;
  margin-bottom: 6px;
  font-size: 12.5px;
  font-weight: 700;
  color: #d70015;
}

.bgc-risk-strip__list {
  padding-left: 18px;
  margin: 0;
  font-size: 12.5px;
  line-height: 1.6;
  color: #3a3a3c;
}

.bgc-summary {
  padding: 13px 15px;
  margin-top: 14px;
  background: linear-gradient(180deg, #f5f9ff 0%, #f0f6ff 100%);
  border: 0.5px solid rgb(0 113 227 / 14%);
  border-radius: 14px;
}

.bgc-summary__tag {
  display: inline-flex;
  gap: 5px;
  align-items: center;
  margin-bottom: 5px;
  font-size: 11.5px;
  font-weight: 700;
  color: #0071e3;
}

.bgc-summary p {
  margin: 0;
  font-size: 13.5px;
  line-height: 1.65;
  color: #1d1d1f;
}

.bgc-kv-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 10px;
  margin-top: 14px;
}

.bgc-kv-item {
  padding: 10px 12px;
  background: #f7f8fb;
  border-radius: 12px;
}

.bgc-kv-item--span {
  grid-column: 1 / -1;
}

.bgc-kv-label {
  margin-bottom: 3px;
  font-size: 11.5px;
  font-weight: 600;
  color: #636366;
}

.bgc-kv-val {
  font-size: 13px;
  line-height: 1.55;
  color: #1d1d1f;
}

.bgc-ext-link {
  display: inline-flex;
  gap: 4px;
  align-items: center;
  font-size: 12.5px;
  font-weight: 600;
  color: #0071e3;
  text-decoration: none;
}

.bgc-ext-link:hover {
  text-decoration: underline;
}

/* 商务行动三列卡片 */
.bgc-advice-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 12px;
}

.bgc-insight-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
}

.bgc-subcard {
  padding: 16px;
  background: #fff;
  border: 0.5px solid rgb(60 60 67 / 9%);
  border-radius: 18px;
  box-shadow: var(--ap-shadow-rest);
}

.bgc-subcard__head {
  display: flex;
  gap: 9px;
  align-items: center;
  margin-bottom: 10px;
  font-size: 13.5px;
  font-weight: 700;
  color: #1d1d1f;
}

.bgc-subcard__head small {
  display: block;
  font-size: 11.5px;
  font-weight: 400;
  color: #636366;
}

.bgc-subcard__icon {
  display: grid;
  flex: none;
  place-items: center;
  width: 30px;
  height: 30px;
  border-radius: 9px;
}

.bgc-subcard__icon.is-blue {
  color: #0071e3;
  background: #e8f2ff;
}

.bgc-subcard__icon.is-green {
  color: #1e7e34;
  background: #eaf9ee;
}

.bgc-subcard__icon.is-purple {
  color: #6d28d9;
  background: #f3eefe;
}

.bgc-subcard__icon.is-amber {
  color: #9a4400;
  background: #fff4e0;
}

.bgc-subcard__icon.is-indigo {
  color: #4f46e5;
  background: #ededfc;
}

.bgc-subcard__text {
  margin: 0;
  font-size: 13px;
  line-height: 1.65;
  color: #3a3a3c;
}

.bgc-subcard__empty {
  margin: 0;
  font-size: 12.5px;
  color: #636366;
}

/* 破冰话术列表 + 一键复制 */
.bgc-talk-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 0;
  margin: 0;
  list-style: none;
}

.bgc-talk-list li {
  display: flex;
  gap: 8px;
  align-items: flex-start;
  padding: 8px 10px;
  font-size: 12.5px;
  line-height: 1.55;
  color: #1d1d1f;
  background: #f7f8fb;
  border-radius: 10px;
}

.bgc-copy-mini {
  display: grid;
  flex: none;
  place-items: center;
  width: 24px;
  height: 24px;
  color: #636366;
  cursor: pointer;
  background: #fff;
  border: 0.5px solid rgb(60 60 67 / 12%);
  border-radius: 7px;
  transition:
    color 140ms ease,
    background-color 140ms ease,
    border-color 140ms ease;
}

.bgc-copy-mini:hover {
  color: #0071e3;
  background: #e8f2ff;
  border-color: rgb(0 113 227 / 28%);
}

.bgc-bullets {
  padding: 0;
  margin: 0;
  list-style: none;
}

.bgc-bullets li {
  position: relative;
  padding-left: 14px;
  margin-bottom: 6px;
  font-size: 13px;
  line-height: 1.6;
  color: #3a3a3c;
}

.bgc-bullets li:last-child {
  margin-bottom: 0;
}

.bgc-bullets li::before {
  position: absolute;
  top: 8px;
  left: 2px;
  width: 5px;
  height: 5px;
  content: '';
  background: #0071e3;
  border-radius: 50%;
}

/* 来源列表 */
.bgc-sources {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px;
}

.bgc-source {
  display: block;
  padding: 11px 13px;
  text-decoration: none;
  background: #f7f8fb;
  border-radius: 12px;
  transition:
    background-color 160ms cubic-bezier(0.16, 1, 0.3, 1),
    box-shadow 160ms cubic-bezier(0.16, 1, 0.3, 1);
}

.bgc-source:hover {
  background: #f0f4ff;
  box-shadow: inset 0 0 0 1px rgb(0 113 227 / 24%);
}

.bgc ::selection {
  color: #1d1d1f;
  background: rgb(0 113 227 / 16%);
}

.bgc button:focus-visible {
  outline: 2px solid #0071e3;
  outline-offset: 2px;
}

.bgc__right::-webkit-scrollbar,
.bgc-list-scroll::-webkit-scrollbar {
  width: 6px;
}

.bgc__right::-webkit-scrollbar-track,
.bgc-list-scroll::-webkit-scrollbar-track {
  background: transparent;
}

.bgc__right::-webkit-scrollbar-thumb,
.bgc-list-scroll::-webkit-scrollbar-thumb {
  background: rgb(60 60 67 / 18%);
  border-radius: 999px;
}

.bgc__right::-webkit-scrollbar-thumb:hover,
.bgc-list-scroll::-webkit-scrollbar-thumb:hover {
  background: rgb(60 60 67 / 32%);
}

@keyframes bgcFadeIn {
  from {
    opacity: 0;
    transform: translateY(4px);
  }
  to {
    opacity: 1;
    transform: translateY(0);
  }
}

@media (width <= 1160px) {
  .bgc-advice-grid,
  .bgc-kv-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}

@media (width <= 860px) {
  .bgc-body {
    flex-direction: column;
    overflow-y: auto;
  }

  .bgc__left {
    flex: none;
    width: 100%;
    max-width: 100%;
    max-height: 220px;
  }

  .bgc__right {
    overflow: visible;
  }

  .bgc-advice-grid,
  .bgc-insight-grid,
  .bgc-kv-grid,
  .bgc-sources {
    grid-template-columns: 1fr;
  }
}

@media (prefers-reduced-motion: reduce) {
  .bgc-spot__clues,
  .bgc-progress-card,
  .bgc-report {
    animation: none;
  }

  .bgc-spot__ghost:active,
  .bgc-spot__submit:active,
  .bgc-btn:active {
    transform: none;
  }
}

.bgc-list-filter {
  display: flex;
  gap: 5px;
  padding: 0 10px 7px;
}

.bgc-filter-chip {
  height: 23px;
  padding: 0 9px;
  font-size: 11.5px;
  color: #6e6e73;
  cursor: pointer;
  background: rgb(118 118 128 / 9%);
  border: 0;
  border-radius: 999px;
}

.bgc-filter-chip.on {
  color: #7c3aed;
  background: rgb(124 58 237 / 12%);
  font-weight: 600;
}

.bgc-search-warn {
  display: flex;
  gap: 7px;
  align-items: center;
  padding: 7px 12px;
  margin: 8px 14px 0;
  font-size: 12px;
  color: #8a5200;
  background: #fff7e8;
  border: 0.5px solid rgb(255 149 0 / 30%);
  border-radius: 10px;
}

.bgc-search-warn__btn {
  flex: none;
  padding: 3px 9px;
  font-size: 11.5px;
  font-weight: 600;
  color: #8a5200;
  cursor: pointer;
  background: #fff;
  border: 0.5px solid rgb(255 149 0 / 45%);
  border-radius: 999px;
}
</style>
