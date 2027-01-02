<script lang="ts" setup>
/**
 * 消息工作台（WhatsApp、Facebook 主页私信、Instagram 私信）：左侧会话列表，右侧聊天记录与输入框。
 * 客户 24 小时内发过消息才能发自由文本，窗口关闭后只能发已审核的模板。
 */
import { fmtDateTime } from '#/utils/datetime';
import type { ChannelWaApi } from '#/api/channel/whatsapp';
import { createCustomer, getCustomer, getCustomerPage, updateCustomer, updateCustomerStage } from '#/api/crm/customer';
import { getCluePage, transformClue } from '#/api/crm/clue';
import type { AiPolishScene, ChannelAiApi } from '#/api/channel/ai';
import {
  loadTranslatePrefs,
  looksChinese,
  needsChineseTranslation,
  translateTexts,
} from '#/api/channel/translate';
import {
  assistLearnFaq,
  assistPolish,
  assistSummarize,
  closeDraft,
  DRAFT_REASON,
  draftWhatsApp,
  getPendingDraft,
  saveMyMaterial,
  teachMyMemory,
} from '#/api/channel/ai';
import AiHealthBanner, {
  refreshTenantAiHealth,
  useTenantAiStatus,
} from '#/components/apple/AiHealthBanner.vue';

import {
  computed,
  defineComponent,
  nextTick,
  onBeforeUnmount,
  onActivated,
  onDeactivated,
  onMounted,
  onUnmounted,
  reactive,
  ref,
  watch,
} from 'vue';
import { useRoute, useRouter } from 'vue-router';

import { useAccess } from '@vben/access';
import { Page } from '@vben/common-ui';
import { IconifyIcon } from '@vben/icons';
import { useUserStore } from '@vben/stores';

import {
  Button,
  Checkbox,
  Empty,
  Input,
  InputNumber,
  InputSearch,
  message,
  Modal,
  Dropdown,
  Menu,
  MenuItem,
  Popover,
  Segmented,
  Select,
  Spin,
  Switch,
  Tag,
  Textarea,
  Tooltip,
} from 'ant-design-vue';

import { getSimpleUserList } from '#/api/system/user';
import OutreachDetailPanel from '#/components/cgch/OutreachDetailPanel.vue';
import {
  deleteQuickReply,
  deleteQuickReplyCategory,
  getQuickReplies,
  getQuickReplyCategories,
  markQuickReplyUsed,
} from '#/api/channel/quick-reply';
import type { QuickReplyApi } from '#/api/channel/quick-reply';
import {
  onChannelRealtime,
  reconnectChannelRealtimeNow,
} from '#/utils/channel-realtime';
import {
  dialCodeForCountry,
  normalizeNewChatPhone,
  pickConversationTitle,
  splitNewChatPhone,
  type NewChatPhoneCheck,
  validateInternationalNewChatPhone,
  validateNewChatPhone,
} from './new-chat';
import {
  apiErrorText,
  friendlySendError,
  WA_NOT_REGISTERED_MESSAGE,
  WA_VERIFY_UNAVAILABLE_MESSAGE,
} from './send-error';
import { friendlyMessagePreview } from './preview';
import { followUpSummaryText } from './follow-up';
import { conversationEmptyDescription } from './list-empty';
import { aiToggleBlockedMessage } from './suppression';
import ImMemoryPanel from './im-memory-panel.vue';
import ImScriptLibraryModal from './ImScriptLibraryModal.vue';
import { requestClient } from '#/api/request';
import {
  levelLabel,
  sourceLabel,
  stageLabel,
  stageOptions,
} from '#/views/cgch/v3/crm/components/shared';
import DemandProductSelect, {
  resolveDemandProductNames,
} from '#/views/cgch/v3/crm/components/DemandProductSelect.vue';
import { normalizePhoneKeyword } from '#/utils/phone-keyword';
import { countryName } from '#/views/cgch/crm/shared/countries';
import {
  buildSafeCustomerPayload,
  saveCustomerDealBoard,
} from '#/views/cgch/v3/crm/workbench/crm-actions';
import type { CurrencyCode } from '#/views/cgch/v3/crm/workbench/deal-meta';
import {
  countryFlag,
  countryFromPhoneDigits,
  CURRENCIES,
  detectSuggestedFollowUpDate,
  extractStructuredLeadFromChat,
  formatDealMoney,
  getBuyerLocalClock,
  parseDealBoard,
  serializeDealBoard,
} from '#/views/cgch/v3/crm/workbench/deal-meta';
import {
  getCustomerGroupList,
  getTagList,
  updateCustomerTags,
} from '#/api/crm/cgch';
import type { CgchCrmApi } from '#/api/crm/cgch';
import {
  addWaConversationNote,
  archiveWaConversation,
  captureWaConversationCustomer,
  CONVERSATION_STATUS,
  deleteWaConversationNote,
  getWaAccountList,
  getWaConversationEvents,
  PRIORITY_OPTIONS,
  setWaConversationPriority,
  setWaConversationStatus,
  getWaConversation,
  getWaConversationPage,
  getWaMedia,
  getWaMessages,
  getWaTemplates,
  sendWaMedia,
  sendWaMessage,
  sendWaStoredMedia,
  remarkWaConversation,
  getWaBatchAiStatus,
  setWaBatchAi,
  setWaGroupAi,
  setWaPrivateAi,
  setWaTeamPublic,
  createWaGroup,
  starWaConversation,
  templateParamCount,
  transferWaConversation,
  templatePreview,
  createWaConversation,
  verifyWaNumber,
} from '#/api/channel/whatsapp';

import MessageAudio from './message-audio.vue';
import MessageContact from './message-contact.vue';
import MessageImage from './message-image.vue';
import MessageLocation from './message-location.vue';
import MessageSticker from './message-sticker.vue';
import MessageVideo from './message-video.vue';
import { clipboardImageFiles } from './clipboard-images';
import type { PendingComposeAttachment } from './script-library-helper';
import {
  fileBadgeMeta,
  formatFileSize,
  MAX_SCRIPT_ATTACHMENTS,
  renderScriptContent,
  toPendingAttachments,
  validateAttachmentsForChannel,
} from './script-library-helper';

defineOptions({ name: 'CgchChannelIm' });

/** 嵌入「会话」页时：账号由左栏选择，隐藏本页的账号下拉 */
const props = defineProps<{
  accountId?: number;
  embedded?: boolean;
  /** 父级（会话页）已经加载好的账号列表：传入后本组件不再重复请求 */
  initialAccounts?: ChannelWaApi.Account[];
  /** 父级已经加载好的成员列表（用于处理人筛选） */
  initialUsers?: { id?: number; nickname?: string }[];
  level?: number;
  levels?: number[];
  group?: boolean;
  highPriority?: boolean;
  openId?: number;
  view?: 'mine' | 'team';
}>();
const emit = defineEmits<{
  changed: [];
  /** 新建会话后通知会话页：切回「我的」、清空等级/群聊/优先级筛选、必要时切到发送账号 */
  'focus-new-conversation': [
    payload: { accountId?: number; switchAccount: boolean },
  ];
}>();

const router = useRouter();
const route = useRoute();
const userStore = useUserStore();
const myUserId = userStore.userInfo?.id;
const POLL_MS = 10_000; // 实时推送没连上时的定时刷新间隔
const POLL_MS_LIVE = 60_000; // 实时推送连上后只做兜底刷新

const accounts = ref<ChannelWaApi.Account[]>([]);
/** 账号列表没回来之前不能判定“还没绑定账号”，否则首屏会误报（和邮件页 BIZ-01 同类） */
const accountsLoading = ref(true);
const accountId = ref<number | undefined>(props.accountId);
// Watch sources are evaluated synchronously during setup.
const text = ref('');
/** 当前会话消息加载失败的原因；为空表示正常 */
const chatLoadError = ref('');
/** 每个会话独立的草稿（切走保存、切回恢复），避免把写给 A 客户的话发到 B 客户 */
const drafts = reactive<Record<number, { note: string; text: string; translation: string }>>({});
const keyword = ref('');
/** 最近一次实际提交给后端的关键词，用于空结果提示（避免边打字边改提示） */
const searchedKeyword = ref('');
/** 列表筛选：全部、未读、未回复（客户最后发言）、收藏、已归档 */
type ListFilter =
  | 'all'
  | 'archived'
  | 'starred'
  | 'team'
  | 'unread'
  | 'unreplied';
const listFilter = ref<ListFilter>('all');
const FILTER_OPTIONS = computed(() => [
  { label: '全部', value: 'all' },
  { label: '未读', value: 'unread' },
  { label: '未回复', value: 'unreplied' },
  { label: '收藏', value: 'starred' },
  { label: '归档', value: 'archived' },
  ...(props.embedded ? [] : [{ label: '团队', value: 'team' }]),
]);
/** 会话状态筛选（参考 Chatwoot）：默认只看进行中的 */
const statusFilter = ref<'' | ChannelWaApi.ConversationStatus>('open');
const STATUS_FILTER = [
  ...CONVERSATION_STATUS,
  { label: '全部状态', value: '' as const },
];
const teamView = computed(
  () => props.view === 'team' || listFilter.value === 'team',
);
/**
 * 列表为空时的提示。有搜索词时必须说“没有匹配结果”，
 * 否则会显示“没有进行中的会话”，让人误以为收件箱本身是空的。
 */
const emptyDescription = computed(() =>
  conversationEmptyDescription({
    searchedKeyword: searchedKeyword.value,
    listFilter: listFilter.value,
    statusFilter: statusFilter.value,
    teamView: teamView.value,
  }),
);
const listTitle = computed(() => {
  if (props.embedded) return '会话';
  if (props.accountId) {
    const a = accounts.value.find((x) => x.id === props.accountId);
    if (a) return a.name || a.displayPhone || a.phoneNumberId;
  }
  return teamView.value ? '团队会话' : '我的会话';
});
const GENERIC_ACC_PREFIX =
  /^(whatsapp|facebook|instagram|messenger|linkedin|telegram|youtube|tiktok|官网)/i;

function cleanText(s?: null | string): string {
  if (!s) return '';
  return s
    .replaceAll('&amp;', '&')
    .replaceAll('&quot;', '"')
    .replaceAll('&#39;', "'")
    .replaceAll('&apos;', "'")
    .replaceAll('&lt;', '<')
    .replaceAll('&gt;', '>')
    .replaceAll('&nbsp;', ' ')
    .replaceAll('\uFFFD', '')
    .replaceAll(/&#(\d+);/g, (_, code) => {
      const n = Number(code);
      return Number.isFinite(n) && n > 31 ? String.fromCodePoint(n) : _;
    });
}

const accountName = (id?: number) => {
  const a = accounts.value.find((x) => x.id === id);
  if (!a) return '';
  const pLabel = plat(a).label;
  let owner = a.userName?.trim() || '';
  if (!owner && a.userId != null) {
    owner =
      users.value.find((u) => Number(u.id) === Number(a.userId))?.nickname?.trim() ||
      (myUserId != null && Number(a.userId) === Number(myUserId)
        ? userStore.userInfo?.nickname?.trim() || ''
        : '');
  }
  const raw = (a.name || '').trim();
  if (!owner && raw) {
    const matched = users.value.find(
      (u) => u.nickname?.trim().toLowerCase() === raw.toLowerCase(),
    );
    if (matched?.nickname?.trim()) owner = matched.nickname.trim();
    else if (!GENERIC_ACC_PREFIX.test(raw) && !/^[+\d\s()-]+$/.test(raw)) {
      owner = raw;
    }
  }
  if (!owner) {
    owner = userStore.userInfo?.nickname?.trim() || '';
  }
  return owner ? `${owner} · ${pLabel}` : raw || a.displayPhone || pLabel;
};
const PLATFORM_DOT: Record<string, string> = {
  whatsapp: '#16A34A',
  messenger: '#0071E3',
  instagram: '#DB2777',
  linkedin: '#0A66C2',
  telegram: '#26A5E4',
  web: '#4F46E5',
  youtube: '#DC2626',
  tiktok: '#1D1D1F',
};
const priorityMeta = (p?: number) =>
  PRIORITY_OPTIONS.find((o) => o.value === (p ?? 0));
const statusLabel = (s?: string) =>
  CONVERSATION_STATUS.find((o) => o.value === (s || 'open'))?.label;
const live = ref(false);
const conversations = ref<ChannelWaApi.Conversation[]>([]);
const listLoading = ref(false);

const current = ref<ChannelWaApi.Conversation>();
// 窄屏（小于 1024px）只显示一栏：没选会话时显示列表，选了会话显示聊天，聊天顶部有返回按钮
const narrowMq =
  typeof window === 'undefined'
    ? undefined
    : window.matchMedia('(max-width: 1023px)');
const narrow = ref(!!narrowMq?.matches);
const onNarrow = (e: MediaQueryListEvent) => (narrow.value = e.matches);
narrowMq?.addEventListener('change', onNarrow);
onBeforeUnmount(() => narrowMq?.removeEventListener('change', onNarrow));
function backToList() {
  current.value = undefined;
}
const messages = ref<ChannelWaApi.Message[]>([]);
const chatLoading = ref(false);
const chatBox = ref<HTMLElement>();
/** 内部备注与会话动态，按时间穿插到聊天记录里 */
const events = ref<ChannelWaApi.ConversationEvent[]>([]);
type TimelineItem =
  | {
      at: number;
      ev: ChannelWaApi.ConversationEvent;
      key: string;
      kind: 'event';
    }
  | { at: number; key: string; kind: 'msg'; m: ChannelWaApi.Message };
const toMs = (t?: number | string) =>
  typeof t === 'number' ? t : t ? new Date(t).getTime() : 0;
const timeline = computed<TimelineItem[]>(() =>
  [
    ...messages.value.map((m) => ({
      kind: 'msg' as const,
      m,
      at: toMs(m.messageTime),
      key: `m${m.id}`,
    })),
    // 只显示这批消息时间范围之后、或范围之内的记录，避免翻页前的旧备注堆在最上面
    ...events.value
      .filter(
        (e) =>
          !messages.value.length ||
          toMs(e.createTime) >= toMs(messages.value[0]!.messageTime),
      )
      .map((ev) => ({
        kind: 'event' as const,
        ev,
        at: toMs(ev.createTime),
        key: `e${ev.id}`,
      })),
  ].sort((a, b) => a.at - b.at),
);

/** 平台：WhatsApp 显示号码、可发模板；Facebook / Instagram 只能在客户来信后 24 小时内回复 */
const PLATFORM_META: Record<
  string,
  { avatar: string; color: string; label: string }
> = {
  whatsapp: { label: 'WhatsApp', color: 'green', avatar: '!bg-green-600' },
  messenger: { label: 'Facebook', color: 'blue', avatar: '!bg-blue-600' },
  instagram: { label: 'Instagram', color: 'magenta', avatar: '!bg-pink-600' },
  linkedin: { label: 'LinkedIn', color: 'blue', avatar: '!bg-sky-700' },
  telegram: { label: 'Telegram', color: 'cyan', avatar: '!bg-sky-500' },
  web: { label: '官网IM', color: 'geekblue', avatar: '!bg-indigo-600' },
  youtube: { label: 'YouTube 评论', color: 'red', avatar: '!bg-red-600' },
  tiktok: { label: 'TikTok 评论', color: 'default', avatar: '!bg-gray-900' },
};
const plat = (c?: { platform?: string }) =>
  PLATFORM_META[c?.platform || 'whatsapp'] ?? PLATFORM_META.whatsapp!;
const isWa = (c?: { platform?: string }) =>
  !c?.platform || c.platform === 'whatsapp';
const waAccounts = computed(() => accounts.value.filter((a) => isWa(a)));
/** 扫码接入的号码（WhatsApp 网页版协议）没有模板和 24 小时窗口限制，可以直接发普通消息 */
const isScanAccount = (id?: number) =>
  accounts.value.find((a) => a.id === id)?.authType === 'evolution';

const accountOptions = computed(() => [
  { label: '全部账号', value: undefined as any },
  ...accounts.value.map((a) => ({
    label:
      `${plat(a).label} · ${a.name || ''} ${a.displayPhone || a.phoneNumberId}`.trim(),
    value: a.id,
  })),
]);

let listRequest = 0;
const listLoadError = ref('');
const convPageNo = ref(1);
const convHasMore = ref(false);
const loadingMoreConvs = ref(false);
async function loadConversations(silent = false, append = false) {
  const request = ++listRequest;
  const pageNo = append ? convPageNo.value + 1 : 1;
  if (!silent) {
    listLoading.value = true;
    listLoadError.value = '';
  }
  try {
    const res = await getWaConversationPage({
      pageNo,
      pageSize: 100,
      accountId: accountId.value,
      // 列表里显示 +36706524840，用户照抄搜索时后端按号码片段匹配不到带 + 的写法
      keyword: keyword.value
        ? normalizePhoneKeyword(keyword.value) || undefined
        : undefined,
      unreadOnly: listFilter.value === 'unread' || undefined,
      unreplied: listFilter.value === 'unreplied' || undefined,
      starred: listFilter.value === 'starred' || undefined,
      archived: listFilter.value === 'archived' || undefined,
      team: teamView.value || undefined,
      level: props.level,
      levels: props.levels?.join(',') || undefined,
      group: props.group,
      highPriority: props.highPriority || undefined,
      // 有搜索词时跨所有状态（进行中/待处理/已解决）检索，避免把已解决的旧会话误判为未同步
      status: keyword.value.trim() ? undefined : statusFilter.value || undefined,
    });
    if (request === listRequest) {
      conversations.value = append ? [...conversations.value, ...res.list] : res.list;
      convPageNo.value = pageNo;
      convHasMore.value = res.list.length >= 100 && (res.total ?? 0) > conversations.value.length;
      searchedKeyword.value = (keyword.value || '').trim();
      listLoadError.value = '';
    }
  } catch {
    if (request === listRequest && !silent) {
      listLoadError.value = '会话列表加载失败，请检查网络后重试';
    }
  } finally {
    if (request === listRequest) listLoading.value = false;
  }
}

async function loadMoreConversations() {
  if (loadingMoreConvs.value || !convHasMore.value) return;
  loadingMoreConvs.value = true;
  try {
    await loadConversations(true, true);
  } finally {
    loadingMoreConvs.value = false;
  }
}

async function scrollBottom() {
  await nextTick();
  if (chatBox.value) chatBox.value.scrollTop = chatBox.value.scrollHeight;
}

let openSeq = 0;
async function openConversation(c: ChannelWaApi.Conversation) {
  const seq = ++openSeq;
  current.value = c;
  chatLoading.value = true;
  chatLoadError.value = '';
  // 先清空：加载失败时不能在新客户名下显示上一个会话的消息
  messages.value = [];
  events.value = [];
  try {
    const [loadedMsgs, loadedEvs] = await Promise.all([
      getWaMessages(c.id),
      getWaConversationEvents(c.id).catch(() => []),
    ]);
    if (seq !== openSeq) return;
    messages.value = loadedMsgs;
    events.value = loadedEvs;
    c.unreadCount = 0;
    emit('changed');
    const [freshConv, freshDraft] = await Promise.all([
      getWaConversation(c.id),
      getPendingDraft('whatsapp', c.id, { showErrorMessage: false }).catch(
        () => undefined,
      ),
    ]);
    if (seq !== openSeq) return;
    current.value = freshConv;
    // 已经点过「使用」/「AI 起草」把草稿放进输入框时，不再把同一条待发送草稿重新弹成卡片
    showPendingDraft(freshDraft);
    await scrollBottom();
  } catch {
    if (seq === openSeq) {
      chatLoadError.value = '消息加载失败，请检查网络后重试';
    }
  } finally {
    if (seq === openSeq) chatLoading.value = false;
  }
}

async function retryOpenConversation() {
  if (!current.value) return;
  await openConversation(current.value);
}

const loadingEarlier = ref(false);
/** 加载更早的历史消息（后端支持 beforeId 向前翻页） */
async function loadEarlier() {
  if (!current.value || loadingEarlier.value) return;
  const first = messages.value[0];
  if (!first) return;
  loadingEarlier.value = true;
  const el = chatBox.value;
  const prevHeight = el?.scrollHeight ?? 0;
  const prevTop = el?.scrollTop ?? 0;
  try {
    const older = await getWaMessages(current.value.id, first.id, { showErrorMessage: false });
    if (older.length > 0) {
      messages.value = [...older, ...messages.value];
      await nextTick();
      if (el) el.scrollTop = el.scrollHeight - prevHeight + prevTop;
    } else {
      message.info('没有更早的消息了');
    }
  } catch {
    message.warning('加载更早消息失败，请稍后重试');
  } finally {
    loadingEarlier.value = false;
  }
}

async function refreshCurrent() {
  if (!current.value) return;
  const targetId = current.value.id;
  const seq = openSeq;
  const el = chatBox.value;
  // 只在用户本来就贴着底部时自动滚到底，避免正在往上翻历史时被拽回底部
  const nearBottom = !el || el.scrollHeight - el.scrollTop - el.clientHeight < 150;
  try {
    // 轮询/推送触发的刷新要静默：网络抖动时不能每 10 秒弹一次全局错误
    const [latest, evs] = await Promise.all([
      getWaMessages(targetId, undefined, { showErrorMessage: false }),
      getWaConversationEvents(targetId).catch(() => events.value),
    ]);
    if (seq !== openSeq || current.value?.id !== targetId) return;
    const grew =
      latest.length !== messages.value.length ||
      latest.at(-1)?.status !== messages.value.at(-1)?.status ||
      evs.length !== events.value.length;
    // 后端只返回最近一屏消息：保留用户「加载更早」拉出来的历史，不要每 10 秒被窗口替换掉
    const oldestExisting = messages.value[0]?.id;
    const oldestLatest = latest[0]?.id;
    if (oldestExisting != null && oldestLatest != null && oldestExisting < oldestLatest) {
      const older = messages.value.filter((m) => m.id < oldestLatest);
      messages.value = [...older, ...latest];
    } else {
      messages.value = latest;
    }
    events.value = evs;
    const [freshConv, freshDraft] = await Promise.all([
      getWaConversation(targetId, { showErrorMessage: false }),
      getPendingDraft('whatsapp', targetId, { showErrorMessage: false }).catch(
        () => aiDraft.value,
      ),
    ]);
    if (seq !== openSeq || current.value?.id !== targetId) return;
    current.value = freshConv;
    showPendingDraft(freshDraft);
    if (grew && nearBottom) await scrollBottom();
  } catch {
    // 静默失败：下一轮轮询/推送会重试
  }
}

watch(
  [
    accountId,
    listFilter,
    statusFilter,
    () => props.level,
    () => props.levels?.join(','),
    () => props.group,
    () => props.highPriority,
    () => props.view,
  ],
  () => loadConversations(),
);
watch(
  () => props.accountId,
  (v) => {
    accountId.value = v;
  },
);
// 切换邮箱账号 / 「我的↔团队」后，右侧不能继续显示上一个范围的会话（否则容易在错误数据上操作）
watch([() => props.accountId, () => props.view], () => {
  current.value = undefined;
  messages.value = [];
  events.value = [];
});

let timer: ReturnType<typeof setTimeout> | undefined;
let realtimeTimer: ReturnType<typeof setTimeout> | undefined;
let stopRealtime: (() => void) | undefined;
/** 收到推送：合并 300 毫秒内的多条，刷新列表；是当前会话就刷新消息 */
function onRealtime(e: { channel: string; refId: number }) {
  if (e.channel !== 'whatsapp') return;
  if (realtimeTimer) return;
  realtimeTimer = setTimeout(() => {
    realtimeTimer = undefined;
    loadConversations(true);
    if (current.value) refreshCurrent();
  }, 300);
}
/** 路由缓存（KeepAlive）下，页面被切走时停止后台轮询，避免在 CRM/看板里还在请求会话 */
const viewActive = ref(true);
function schedulePoll() {
  timer = setTimeout(
    () => {
      if (!document.hidden && viewActive.value) {
        loadConversations(true);
        refreshCurrent();
      }
      schedulePoll();
    },
    live.value ? POLL_MS_LIVE : POLL_MS,
  );
}
onActivated(() => {
  viewActive.value = true;
  // 翻译偏好保存在浏览器本地；KeepAlive 切回时重新读取，设置改完不用整页刷新就生效
  syncTranslatePrefs();
  // 切回来先静默刷新一次（缓存期间可能错过推送或变更了 AI 接待开关/话术库）
  void loadConversations(true);
  void refreshCurrent();
  void loadScriptCategories();
  void loadQuick();
  if (current.value?.id) {
    const cid = current.value.id;
    void getPendingDraft('whatsapp', cid, { showErrorMessage: false })
      .then((d) => {
        if (current.value?.id === cid) {
          showPendingDraft(d);
        }
      })
      .catch(() => {});
  }
});
onDeactivated(() => {
  viewActive.value = false;
});
onUnmounted(() => {
  viewActive.value = false;
  if (timer) clearTimeout(timer);
  if (realtimeTimer) clearTimeout(realtimeTimer);
  if (quickSearchTimer) clearTimeout(quickSearchTimer);
  stopRealtime?.();
});
// ===== 买家所在国家与当地时间（每分钟自动刷新） =====
const clockNow = ref(Date.now());
let clockTimer: ReturnType<typeof setInterval> | undefined;
const crmCountryByCustomer = ref<Record<number, string>>({});
const crmCountryByClue = ref<Record<number, string>>({});

async function loadCrmCountryHints() {
  try {
    const [custPage, cluePage] = await Promise.all([
      getCustomerPage({ pageNo: 1, pageSize: 100 } as any).catch(() => ({ list: [] })),
      getCluePage({ pageNo: 1, pageSize: 100 } as any).catch(() => ({ list: [] })),
    ]);
    const cMap: Record<number, string> = {};
    for (const row of (custPage?.list || []) as any[]) {
      if (row?.id && row?.countryCode) cMap[row.id] = row.countryCode;
    }
    crmCountryByCustomer.value = cMap;

    const lMap: Record<number, string> = {};
    for (const row of (cluePage?.list || []) as any[]) {
      if (row?.id && row?.countryCode) lMap[row.id] = row.countryCode;
    }
    crmCountryByClue.value = lMap;
  } catch {
    // 忽略无 CRM 权限时的静默降级
  }
}

function resolveConvCountry(c?: ChannelWaApi.Conversation): string | undefined {
  if (!c || c.group) return undefined;
  if (c.countryCode) return c.countryCode.toUpperCase();
  if (current.value?.id === c.id && customer.value?.countryCode) {
    return customer.value.countryCode.toUpperCase();
  }
  if (c.customerId && crmCountryByCustomer.value[c.customerId]) {
    return crmCountryByCustomer.value[c.customerId];
  }
  if (c.clueId && crmCountryByClue.value[c.clueId]) {
    return crmCountryByClue.value[c.clueId];
  }
  if (isWa(c) && !hiddenNumber(c)) {
    const byWa = countryFromPhoneDigits(c.waId);
    if (byWa) return byWa;
  }
  if (current.value?.id === c.id && messages.value.length) {
    const joined = messages.value
      .filter((m) => m.direction === 1 && m.textBody)
      .map((m) => m.textBody)
      .join('\n');
    const byMsg = extractStructuredLeadFromChat(joined).countryCode;
    if (byMsg) return byMsg;
  }
  return extractStructuredLeadFromChat(c.lastMessagePreview).countryCode;
}

function convLocationClock(c?: ChannelWaApi.Conversation) {
  const code = resolveConvCountry(c);
  if (!code) return undefined;
  const clock = getBuyerLocalClock(code, new Date(clockNow.value));
  const country = countryName(code) || code;
  return {
    code,
    flag: countryFlag(code),
    country,
    time: clock?.time || '',
    isWorkTime: clock?.period === 'day',
    statusText: clock?.period === 'day' ? '工作时间' : '休息时间',
  };
}

/** 断线提示：连续断开 5 秒才显示，避免首次连接 / 瞬时抖动闪一下 */
const liveBannerVisible = ref(false);
let liveDownTimer: ReturnType<typeof setTimeout> | undefined;
watch(live, (connected) => {
  if (liveDownTimer) {
    clearTimeout(liveDownTimer);
    liveDownTimer = undefined;
  }
  if (connected) {
    liveBannerVisible.value = false;
    return;
  }
  liveDownTimer = setTimeout(() => {
    liveBannerVisible.value = !live.value;
  }, 5000);
});

/** 手动立即重连（不等指数退避） */
function reconnectNow() {
  reconnectChannelRealtimeNow();
}

const currentLocationClock = computed(() =>
  current.value ? convLocationClock(current.value) : undefined,
);

// 页面被 KeepAlive 时，从看板/通知再次带 openId 进来不会重新 onMounted：
// 监听 openId 变化直接打开对应会话（TODAY-02：点了「接手」却停在空态）
watch(
  () => props.openId,
  async (id) => {
    if (!id || current.value?.id === id) return;
    try {
      await openConversation(await getWaConversation(id));
    } catch {
      // 会话已被删除 / 无权限：保持当前页面，不弹错
    }
  },
);

onMounted(async () => {
  clockTimer = setInterval(() => {
    clockNow.value = Date.now();
  }, 60_000);

  // 实时订阅/轮询必须在最前面：后面任何一次 await 抛错都不能把订阅整段跳过，
  // 否则 live 永远是 false（提示条常驻）且轮询兜底也不会启动
  stopRealtime = onChannelRealtime(onRealtime, (v) => (live.value = v));
  schedulePoll();

  void loadCrmCountryHints();
  try {
    if (props.initialAccounts) {
      // 会话页已加载过：直接用父级数据，少 2 个重复请求、列表提前渲染
      accounts.value = props.initialAccounts;
      users.value = (props.initialUsers ?? []) as { id?: number; nickname: string }[];
    } else {
      [accounts.value, users.value] = await Promise.all([
        getWaAccountList(),
        getSimpleUserList().catch(() => [] as { id?: number; nickname: string }[]),
      ]);
    }
  } finally {
    accountsLoading.value = false;
  }
  await loadConversations(); // 没有自己的号码也可能有同事转交过来的会话
  void loadBatchAiStatus();
  // 从工作报告或 CRM 追单话术跳转过来时，直接打开指定会话并可预填 AI 追单话术
  const cid = props.openId || Number(route.query.conversationId);
  if (cid) {
    await openConversation(await getWaConversation(cid));
  } else if (route.query.customerId) {
    await handleCustomerQuickContact(Number(route.query.customerId));
  }
  try {
    const imPrefill = sessionStorage.getItem('cgch_ai_im_prefill');
    if (imPrefill) {
      sessionStorage.removeItem('cgch_ai_im_prefill');
      text.value = imPrefill;
    }
  } catch {
    // ignore
  }
});
// 会话页是 KeepAlive 的：从 CRM 客户资料「发消息 / 联系」再次带 ?customerId= 进来时 onMounted 不会重跑，
// 监听路由参数变化；有会话直接打开，没有会话则按客户资料预填「发起新对话」弹窗走号码校验。
watch(
  () => route.query.customerId,
  (raw) => {
    const targetCustId = Number(raw);
    if (targetCustId) void handleCustomerQuickContact(targetCustId);
  },
);
onBeforeUnmount(() => {
  if (timer) clearTimeout(timer);
  if (realtimeTimer) {
    clearTimeout(realtimeTimer);
    realtimeTimer = undefined;
  }
  if (clockTimer) clearInterval(clockTimer);
  if (liveDownTimer) {
    clearTimeout(liveDownTimer);
    liveDownTimer = undefined;
  }
  stopRealtime?.();
});

// ===== 一键将当前会话中的买家信息智能提取并收录为正式客户 =====
const capturingCustomer = ref(false);
const SOURCE_BY_PLATFORM: Record<string, number> = {
  whatsapp: 11,
  messenger: 15,
  instagram: 16,
  web: 17,
  youtube: 18,
  tiktok: 19,
};

async function handleCaptureToCustomer() {
  const c = current.value;
  if (!c || c.group || capturingCustomer.value) return;
  capturingCustomer.value = true;
  try {
    // 优先走后端全链路提取+线索晋升+会话绑定接口
    let capturedId: null | number = null;
    try {
      capturedId = await captureWaConversationCustomer(c.id);
    } catch {
      capturedId = null;
    }

    // 若线上后端尚未更新接口，则在前端直接解析消息正文完成建档/立项兜底
    if (!capturedId) {
      const inboundText = messages.value
        .filter((m) => m.direction === 1 && m.textBody)
        .map((m) => m.textBody)
        .join('\n');
      const parsed = extractStructuredLeadFromChat(
        inboundText || c.lastMessagePreview || '',
      );
      if (c.clueId) {
        await transformClue(c.clueId);
        const clueDetail = await requestClient
          .get<any>(`/crm/clue/get?id=${c.clueId}`)
          .catch(() => null);
        capturedId = clueDetail?.customerId ?? null;
        if (capturedId) {
          await updateCustomerStage(capturedId, 1).catch(() => {});
        }
      } else {
        const waPhone =
          isWa(c) && !hiddenNumber(c) ? `+${c.waId}` : parsed.phone;
        const prodQty = [parsed.product, parsed.quantity]
          .filter(Boolean)
          .join(' · ');
        const remarkText = serializeDealBoard({
          currency: 'USD',
          productQty: prodQty,
          quoteTerms: '',
          sampleInfo: '',
          note: parsed.requirements
            ? `采购要求：${parsed.requirements}`
            : (inboundText || c.lastMessagePreview || '').slice(0, 300),
        });
        capturedId = await createCustomer({
          name: parsed.name || c.remarkName || c.profileName || contact(c),
          companyName: parsed.company || undefined,
          countryCode: parsed.countryCode || resolveConvCountry(c),
          email: parsed.email || undefined,
          whatsapp: waPhone || undefined,
          mobile: waPhone || undefined,
          stage: 1,
          source: SOURCE_BY_PLATFORM[c.platform || 'whatsapp'] ?? 11,
          ownerUserId: c.handlerUserId || myUserId || 1,
          aiHosted: true,
          remark: remarkText,
        } as any);
      }
    }

    if (capturedId) {
      const refreshed = await getWaConversation(c.id).catch(() => c);
      refreshed.customerId = refreshed.customerId || capturedId;
      current.value = refreshed;
      const item = conversations.value.find((x) => x.id === c.id);
      if (item) {
        item.customerId = capturedId;
      }
      void loadCrmCountryHints();
      void loadConversations(true);
      message.success('已智能提取买家信息并收录至「新询盘」客户');
    } else {
      message.warning('未能从会话中识别到可建档的买家信息');
    }
  } finally {
    capturingCustomer.value = false;
  }
}

// ===== 客户阶段：会话关联了客户时，在顶部直接推进阶段 =====
const customerStage = ref<number>();
const customerTags = ref<number[]>([]);
const customerGroup = ref<number>();
/** 右侧客户信息栏用到的客户字段 */
interface PanelCustomer {
  id?: number;
  name?: string;
  level?: number;
  levels?: number[];
  group?: boolean;
  highPriority?: boolean;
  countryCode?: string;
  email?: string;
  mobile?: string;
  whatsapp?: string;
  demandProduct?: string;
  remark?: string;
  ownerUserId?: number;
  contactNextTime?: number | string;
  contactLastTime?: number | string;
  contactLastContent?: string;
  ownerUserName?: string;
  companyName?: string;
}
const customer = ref<PanelCustomer>();
const customerBoard = computed(() => parseDealBoard(customer.value?.remark));
const customerClock = computed(() =>
  getBuyerLocalClock(customer.value?.countryCode),
);
const imBoardOpen = ref(false);
const imBoardSaving = ref(false);
const imBoardForm = reactive({
  currency: 'USD' as CurrencyCode,
  amount: undefined as number | undefined,
  productQty: '',
  demandProductIds: [] as number[],
  quoteTerms: '',
  sampleInfo: '',
});
function openImBoardEdit(open: boolean) {
  imBoardOpen.value = open;
  if (open && customer.value) {
    const b = parseDealBoard(customer.value.remark);
    imBoardForm.currency = b.currency || 'USD';
    imBoardForm.amount = b.amount;
    imBoardForm.productQty = (customer.value as any).demandProduct || b.productQty || '';
    imBoardForm.demandProductIds = Array.isArray((customer.value as any).demandProductIds)
      ? [...(customer.value as any).demandProductIds]
      : [];
    imBoardForm.quoteTerms = b.quoteTerms || '';
    imBoardForm.sampleInfo = b.sampleInfo || '';
  }
}
async function saveImBoard() {
  if (!customer.value?.id) return;
  imBoardSaving.value = true;
  try {
    const prevIds: number[] = Array.isArray((customer.value as any).demandProductIds)
      ? (customer.value as any).demandProductIds
      : [];
    const nextIds = [...imBoardForm.demandProductIds];
    const resolvedProductText =
      nextIds.length > 0
        ? resolveDemandProductNames(nextIds).join('、')
        : prevIds.length > 0
          ? ''
          : imBoardForm.productQty;
    (customer.value as any).demandProductIds = nextIds;
    await saveCustomerDealBoard(customer.value as any, {
      currency: imBoardForm.currency,
      amount: imBoardForm.amount ?? undefined,
      productQty: resolvedProductText,
      quoteTerms: imBoardForm.quoteTerms,
      sampleInfo: imBoardForm.sampleInfo,
    });
    imBoardOpen.value = false;
    message.success('已同步至客户资料');
  } finally {
    imBoardSaving.value = false;
  }
}
/** 客户阶段进度条：已走过的阶段标蓝，点击可直接改阶段 */
const stageSteps = computed(() =>
  stageOptions().map((o) => ({
    label: String(o.label),
    value: Number(o.value),
    done: (customerStage.value ?? 0) >= Number(o.value),
    on: customerStage.value === Number(o.value),
  })),
);
const tagOptions = ref<CgchCrmApi.TreeNode[]>([]);
const groupOptions = ref<CgchCrmApi.TreeNode[]>([]);
const tagName = (id: number) => tagOptions.value.find((t) => t.id === id)?.name;
watch(
  () => current.value?.customerId,
  async (id) => {
    customerStage.value = undefined;
    customerTags.value = [];
    customerGroup.value = undefined;
    customer.value = undefined;
    if (!id) return;
    try {
      const c = await requestClient.get<
        PanelCustomer & { groupId?: number; stage?: number; tagIds?: number[] }
      >(`/crm/customer/get?id=${id}`);
      if (current.value?.customerId !== id) return;
      customer.value = c ?? undefined;
      customerStage.value = c?.stage;
      customerTags.value = c?.tagIds ?? [];
      customerGroup.value = c?.groupId ?? undefined;
      if (!tagOptions.value.length) {
        [tagOptions.value, groupOptions.value] = await Promise.all([
          getTagList().catch(() => []),
          getCustomerGroupList().catch(() => []),
        ]);
      }
    } catch {
      // 没有查看这个客户的权限时不显示阶段
    }
  },
);
const tagEditOpen = ref(false);
const tagDraft = ref<number[]>([]);
const groupDraft = ref<number>();
function openTagEdit(v: boolean) {
  tagEditOpen.value = v;
  if (v) {
    tagDraft.value = [...customerTags.value];
    groupDraft.value = customerGroup.value;
  }
}
const levelSaving = ref(false);
const CUSTOMER_LEVELS = [
  { value: 1, label: 'A' },
  { value: 2, label: 'B' },
  { value: 3, label: 'C' },
  { value: 4, label: 'D' },
];
async function setCustomerLevel(lvl: number) {
  if (!customer.value?.id || levelSaving.value || readOnly.value) return;
  const next = customer.value.level === lvl ? undefined : lvl;
  const prev = customer.value.level;
  levelSaving.value = true;
  customer.value.level = next;
  if (current.value) current.value.customerLevel = next;
  const row = conversations.value.find((c) => c.id === current.value?.id);
  if (row) row.customerLevel = next;
  try {
    await updateCustomer(
      buildSafeCustomerPayload(customer.value, { level: next }) as any,
    );
    message.success(next ? `已标记为 ${levelLabel(next)}` : '已清除客户等级');
  } catch {
    customer.value.level = prev;
    if (current.value) current.value.customerLevel = prev;
    if (row) row.customerLevel = prev;
  } finally {
    levelSaving.value = false;
  }
}

async function saveTags() {
  const id = current.value?.customerId;
  if (!id) return;
  await updateCustomerTags(id, tagDraft.value, groupDraft.value);
  customerTags.value = [...tagDraft.value];
  customerGroup.value = groupDraft.value;
  tagEditOpen.value = false;
  message.success('已保存客户标签');
}

// ===== 写跟进：记下这次沟通并约下次联系时间 =====
const followOpen = ref(false);
const followSaving = ref(false);
const followForm = ref<{ content: string; days: number }>({
  content: '',
  days: 3,
});
const FOLLOW_DAYS = [
  { label: '明天', value: 1 },
  { label: '3 天后', value: 3 },
  { label: '一周后', value: 7 },
  { label: '两周后', value: 14 },
];
function openFollow() {
  followForm.value = { content: '', days: 3 };
  followOpen.value = true;
}
async function saveFollow() {
  const id = current.value?.customerId;
  if (!id) return;
  if (!followForm.value.content.trim()) {
    message.warning('请填写跟进内容');
    return;
  }
  followSaving.value = true;
  try {
    const next = new Date();
    next.setDate(next.getDate() + followForm.value.days);
    next.setHours(10, 0, 0, 0);
    await requestClient.post('/crm/follow-up-record/create', {
      bizType: 2,
      bizId: id,
      type: isWa(current.value) ? 5 : 4,
      content: followForm.value.content.trim(),
      nextTime: next.getTime(),
      businessIds: [],
      contactIds: [],
      picUrls: [],
      fileUrls: [],
    });
    customer.value = {
      ...customer.value,
      contactLastContent: followForm.value.content.trim(),
      contactLastTime: Date.now(),
      contactNextTime: next.getTime(),
    };
    followOpen.value = false;
    message.success('已记录跟进');
  } finally {
    followSaving.value = false;
  }
}

async function changeStage(v: number) {
  const id = current.value?.customerId;
  if (!id || v === customerStage.value) return;
  await requestClient.put(`/crm/customer/update-stage?id=${id}&stage=${v}`);
  customerStage.value = v;
  message.success(`客户阶段已改为「${stageLabel(v)}」`);
}

// ===== 会话的 AI 自动回复开关 =====
const aiSaving = ref(false);
/** 当前客户是否已在发送黑名单（拉黑）：AI 不自动回复、外发被拦截 */
const currentSuppressed = computed(() => Boolean(current.value?.suppressed));
const aiReplyLabel = computed(() =>
  current.value?.group ? 'AI 自动回复这个群' : 'AI 自动回复此会话',
);
async function toggleConversationAi(on: boolean) {
  const c = current.value;
  if (!c || !isWa(c) || readOnly.value || aiSaving.value) return;
  const blocked = aiToggleBlockedMessage(currentSuppressed.value);
  if (on && blocked) {
    message.warning(blocked);
    return;
  }
  aiSaving.value = true;
  try {
    const save = c.group ? setWaGroupAi : setWaPrivateAi;
    await save(c.id, on);
    if (current.value?.id === c.id) current.value.aiEnabled = on;
    const row = conversations.value.find((x) => x.id === c.id);
    if (row) row.aiEnabled = on;
    // 关闭本会话 AI 托管：立即收起自动生成的草稿卡片（手动点击「AI 起草」产生的卡片除外）
    if (!on && aiDraft.value && !aiDraftManual.value) {
      const pending = aiDraft.value;
      aiDraft.value = undefined;
      void closeDraft(pending.id, false, { showErrorMessage: false }).catch(() => {});
    }
    message.success(
      on
        ? '已开启：AI 会按「AI 接待设置」处理此会话'
        : '已关闭此会话的 AI 自动回复',
    );
    void loadBatchAiStatus();
  } finally {
    aiSaving.value = false;
  }
}

// ===== 会话板块顶部：一键开启/关闭所有对话的 AI 托管 =====
const batchAiStatus = ref<{
  allEnabled: boolean;
  enabledCount: number;
  totalCount: number;
}>({ allEnabled: false, enabledCount: 0, totalCount: 0 });
const batchAiSaving = ref(false);
const batchAiPopOpen = ref(false);
const batchAiAllOn = computed(
  () =>
    batchAiStatus.value.totalCount > 0 && batchAiStatus.value.allEnabled,
);
const batchAiTooltip = computed(() => {
  const { totalCount, enabledCount } = batchAiStatus.value;
  if (!totalCount) return '当前暂无可托管的对话';
  return `当前 ${enabledCount}/${totalCount} 个对话已开启 AI 托管`;
});
const batchAiScopeLabel = computed(() =>
  accountId.value ? '当前渠道账号' : '当前全部对话',
);
async function loadBatchAiStatus() {
  if (props.view === 'team') return;
  try {
    const res = await getWaBatchAiStatus(accountId.value);
    if (res) {
      batchAiStatus.value = {
        totalCount: Number(res.totalCount) || 0,
        enabledCount: Number(res.enabledCount) || 0,
        allEnabled: Boolean(res.allEnabled),
      };
    }
  } catch {
    // 忽略状态拉取失败，不影响主会话列表
  }
}
/** AUD-18：点「全AI托管」开关本体也要弹确认卡（原来只有点旁边文字才弹） */
function requestBatchAiConfirm() {
  if (batchAiStatus.value.totalCount === 0 || batchAiSaving.value) return;
  if (!batchAiPopOpen.value) batchAiPopOpen.value = true;
}

async function toggleBatchAi(on: boolean) {
  if (batchAiSaving.value || props.view === 'team') return;
  batchAiSaving.value = true;
  try {
    const res = await setWaBatchAi(on, accountId.value);
    batchAiPopOpen.value = false;
    const total = Number(res?.totalCount ?? batchAiStatus.value.totalCount);
    batchAiStatus.value = {
      totalCount: total,
      enabledCount: on ? total : 0,
      allEnabled: on && total > 0,
    };
    for (const row of conversations.value) {
      row.aiEnabled = on;
    }
    if (current.value) {
      current.value.aiEnabled = on;
    }
    // 一键关闭 AI 托管：立即收起自动生成的草稿卡片（手动点击「AI 起草」产生的卡片除外）
    if (!on && aiDraft.value && !aiDraftManual.value) {
      const pending = aiDraft.value;
      aiDraft.value = undefined;
      void closeDraft(pending.id, false, { showErrorMessage: false }).catch(() => {});
    }
    message.success(
      on
        ? `已一键开启全部 ${total} 个对话的 AI 托管`
        : `已一键关闭全部 ${total} 个对话的 AI 托管`,
    );
  } catch {
    message.error('批量切换 AI 托管失败，请稍后重试');
  } finally {
    batchAiSaving.value = false;
  }
}
watch(accountId, () => {
  void loadBatchAiStatus();
});

// ===== 公开给团队：负责人或管理员开关；同事查看公开的会话时只能看、写内部备注 =====
const readOnly = computed(() => current.value?.canHandle === false);
const teamPublicSaving = ref(false);
async function toggleTeamPublic(on: boolean) {
  const c = current.value;
  if (!c || readOnly.value) return;
  teamPublicSaving.value = true;
  try {
    await setWaTeamPublic(c.id, on);
    c.teamPublic = on;
    const row = conversations.value.find((x) => x.id === c.id);
    if (row) row.teamPublic = on;
    message.success(
      on
        ? '已公开给团队：本公司成员可在「团队会话」里查看（不能回复客户）'
        : '已取消公开，团队成员不再能看到',
    );
  } finally {
    teamPublicSaving.value = false;
  }
}

// ===== 会话整理：收藏、归档、备注名、转交 =====
let starBusy = false;
async function toggleStar(c: ChannelWaApi.Conversation) {
  if (starBusy) return;
  starBusy = true;
  try {
    await starWaConversation(c.id, !c.starred);
    c.starred = !c.starred;
    if (current.value?.id === c.id) current.value.starred = c.starred;
    await loadConversations(true);
  } catch {
    // 失败提示由全局拦截器负责，状态保持原值
  } finally {
    starBusy = false;
  }
}
async function toggleArchive(c: ChannelWaApi.Conversation) {
  await archiveWaConversation(c.id, !c.archived);
  message.success(
    c.archived ? '已移出归档' : '已归档，客户再发消息时会自动回到列表',
  );
  if (current.value?.id === c.id) current.value = undefined;
  await loadConversations(true);
}
const remarkOpen = ref(false);
const remarkText = ref('');
function openRemark() {
  remarkText.value = cleanText(current.value?.remarkName);
  remarkOpen.value = true;
}
const remarkSaving = ref(false);
async function saveRemark() {
  if (!current.value || remarkSaving.value) return;
  remarkSaving.value = true;
  try {
    await remarkWaConversation(current.value.id, remarkText.value.trim());
    current.value.remarkName = remarkText.value.trim() || undefined;
    remarkOpen.value = false;
    await loadConversations(true);
  } finally {
    remarkSaving.value = false;
  }
}
const groupOpen = ref(false);
const groupSending = ref(false);
const groupForm = reactive({
  accountId: undefined as number | undefined,
  subject: '',
});
const groupMembers = ref<{ name?: string; phone: string }[]>([]);
const memberCountry = ref('+86');
const memberPhone = ref('');
/** 只有扫码接入（Evolution）的号码能建群 */
const evolutionAccounts = computed(() =>
  waAccounts.value.filter((x) => x.authType === 'evolution'),
);
/** 改名的标题：只影响本系统里的会话显示名，不会改 CRM 客户资料（AUD-10） */
const remarkTitle = computed(() =>
  current.value?.group ? '设置群聊备注名' : '设置会话备注名',
);

// ===== 成员选择器（从联系人 / 从会话） =====
const pickerOpen = ref(false);
const pickerMode = ref<'contacts' | 'conversations'>('contacts');
const pickerKeyword = ref('');
const pickerLoading = ref(false);
const pickerRows = ref<{ name: string; phone: string }[]>([]);
const pickedPhones = ref<string[]>([]);

function onNewMenu({ key }: { key: number | string }) {
  if (key === 'group') openGroup();
  else openNewChat();
}

function openGroup() {
  groupForm.accountId = evolutionAccounts.value[0]?.id;
  groupForm.subject = '';
  groupMembers.value = [];
  memberPhone.value = '';
  groupOpen.value = true;
}

function addMember(code: string, phone: string) {
  const digits = phoneDigits(code, phone);
  if (digits.length < 8 || digits.length > 15) {
    message.warning('请填写正确的电话号码（含国家/地区码）');
    return;
  }
  if (groupMembers.value.some((m) => m.phone === digits)) {
    message.info('该号码已在成员列表里');
    return;
  }
  if (groupMembers.value.length >= GROUP_MAX_MEMBERS) {
    message.warning(`一个群最多 ${GROUP_MAX_MEMBERS} 位成员`);
    return;
  }
  groupMembers.value = [...groupMembers.value, { phone: digits }];
}

function addManualMember() {
  if (!memberPhone.value.trim()) {
    message.warning('请输入电话号码');
    return;
  }
  addMember(memberCountry.value, memberPhone.value);
  memberPhone.value = '';
}

function removeMember(phone: string) {
  groupMembers.value = groupMembers.value.filter((m) => m.phone !== phone);
}

async function openPicker(mode: 'contacts' | 'conversations') {
  pickerMode.value = mode;
  pickerKeyword.value = '';
  pickedPhones.value = [];
  pickerRows.value = [];
  pickerOpen.value = true;
  await loadPicker();
}

async function loadPicker() {
  pickerLoading.value = true;
  try {
    if (pickerMode.value === 'contacts') {
      const res = await getCustomerPage({
        pageNo: 1,
        pageSize: 50,
        keyword: pickerKeyword.value.trim() || undefined,
      } as any);
      pickerRows.value = (res.list || [])
        .map((c) => ({
          name: c.name || '',
          phone: String(c.mobile || '').replaceAll(/\D/g, ''),
        }))
        .filter((x) => x.phone.length >= 8);
    } else {
      const res = await getWaConversationPage({
        pageNo: 1,
        pageSize: 100,
        keyword: pickerKeyword.value.trim() || undefined,
      });
      pickerRows.value = (res.list || [])
        .filter((c) => !c.group)
        .map((c) => ({
          name: c.remarkName || c.profileName || '',
          phone: String(c.waId || '').replaceAll(/\D/g, ''),
        }))
        .filter((x) => x.phone.length >= 8);
    }
  } finally {
    pickerLoading.value = false;
  }
}

function togglePick(phone: string) {
  pickedPhones.value = pickedPhones.value.includes(phone)
    ? pickedPhones.value.filter((x) => x !== phone)
    : [...pickedPhones.value, phone];
}

function confirmPick() {
  for (const phone of pickedPhones.value) {
    if (!groupMembers.value.some((m) => m.phone === phone)) {
      groupMembers.value = [...groupMembers.value, { phone }];
    }
  }
  pickerOpen.value = false;
}

async function sendGroup() {
  if (!groupForm.accountId) {
    message.warning('请选择用于建群的号码');
    return;
  }
  if (!groupForm.subject.trim()) {
    message.warning('请填写群名称');
    return;
  }
  if (groupMembers.value.length === 0) {
    message.warning('请至少添加一位成员');
    return;
  }
  groupSending.value = true;
  try {
    const id = await createWaGroup({
      accountId: groupForm.accountId,
      subject: groupForm.subject.trim(),
      participants: groupMembers.value.map((m) => m.phone),
    });
    groupOpen.value = false;
    await loadConversations(true);
    const conv = conversations.value.find((x) => x.id === id);
    // 必须走统一打开流程：清空上一个会话的消息并加载新群消息，避免串消息/发错群
    if (conv) {
      await openConversation(conv);
    }
    message.success('群已建好，可以开始说话了');
  } finally {
    groupSending.value = false;
  }
}


const { aiHealth } = useTenantAiStatus();

const transferOpen = ref(false);
const transferTo = ref<number>();
const transferWithAiSummary = ref(true);
const transferSubmitting = ref(false);
const users = ref<{ id?: number; nickname: string }[]>([]);
async function openTransfer() {
  transferTo.value = undefined;
  transferWithAiSummary.value = Boolean(aiHealth.value.configured && messages.value.length >= 2);
  transferOpen.value = true;
  if (users.value.length === 0) users.value = await getSimpleUserList();
}
async function doTransfer() {
  if (!current.value || !transferTo.value) {
    message.warning('请选择同事');
    return;
  }
  transferSubmitting.value = true;
  try {
    if (transferWithAiSummary.value && aiHealth.value.configured && messages.value.length >= 2) {
      try {
        const sum = await assistSummarize({
          channel: 'whatsapp',
          refId: current.value.id,
          customerId: current.value.customerId,
        });
        if (sum?.handoffNote) {
          await addWaConversationNote(
            current.value.id,
            `📋 [AI 交接便利贴]\n${sum.handoffNote}`,
          );
        }
      } catch {
        // AI 交接卡生成超时或失败时不阻塞正常转交
      }
    }
    await transferWaConversation(current.value.id, transferTo.value);
    message.success(
      transferWithAiSummary.value && aiHealth.value.configured
        ? '已转交并附上 3 行 AI 交接便利贴'
        : '已转交，对方会在会话列表里看到',
    );
    transferOpen.value = false;
    current.value = undefined;
    await loadConversations(true);
  } finally {
    transferSubmitting.value = false;
  }
}
// ===== 会话状态、优先级（参考 Chatwoot） =====
const statusSaving = ref(false);
async function setStatus(st: ChannelWaApi.ConversationStatus) {
  if (!current.value || statusSaving.value) return;
  statusSaving.value = true;
  try {
    await setWaConversationStatus(current.value.id, st);
  message.success(
    st === 'resolved'
      ? '已标记为已解决，客户再来消息时会自动回到进行中'
      : st === 'pending'
        ? '已标记为待处理'
        : '已重新打开',
  );
    current.value.status = st;
    await Promise.all([refreshCurrent(), loadConversations(true)]);
    emit('changed');
  } finally {
    statusSaving.value = false;
  }
}
const prioritySaving = ref(false);
async function setPriority(p: number) {
  if (!current.value || prioritySaving.value) return;
  prioritySaving.value = true;
  try {
    await setWaConversationPriority(current.value.id, p);
    current.value.priority = p;
    await Promise.all([refreshCurrent(), loadConversations(true)]);
  } finally {
    prioritySaving.value = false;
  }
}

function onMenu(key: string) {
  if (!current.value) return;
  if (key === 'star') toggleStar(current.value);
  else if (key === 'archive') toggleArchive(current.value);
  else if (key === 'remark') openRemark();
  else if (key === 'transfer') openTransfer();
  else if (key === 'team-public') toggleTeamPublic(!current.value.teamPublic);
}

// ===== 话术库与右侧栏（客户资料 / 话术库 / AI 记忆） =====
const inspectorTab = ref<'memory' | 'profile' | 'scripts'>('profile');
const ScriptDropdownVNodes = defineComponent({
  props: { vnodes: { type: Object, required: true } },
  render() {
    return this.vnodes;
  },
});

const { hasAccessByCodes: hasImAccess } = useAccess();
const canManageEnterpriseScripts = computed(() =>
  hasImAccess(['channel:quick-reply:manage']),
);
const scriptModalRef = ref<InstanceType<typeof ImScriptLibraryModal>>();
const scriptCatDropdownOpen = ref(false);
const memoryPanelRef = ref<InstanceType<typeof ImMemoryPanel>>();
const quickOpen = ref(false);
const quickLoading = ref(false);
const quickKeyword = ref('');
const scriptCatFilter = ref<'all' | 'uncategorized' | number>('all');
const scriptCategories = ref<QuickReplyApi.Category[]>([]);
const scriptTotalCount = ref(0);
const scriptUncatCount = ref(0);
const quickList = ref<QuickReplyApi.Item[]>([]);
/** 话术列表加载失败时的错误态：保留上次结果并允许重试，不伪装成「暂无匹配话术」 */
const quickError = ref('');
const pendingAttachments = ref<PendingComposeAttachment[]>([]);
const attachmentErrors = ref<Record<string, string>>({});

/**
 * 当前分类筛选值是否仍有对应选项：
 * 分类被删 / 分类接口失败 / 「未分类」没有数据时回退到「全部」，避免 Select 回显原始数字 ID 或 uncategorized。
 */
function ensureScriptCatFilterVisible() {
  if (scriptCatFilter.value === 'all') return;
  const available =
    scriptCatFilter.value === 'uncategorized'
      ? scriptUncatCount.value > 0
      : scriptCategories.value.some((c) => c.id === scriptCatFilter.value);
  if (!available) scriptCatFilter.value = 'all';
}

let scriptCatSeq = 0;
async function loadScriptCategories() {
  const seq = ++scriptCatSeq;
  try {
    const res = await getQuickReplyCategories();
    // 仅最后一次请求可写分类/计数/筛选回退，避免慢响应覆盖新结果
    if (seq !== scriptCatSeq) return;
    scriptCategories.value = res?.categories ?? [];
    scriptTotalCount.value = res?.totalCount ?? 0;
    scriptUncatCount.value = res?.uncategorizedCount ?? 0;
    // 分类在设置页/他人操作中被删，或「未分类」已无数据 → 回退到全部分类，
    // 避免选择框显示原始数字/uncategorized 而列表为空
    ensureScriptCatFilterVisible();
  } catch {
    if (seq !== scriptCatSeq) return;
    // 分类接口失败：保留上一次成功加载的分类/计数（若有），避免清空后 Select 回显数字 ID；
    // 若当前筛选值不在保留的列表里（或从未加载成功），回退到「全部」且不触发额外请求
    ensureScriptCatFilterVisible();
  }
}

let quickReqSeq = 0;
let quickSearchTimer: ReturnType<typeof setTimeout> | undefined;
async function loadQuick() {
  clearTimeout(quickSearchTimer);
  const seq = ++quickReqSeq;
  quickLoading.value = true;
  quickError.value = '';
  try {
    const query: QuickReplyApi.ListQuery = {
      keyword: quickKeyword.value.trim() || undefined,
    };
    if (scriptCatFilter.value === 'uncategorized') {
      query.uncategorized = true;
    } else if (typeof scriptCatFilter.value === 'number') {
      query.categoryId = scriptCatFilter.value;
    }
    const res = await getQuickReplies(query);
    if (seq === quickReqSeq) {
      quickList.value = res;
      quickError.value = '';
    }
  } catch {
    if (seq === quickReqSeq) {
      // 保留上次成功结果并展示明确错误态（含重试入口）；不要把加载失败当成空结果
      quickError.value = quickList.value.length
        ? '话术加载失败，以下为上次结果，请重试'
        : '话术加载失败，请稍后重试';
      message.error('话术加载失败，请稍后重试');
    }
  } finally {
    if (seq === quickReqSeq) quickLoading.value = false;
  }
}

watch(quickOpen, (v) => {
  if (v) {
    void loadScriptCategories();
    void loadQuick();
  }
});
watch(inspectorTab, (tab) => {
  if (tab === 'scripts') {
    void loadScriptCategories();
    void loadQuick();
  } else if (tab === 'memory') {
    void memoryPanelRef.value?.reload();
  }
});
watch(scriptCatFilter, () => {
  quickError.value = '';
  void loadQuick();
});
// 输入即搜（250ms 防抖）：回车/放大镜/点 X 走 @search 立即触发；普通输入与键盘退格清空也会自动筛选
watch(quickKeyword, () => {
  // 用户输入/清空时立即清掉旧错误态，再防抖发起新请求
  quickError.value = '';
  clearTimeout(quickSearchTimer);
  quickSearchTimer = setTimeout(() => void loadQuick(), 250);
});

const scriptCatOptions = computed(() => [
  {
    label: scriptTotalCount.value
      ? `全部分类 (${scriptTotalCount.value})`
      : '全部分类',
    value: 'all',
  },
  ...scriptCategories.value
    .filter((c) => c.id != null)
    .map((c) => ({
      label: `${c.name} (${c.count ?? 0})`,
      value: c.id!,
    })),
  ...(scriptUncatCount.value > 0
    ? [{ label: `未分类 (${scriptUncatCount.value})`, value: 'uncategorized' }]
    : []),
]);

function scriptCatName(categoryId?: null | number) {
  if (!categoryId) return '';
  return scriptCategories.value.find((c) => c.id === categoryId)?.name || '';
}

function resolveCustomerSalutation(): string {
  if (!current.value) return '';
  return cleanText(
    customer.value?.name ||
      current.value.customerName ||
      current.value.remarkName ||
      current.value.profileName ||
      '',
  );
}

function quickBody(q: QuickReplyApi.Item) {
  let out = renderScriptContent(q.content, resolveCustomerSalutation());
  const comp = cleanText(customer.value?.companyName || '');
  const prod = cleanText(customer.value?.demandProduct || '');
  if (comp) out = out.replace(/\{company\}/gi, comp);
  if (prod) out = out.replace(/\{product\}/gi, prod);
  return out;
}

function canEditScript(q: QuickReplyApi.Item) {
  return q.scope === 'personal' || canManageEnterpriseScripts.value;
}

function canEditScriptCategory(catId?: number) {
  if (!catId) return false;
  if (canManageEnterpriseScripts.value) return true;
  const cat = scriptCategories.value.find((c) => c.id === catId);
  return Boolean(cat?.creator && String(cat.creator) === String(userStore.userInfo?.id ?? ''));
}

function currentDefaultScriptCategoryId(): number | undefined {
  return typeof scriptCatFilter.value === 'number'
    ? scriptCatFilter.value
    : undefined;
}

async function reloadScriptLibrary() {
  await Promise.all([loadScriptCategories(), loadQuick()]);
}

async function copyQuickContent(q: QuickReplyApi.Item) {
  const txt = quickBody(q);
  try {
    await navigator.clipboard.writeText(txt);
    message.success('已复制话术正文');
  } catch {
    message.warning('复制失败，请点击编辑手动复制');
  }
}

function handleDeleteQuick(q: QuickReplyApi.Item) {
  if (!q.id) return;
  Modal.confirm({
    title: `确定删除话术「${q.title}」吗？`,
    okText: '删除',
    okType: 'danger',
    cancelText: '取消',
    onOk: async () => {
      await deleteQuickReply(q.id!);
      message.success('已删除话术');
      await reloadScriptLibrary();
    },
  });
}

function handleDeleteScriptCategory(cat: QuickReplyApi.Category) {
  if (!cat.id) return;
  Modal.confirm({
    title: `确定删除分类「${cat.name}」吗？`,
    content: '删除后该分类下的已有话术会保留并归入未分类，不会丢失。',
    okText: '删除',
    okType: 'danger',
    cancelText: '取消',
    onOk: async () => {
      await deleteQuickReplyCategory(cat.id!);
      if (scriptCatFilter.value === cat.id) scriptCatFilter.value = 'all';
      message.success('已删除分类');
      await reloadScriptLibrary();
    },
  });
}

async function openSaveMessageToScript(m: ChannelWaApi.Message) {
  const bodyText = msgCopyText(m).trim();
  const attachments: QuickReplyApi.Attachment[] = [];
  if (!m.fileUrl && m.mediaId && m.id) {
    try {
      const res = await getWaMedia(m.id);
      if (res?.fileUrl) {
        m.fileUrl = res.fileUrl;
        m.fileSize = res.fileSize;
        m.mimeType = res.mimeType;
      }
    } catch {
      // 媒体下载失败时仍允许保存文字正文
    }
  }
  if (m.fileUrl) {
    attachments.push({
      name: m.fileName || `${m.type || 'file'}`,
      url: m.fileUrl,
      size: m.fileSize,
      mimeType: m.mimeType || 'application/octet-stream',
    });
  }
  if (!bodyText && attachments.length === 0) {
    message.warning('这条消息没有可保存的文字或附件');
    return;
  }
  // 截取附近 4 条聊天上下文帮助 AI 推荐最贴切的话术分类
  const recentCtx = messages.value
    .slice(-6)
    .map((x) => `${x.direction === 2 ? '我方' : '客户'}：${msgCopyText(x)}`)
    .filter((s) => s.length > 4)
    .join('\n');
  if (!scriptCategories.value.length) {
    await loadScriptCategories();
  }
  void scriptModalRef.value?.openCollectFromMessage({
    text: bodyText,
    attachments,
    context: recentCtx,
    customerName: resolveCustomerSalutation(),
    companyName: cleanText(customer.value?.companyName || ''),
    productName: cleanText(customer.value?.demandProduct || ''),
    defaultCategoryId: currentDefaultScriptCategoryId(),
  });
}

function mergePendingAttachments(incoming: PendingComposeAttachment[]) {
  if (!incoming.length) return;
  for (const item of incoming) {
    const dup = pendingAttachments.value.some(
      (x) => (item.url && x.url === item.url) || x.uid === item.uid,
    );
    if (!dup) {
      pendingAttachments.value.push(item);
    }
  }
  attachmentErrors.value = {};
}

function removePendingAttachment(uid: string) {
  pendingAttachments.value = pendingAttachments.value.filter(
    (x) => x.uid !== uid,
  );
  if (attachmentErrors.value[uid]) {
    const next = { ...attachmentErrors.value };
    delete next[uid];
    attachmentErrors.value = next;
  }
}

function useQuick(q: QuickReplyApi.Item, replaceInput = false) {
  const body = quickBody(q);
  if (body) {
    text.value =
      replaceInput || !text.value.trim()
        ? body
        : `${text.value.trimEnd()}\n${body}`;
  }
  if (q.attachments?.length) {
    mergePendingAttachments(toPendingAttachments(q.attachments));
  }
  quickOpen.value = false;
  onInputChange();
  if (q.id) void markQuickReplyUsed(q.id);
}

/** 输入框里打「/关键词」直接搜话术库，回车或点击同时带入正文与附件 */
const slashList = ref<QuickReplyApi.Item[]>([]);
const slashIndex = ref(0);
const slashOpen = computed(
  () => /^\/[^\n]*$/.test(text.value) && slashList.value.length > 0,
);
let slashTimer: ReturnType<typeof setTimeout> | undefined;
watch(
  () => text.value,
  (v) => {
    clearTimeout(slashTimer);
    if (!/^\/[^\n]*$/.test(v)) {
      slashList.value = [];
      return;
    }
    slashTimer = setTimeout(async () => {
      const kw = v.slice(1).trim();
      const list = await getQuickReplies(kw || undefined).catch(() => []);
      if (text.value === v) {
        slashList.value = list.slice(0, 8);
        slashIndex.value = 0;
      }
    }, 200);
  },
);
function useSlash(q?: QuickReplyApi.Item) {
  if (!q) return;
  slashList.value = [];
  useQuick(q, true);
}

/** 同一客户的其他会话（其他号码、其他平台），在右侧栏快速切换 */
const otherConversations = ref<ChannelWaApi.Conversation[]>([]);
watch(
  () => [current.value?.id, current.value?.customerId] as const,
  async ([id, customerId]) => {
    otherConversations.value = [];
    if (!id || !customerId) return;
    const res = await getWaConversationPage({
      pageNo: 1,
      pageSize: 10,
      customerId,
    }).catch(() => ({ list: [] as ChannelWaApi.Conversation[] }));
    if (current.value?.id === id)
      otherConversations.value = res.list.filter((c) => c.id !== id);
  },
);

// ===== AI 起草、2.0 商务改写、前情总结、约时间提醒与改稿自学习 =====
const AI_POLISH_OPTIONS: { desc: string; label: string; scene: AiPolishScene }[] = [
  { scene: 'polish', label: '🌐 中译地道商务外语', desc: '将草稿改写为自然得体的外贸买手表达' },
  { scene: 'hold_price', label: '🛡️ 委婉护价给阶梯方案', desc: '守住底价同时给出试单/阶梯优惠折中方案' },
  { scene: 'chase_sample', label: '📦 寄样后催测款反馈', desc: '询问样品签收与实测感受，推动正式报价' },
  { scene: 'follow_quote', label: '💬 报价后破冰追单', desc: '不施压确认报价条款与排期切入点' },
];
const aiDraft = ref<ChannelAiApi.Draft>();
/** 当前卡片是否由本次手动点击「AI 起草」产生（手动草稿只在点击当次展示） */
const aiDraftManual = ref(false);
const aiLoading = ref(false);
const aiMenuOpen = ref(false);
const usedDraftId = ref<number>();
const originalAiDraftText = ref('');
/**
 * 展示轮询/切换会话取回的待处理草稿：
 * - 自动草稿：仅当渠道接待开启（后端判断）且当前 WhatsApp 会话开启「AI 托管」时展示；
 * - 手动草稿（manual）：只在用户点击「AI 起草」当次展示；刷新/轮询带回来的旧手动草稿直接放弃清理，
 *   避免关闭 AI 接待后旧草稿仍反复弹卡片（看起来像“关闭了还在起草”）。
 */
function showPendingDraft(d?: ChannelAiApi.Draft | null) {
  if (d && d.reason === 'manual') {
    const shownManually = aiDraftManual.value && aiDraft.value?.id === d.id;
    if (!shownManually && d.id !== usedDraftId.value) {
      void closeDraft(d.id, false, { showErrorMessage: false }).catch(() => {});
    }
    if (!shownManually) {
      aiDraftManual.value = false;
      aiDraft.value = undefined;
    }
    return;
  }
  const hosted = !isWa(current.value) || Boolean(current.value?.aiEnabled);
  if (d && d.id !== usedDraftId.value && hosted) {
    if (!aiDraftManual.value || aiDraft.value?.id !== d.id) {
      aiDraftManual.value = false;
      aiDraft.value = d;
    }
    return;
  }
  if (!aiDraftManual.value) aiDraft.value = undefined;
}
const editLearnCandidate = ref<{
  customerQuestion: string;
  editedSent: string;
  originalDraft: string;
}>();
const learningFaq = ref(false);

// 实战收件箱 AI 回复一键纠偏并记入长期记忆
const correctModalOpen = ref(false);
const correctTargetMsg = ref<{ content: string; id: number }>();
const correctRuleText = ref('');
const correctSaving = ref(false);
const correctedMsgIds = reactive<Record<number, boolean>>({});

async function submitCorrectMemory() {
  const target = correctTargetMsg.value;
  const rule = correctRuleText.value.trim();
  if (!target || !rule || correctSaving.value) return;
  correctSaving.value = true;
  try {
    const snippet = target.content.slice(0, 60).replaceAll('\n', ' ');
    const fullContent = snippet
      ? `实战纠偏规则：${rule}（原 AI 回复片段：${snippet}${target.content.length > 60 ? '…' : ''}）`
      : rule;
    try {
      const res = await teachMyMemory(fullContent);
      message.success(
        res.action === 'UPDATE'
          ? `已更新这条业务规矩（${res.topic}），后续在你的会话中自动遵守`
          : `已记住这条规矩（${res.topic}），后续在你的会话中自动遵守`,
      );
    } catch {
      await saveMyMaterial({
        type: 'faq',
        category: 'memory',
        title: `【长期记忆】${rule.slice(0, 24)}`,
        content: fullContent,
        enabled: true,
      });
      message.success('已记入我的 AI 长期记忆，后续在你的会话中自动遵守');
    }
    correctedMsgIds[target.id] = true;
    correctModalOpen.value = false;
  } finally {
    correctSaving.value = false;
  }
}

const aiBoardExtracting = ref(false);
const scheduledMsgIds = reactive<Record<number, boolean>>({});
const schedulingMsgId = ref<number>();

watch(
  () => current.value?.id,
  (id, prevId) => {
    // 切走：把当前输入存成该会话的草稿；切回：恢复该会话自己的草稿
    if (prevId) {
      drafts[prevId] = {
        note: noteText.value,
        text: text.value,
        translation: inputTranslation.value,
      };
    }
    // 切走会话：本会话已采用但未发送的草稿按「未采用」关闭并清掉归属，
    // 避免在别的会话发消息时误关闭旧草稿，也避免切回来轮询又把卡片弹出来
    if (prevId && usedDraftId.value) {
      const staleDraftId = usedDraftId.value;
      usedDraftId.value = undefined;
      void closeDraft(staleDraftId, false, { showErrorMessage: false }).catch(() => {});
    }
    aiDraft.value = undefined;
    aiDraftManual.value = false;
    const draft = id ? drafts[id] : undefined;
    text.value = draft?.text ?? '';
    noteText.value = draft?.note ?? '';
    inputTranslation.value = '';
    inputTranslating.value = false;
    inputTranslateSeq++;
    onInputChange();
    originalAiDraftText.value = '';
    pendingAttachments.value = [];
    attachmentErrors.value = {};
  },
);

watch(
  () => text.value,
  (v) => {
    if (v.trim().toLowerCase() === '/ai') {
      text.value = '';
      aiMenuOpen.value = true;
    }
  },
);

async function aiCompose() {
  if (!current.value) return;
  aiMenuOpen.value = false;
  aiLoading.value = true;
  try {
    const d = await draftWhatsApp(current.value.id);
    if (d.reason === 'handoff') {
      aiDraft.value = d;
      aiDraftManual.value = true;
      message.warning('AI 判断这个会话需要人工处理');
      return;
    }
    text.value = d.content;
    usedDraftId.value = d.id;
    originalAiDraftText.value = (d.content || '').trim();
    aiDraftManual.value = false;
    aiDraft.value = undefined;
  } catch (e) {
    refreshTenantAiHealth(true);
    throw e;
  } finally {
    aiLoading.value = false;
  }
}

async function runImPolish(scene: AiPolishScene) {
  if (!current.value) return;
  aiMenuOpen.value = false;
  aiLoading.value = true;
  try {
    const res = await assistPolish({
      channel: 'whatsapp',
      conversationId: current.value.id,
      customerId: current.value.customerId,
      scene,
      text: text.value.trim(),
    });
    if (res?.content) {
      text.value = res.content;
      originalAiDraftText.value = res.content.trim();
      message.success(res.deep ? '已用深度思考模型生成商务话术' : '已生成地道外贸表达');
    }
  } catch (e) {
    refreshTenantAiHealth(true);
    throw e;
  } finally {
    aiLoading.value = false;
  }
}

async function extractImBoardByAi() {
  if (!current.value || !customer.value?.id) return;
  aiBoardExtracting.value = true;
  try {
    const res = await assistSummarize({
      channel: 'whatsapp',
      refId: current.value.id,
      customerId: customer.value.id,
    });
    const curBoard = parseDealBoard(customer.value.remark);
    const nextProduct = res.productQty || curBoard.productQty;
    const nextQuote = res.quoteTerms || curBoard.quoteTerms;
    const nextSample = res.sampleInfo || curBoard.sampleInfo;
    if (!nextProduct && !nextQuote && !nextSample) {
      message.info('当前对话暂未提及明确的产品数量、报价条款或寄样信息');
      return;
    }
    await saveCustomerDealBoard(customer.value as any, {
      currency: curBoard.currency || 'USD',
      amount: curBoard.amount,
      productQty: nextProduct,
      quoteTerms: nextQuote,
      sampleInfo: nextSample,
    });
    message.success('AI 已从对话提炼并更新交易备忘');
  } catch (e) {
    refreshTenantAiHealth(true);
    throw e;
  } finally {
    aiBoardExtracting.value = false;
  }
}

function suggestedFollowUpForMsg(m: ChannelWaApi.Message) {
  if (m.direction !== 1 || !m.textBody || !current.value?.customerId) return undefined;
  const sug = detectSuggestedFollowUpDate(m.textBody, m.messageTime);
  if (!sug || sug.timestamp <= Date.now()) return undefined;
  return sug;
}

async function quickScheduleFollowUp(
  m: ChannelWaApi.Message,
  sug: { dateStr: string; label: string; timestamp: number },
) {
  const cid = current.value?.customerId;
  if (!cid || schedulingMsgId.value) return;
  schedulingMsgId.value = m.id;
  try {
    await requestClient.post('/crm/follow-up-record/create', {
      bizType: 2,
      bizId: cid,
      type: isWa(current.value) ? 5 : 4,
      content: `买家在会话中约定 ${sug.label} 继续沟通：「${(m.textBody || '').slice(0, 100)}」`,
      nextTime: sug.timestamp,
      businessIds: [],
      contactIds: [],
      picUrls: [],
      fileUrls: [],
    });
    scheduledMsgIds[m.id] = true;
    if (customer.value) {
      customer.value = {
        ...customer.value,
        contactNextTime: sug.timestamp,
      };
    }
    message.success(`已设置跟进提醒：${sug.label}`);
  } finally {
    schedulingMsgId.value = undefined;
  }
}

async function saveEditAsFaq() {
  const cand = editLearnCandidate.value;
  if (!cand) return;
  learningFaq.value = true;
  try {
    const saved = await assistLearnFaq({
      originalDraft: cand.originalDraft,
      editedSent: cand.editedSent,
      customerQuestion: cand.customerQuestion,
    });
    editLearnCandidate.value = undefined;
    message.success(`已记住本次修改要点：「${saved.title}」`);
  } finally {
    learningFaq.value = false;
  }
}

function useDraft() {
  if (!aiDraft.value) return;
  text.value = aiDraft.value.content;
  usedDraftId.value = aiDraft.value.id;
  originalAiDraftText.value = (aiDraft.value.content || '').trim();
  aiDraftManual.value = false;
  aiDraft.value = undefined;
}
async function sendDraftNow() {
  if (!aiDraft.value?.content || !current.value || sending.value) return;
  const draft = aiDraft.value;
  sending.value = true;
  try {
    await sendWaMessage({
      conversationId: current.value.id,
      text: draft.content.trim(),
    });
    await closeDraft(draft.id, true);
    aiDraftManual.value = false;
    aiDraft.value = undefined;
    await refreshCurrent();
    loadConversations(true);
  } finally {
    sending.value = false;
  }
}
async function discardDraft() {
  if (!aiDraft.value) return;
  await closeDraft(aiDraft.value.id, false);
  aiDraftManual.value = false;
  aiDraft.value = undefined;
}

// ===== 翻译（设置 → 翻译设置） =====
const tPrefs = reactive(loadTranslatePrefs());
const translations = ref<Record<number, string>>({});
/** 聊天翻译：来信与已发送消息都译成中文（已是中文/无文字的跳过），方便核对客户说了什么、AI/我方发了什么 */
async function translateMessages() {
  if (!tPrefs.chat) return;
  const todo = messages.value
    .filter(
      (m) =>
        m.textBody?.trim() &&
        needsChineseTranslation(m.textBody!) &&
        translations.value[m.id] === undefined,
    )
    .slice(-30);
  if (!todo.length) return;
  todo.forEach((m) => (translations.value[m.id] = ''));
  try {
    const out = await translateTexts(todo.map((m) => m.textBody!));
    todo.forEach((m, i) => {
      translations.value[m.id] = out[i] && out[i]!.trim() !== m.textBody!.trim() ? out[i]! : '';
    });
  } catch {
    todo.forEach((m) => delete translations.value[m.id]);
  }
}
watch(messages, translateMessages);

/**
 * 输入框双语模式（双向）：
 * - 中文输入 → 译成客户使用的语言，可一键用译文替换；
 * - AI 草稿/英文等外语 → 显示中文译文供核对，不替换原文。
 */
type InputTranslationMode = 'toChinese' | 'toCustomer';
const inputTranslation = ref('');
const inputTranslationMode = ref<InputTranslationMode>('toCustomer');
const inputTranslating = ref(false);
let inputTimer: ReturnType<typeof setTimeout> | undefined;
let inputTranslateSeq = 0;
const customerSample = computed(
  () =>
    [...messages.value]
      .reverse()
      .find((m) => m.direction === 1 && m.textBody?.trim())?.textBody ?? '',
);
const draftTranslation = ref('');
let draftTranslateSeq = 0;
function onInputChange() {
  clearTimeout(inputTimer);
  if (!tPrefs.input) {
    inputTranslateSeq++;
    inputTranslation.value = '';
    inputTranslating.value = false;
    return;
  }
  const v = text.value.trim();
  if (!v || !/\p{L}/u.test(v)) {
    inputTranslateSeq++;
    inputTranslation.value = '';
    inputTranslating.value = false;
    return;
  }
  const toCustomer = looksChinese(v);
  inputTranslationMode.value = toCustomer ? 'toCustomer' : 'toChinese';
  inputTranslation.value = '';
  inputTranslating.value = false;
  const seq = ++inputTranslateSeq;
  inputTimer = setTimeout(async () => {
    if (seq !== inputTranslateSeq || !tPrefs.input) return;
    inputTranslating.value = true;
    try {
      const [t] = await translateTexts(
        [v],
        toCustomer
          ? customerSample.value
            ? { sample: customerSample.value }
            : { target: 'English' }
          : {},
      );
      if (seq !== inputTranslateSeq || text.value.trim() !== v) return;
      const result = (t || '').trim();
      inputTranslation.value = result && result !== v ? result : '';
    } catch {
      if (seq === inputTranslateSeq && text.value.trim() === v) {
        inputTranslation.value = '';
      }
    } finally {
      if (seq === inputTranslateSeq) {
        inputTranslating.value = false;
      }
    }
  }, 700);
}
function useTranslation() {
  if (!inputTranslation.value || inputTranslationMode.value !== 'toCustomer') return;
  text.value = inputTranslation.value;
  inputTranslation.value = '';
}
// 输入框内容无论是键盘输入、话术库/AI 润色带入、AI 起草采用还是会话草稿恢复，都自动刷新译文
watch(text, () => onInputChange());

/** AI 草稿卡片：用中文显示一遍，点「放进输入框修改」/「发送」前先看懂 AI 打算发什么 */
async function refreshDraftTranslation() {
  const seq = ++draftTranslateSeq;
  const content = String(aiDraft.value?.content || '').trim();
  draftTranslation.value = '';
  if (!tPrefs.input || !content || !needsChineseTranslation(content)) {
    return;
  }
  try {
    const [t] = await translateTexts([content]);
    if (seq !== draftTranslateSeq) return;
    draftTranslation.value = t && t.trim() !== content ? t.trim() : '';
  } catch {
    if (seq === draftTranslateSeq) draftTranslation.value = '';
  }
}
watch(
  () => aiDraft.value?.content,
  () => {
    void refreshDraftTranslation();
  },
);

/** 从设置页返回（KeepAlive）时立即同步翻译开关，避免改了设置还要刷新页面才生效 */
function syncTranslatePrefs() {
  Object.assign(tPrefs, loadTranslatePrefs());
  if (tPrefs.chat) {
    void translateMessages();
  }
  if (tPrefs.input) {
    onInputChange();
    void refreshDraftTranslation();
  } else {
    clearTimeout(inputTimer);
    inputTranslateSeq++;
    inputTranslation.value = '';
    inputTranslating.value = false;
    draftTranslateSeq++;
    draftTranslation.value = '';
  }
}

// ===== 发送文本与待发送附件（发送前做渠道兼容性完整预检，防只发正文漏发资料） =====
const sending = ref(false);

async function sendSingleAttachmentItem(
  conversationId: number,
  att: PendingComposeAttachment,
  caption?: string,
) {
  if (att.file) {
    await sendWaMedia(conversationId, att.file, caption, {
      showErrorMessage: false,
    });
    return;
  }
  if (!att.url) return;
  try {
    await sendWaStoredMedia(
      {
        conversationId,
        fileUrl: att.url,
        fileName: att.name,
        mimeType: att.mimeType,
        caption,
      },
      { showErrorMessage: false },
    );
  } catch (err: any) {
    const status = err?.response?.status ?? err?.status;
    if (status === 404 || status === 405) {
      // 兼容旧版后端尚未部署 send-stored-media 时的本地流式回退
      const resp = await fetch(att.url);
      if (!resp.ok) throw err;
      const blob = await resp.blob();
      const fallbackFile = new File([blob], att.name, {
        type: att.mimeType || blob.type || 'application/octet-stream',
      });
      await sendWaMedia(conversationId, fallbackFile, caption, {
        showErrorMessage: false,
      });
      return;
    }
    throw err;
  }
}

// ===== 消息悬停操作：复制 / 引用 / 转发（AUD-20） =====
const forwardOpen = ref(false);
const forwardMsg = ref<ChannelWaApi.Message>();
const forwardKeyword = ref('');
const forwardSending = ref(false);
const forwardTargetId = ref<number>();
const forwardTargets = computed(() => {
  const kw = forwardKeyword.value.trim().toLowerCase();
  return conversations.value
    .filter((c) => !current.value || c.id !== current.value.id)
    .filter((c) => {
      if (!kw) return true;
      const text =
        `${c.remarkName || ''} ${c.profileName || ''} ${c.customerName || ''} ${c.waId || ''}`.toLowerCase();
      return text.includes(kw);
    })
    .slice(0, 30);
});

function msgCopyText(m: ChannelWaApi.Message): string {
  return (m.textBody || '').trim();
}

async function copyMessage(m: ChannelWaApi.Message) {
  const content = msgCopyText(m);
  if (!content) {
    message.warning('这条消息没有可复制的文字（图片/文件类消息请直接下载/保存）');
    return;
  }
  try {
    await navigator.clipboard.writeText(content);
    message.success('已复制消息内容');
  } catch {
    // 非 HTTPS / 无剪贴板权限时降级
    const ta = document.createElement('textarea');
    ta.value = content;
    ta.style.position = 'fixed';
    ta.style.opacity = '0';
    document.body.appendChild(ta);
    ta.select();
    const ok = document.execCommand('copy');
    document.body.removeChild(ta);
    if (ok) message.success('已复制消息内容');
    else message.error('复制失败，请手动选择文字复制');
  }
}

/** 引用：把原话带到输入框，方便逐句回应（WhatsApp 纯文本发送，客户能看到引用内容） */
function quoteMessage(m: ChannelWaApi.Message) {
  const content = msgCopyText(m);
  if (!content) {
    message.warning('这条消息没有可引用的文字');
    return;
  }
  const prefix = `> ${content.split('\n').slice(0, 3).join('\n> ')}\n\n`;
  if (!text.value.startsWith(prefix)) text.value = prefix + text.value;
  nextTick(() => {
    document.querySelector<HTMLTextAreaElement>('.im-composer textarea')?.focus();
  });
}

function openForward(m: ChannelWaApi.Message) {
  if (!msgCopyText(m)) {
    message.warning('这条消息没有可转发的文字');
    return;
  }
  forwardMsg.value = m;
  forwardKeyword.value = '';
  forwardTargetId.value = undefined;
  forwardOpen.value = true;
}

async function confirmForward() {
  const m = forwardMsg.value;
  if (!m || forwardSending.value) return;
  const target = conversations.value.find((c) => c.id === forwardTargetId.value);
  if (!target) {
    message.warning('请选择要转发到的会话');
    return;
  }
  forwardSending.value = true;
  try {
    await sendWaMessage({
      conversationId: target.id,
      text: `[转发] ${msgCopyText(m)}`,
    });
    forwardOpen.value = false;
    message.success(
      `已转发给「${target.remarkName || target.profileName || target.customerName || '对方'}」`,
    );
  } finally {
    forwardSending.value = false;
  }
}

async function sendText() {
  if (!current.value || sending.value) return;
  if (chatLoadError.value) {
    message.warning('消息还没加载成功，请先点上方「重试」');
    return;
  }
  const sentBody = text.value.trim();
  const atts = [...pendingAttachments.value];
  if (!sentBody && atts.length === 0) return;

  if (atts.length > 0) {
    const acc = accounts.value.find((a) => a.id === current.value?.accountId);
    const check = validateAttachmentsForChannel({
      attachments: atts,
      platform: current.value.platform || acc?.platform || 'whatsapp',
      authType: acc?.authType,
      windowOpen: current.value.windowOpen,
    });
    attachmentErrors.value = check.invalidByUid;
    if (!check.valid) {
      Modal.warning({
        title: '部分附件无法在当前会话渠道发送',
        content: check.summaryError,
        okText: '返回调整附件',
      });
      return;
    }
  }

  const convId = current.value.id;
  const baseDraft = originalAiDraftText.value;
  // 发送在途时用户可能继续打字：只有输入框仍是这条内容时才清空
  const textAtSend = text.value;
  sending.value = true;
  try {
    if (atts.length === 0) {
      await sendWaMessage(
        {
          conversationId: convId,
          text: sentBody,
        },
        { showErrorMessage: false },
      );
    } else {
      for (let i = 0; i < atts.length; i++) {
        const caption = i === 0 && sentBody ? sentBody : undefined;
        await sendSingleAttachmentItem(convId, atts[i]!, caption);
      }
    }
    if (usedDraftId.value) await closeDraft(usedDraftId.value, true);
    if (
      sentBody &&
      baseDraft &&
      sentBody !== baseDraft &&
      Math.abs(sentBody.length - baseDraft.length) >= 4 &&
      aiHealth.value.configured
    ) {
      editLearnCandidate.value = {
        originalDraft: baseDraft,
        editedSent: sentBody,
        customerQuestion: customerSample.value,
      };
    }
    usedDraftId.value = undefined;
    originalAiDraftText.value = '';
    if (text.value === textAtSend) {
      text.value = '';
      inputTranslation.value = '';
    }
    pendingAttachments.value = [];
    attachmentErrors.value = {};
    await refreshCurrent();
    loadConversations(true);
  } catch (e: any) {
    // 失败时保留输入内容，用户可以直接再按一次发送重试
    // 已关闭全局错误提示，这里按后端返回的友好文案只提示一次（取不到用兜底）
    message.error(apiErrorText(e, '发送失败，请稍后重试'));
  } finally {
    sending.value = false;
  }
}
/** 输入区：回复客户 / 内部备注（只给团队看）/ 调教 AI（内部指令，禁止发给客户） */
const composeMode = ref<'note' | 'reply' | 'teach'>('reply');
// 查看同事公开给团队的会话：不能回复客户，只能写内部备注
watch(
  readOnly,
  (v) => {
    composeMode.value = v ? 'note' : 'reply';
  },
  { immediate: true },
);

const TEACH_QUICK_CHIPS = [
  '不要直接报底价，先问清楚预计采购量和目的港再报价',
  '回复更简洁直接，少寒暄，重点突出交期与优势',
  '说明起订量 MOQ 要求，并主动引导客户先走样品试单',
  '生产交期统一回复 15-20 天，不要随便承诺加急发货',
];
const teachText = ref('');
const teachSaving = ref(false);
const teachScope = ref<'all' | 'scenario'>('all');
const teachContext = ref<{
  aiReply?: string;
  customerMsg?: string;
  sourceLabel?: string;
}>();

watch(
  () => current.value?.id,
  () => {
    teachContext.value = undefined;
  },
);

function findLatestInboundText(beforeId?: number): string | undefined {
  for (let i = messages.value.length - 1; i >= 0; i--) {
    const m = messages.value[i];
    if (!m) continue;
    if (beforeId && m.id >= beforeId) continue;
    if (m.direction === 1 && m.textBody?.trim()) {
      return m.textBody.trim().slice(0, 160);
    }
  }
  return undefined;
}

function openInlineTeach(ctx?: {
  aiReply?: string;
  customerMsg?: string;
  sourceLabel?: string;
}) {
  teachContext.value = ctx;
  composeMode.value = 'teach';
  nextTick(() => {
    document.querySelector<HTMLTextAreaElement>('.im-composer--teach textarea')?.focus();
  });
}

function openTeachFromDraft() {
  if (!aiDraft.value?.content) return;
  openInlineTeach({
    sourceLabel: '关联当前 AI 草稿',
    customerMsg: findLatestInboundText(),
    aiReply: aiDraft.value.content.trim().slice(0, 200),
  });
}

function openTeachFromMessage(m: ChannelWaApi.Message) {
  openInlineTeach({
    sourceLabel: '关联该条 AI 回复',
    customerMsg: findLatestInboundText(m.id),
    aiReply: (m.textBody || '').trim().slice(0, 200),
  });
}

async function submitInlineTeach(regenerateAfter = false) {
  const raw = teachText.value.trim();
  if (!raw || teachSaving.value) return;
  teachSaving.value = true;
  try {
    const scopeHint =
      teachScope.value === 'scenario' ? '（仅针对此类客户场景生效）' : '';
    const ctxParts: string[] = [];
    if (teachContext.value?.customerMsg) {
      ctxParts.push(`客户原话：${teachContext.value.customerMsg}`);
    }
    if (teachContext.value?.aiReply) {
      ctxParts.push(`AI 原回复：${teachContext.value.aiReply}`);
    }
    const instruction = ctxParts.length
      ? `${raw}${scopeHint}\n参考上下文——${ctxParts.join('；')}`
      : `${raw}${scopeHint}`;
    try {
      const res = await teachMyMemory(instruction);
      message.success(
        res.action === 'UPDATE'
          ? `已更新 AI 长期记忆（${res.topic || '业务规范'}），下次回复立即生效`
          : `已记住这条调教（${res.topic || '业务规范'}），下次回复立即生效`,
      );
    } catch {
      const shortTitle = raw.length > 26 ? `${raw.slice(0, 26)}…` : raw;
      await saveMyMaterial({
        type: 'faq',
        category: 'memory',
        title: `【长期记忆】${shortTitle}`,
        content: raw,
        enabled: true,
      });
      message.success('已记入我的 AI 长期记忆');
    }
    teachText.value = '';
    teachContext.value = undefined;
    void memoryPanelRef.value?.reload();
    if (regenerateAfter && current.value && !readOnly.value) {
      composeMode.value = 'reply';
      await aiCompose();
    }
  } finally {
    teachSaving.value = false;
  }
}

function onTeachKeydown(e: KeyboardEvent) {
  if (e.key === 'Enter' && !e.shiftKey && !e.isComposing) {
    e.preventDefault();
    void submitInlineTeach(false);
  }
}
const noteText = ref('');
const noteSaving = ref(false);
async function sendNote() {
  if (!current.value || !noteText.value.trim() || noteSaving.value) return;
  noteSaving.value = true;
  try {
    const ev = await addWaConversationNote(
      current.value.id,
      noteText.value.trim(),
    );
    events.value = [...events.value, ev];
    noteText.value = '';
    await scrollBottom();
  } finally {
    noteSaving.value = false;
  }
}
async function removeNote(ev: ChannelWaApi.ConversationEvent) {
  await deleteWaConversationNote(ev.id);
  events.value = events.value.filter((e) => e.id !== ev.id);
}
function onNoteKeydown(e: KeyboardEvent) {
  if (e.key === 'Enter' && !e.shiftKey && !e.isComposing) {
    e.preventDefault();
    sendNote();
  }
}
function onKeydown(e: KeyboardEvent) {
  if (slashOpen.value && !e.isComposing) {
    if (e.key === 'ArrowDown' || e.key === 'ArrowUp') {
      e.preventDefault();
      const n = slashList.value.length;
      slashIndex.value =
        (slashIndex.value + (e.key === 'ArrowDown' ? 1 : n - 1)) % n;
      return;
    }
    if (e.key === 'Enter' && !e.shiftKey) {
      e.preventDefault();
      useSlash(slashList.value[slashIndex.value]);
      return;
    }
    if (e.key === 'Escape') {
      slashList.value = [];
      return;
    }
  }
  if (e.key === 'Enter' && !e.shiftKey && !e.isComposing) {
    e.preventDefault();
    sendText();
  }
}

// ===== 媒体：查看与发送 =====
const mediaLoading = ref<number>();
async function loadMedia(m: ChannelWaApi.Message) {
  mediaLoading.value = m.id;
  try {
    const res = await getWaMedia(m.id);
    m.fileUrl = res.fileUrl;
    m.fileSize = res.fileSize;
    m.mimeType = res.mimeType;
    if (m.type !== 'image' && m.type !== 'sticker')
      window.open(res.fileUrl, '_blank');
  } finally {
    mediaLoading.value = undefined;
  }
}
const isImage = (m: ChannelWaApi.Message) =>
  (m.type === 'image' || m.type === 'sticker') && !!m.fileUrl;

const fileSending = ref(false);

/** 把本地文件（选文件、粘贴图片）加进待发送区，并做一次渠道兼容性预检 */
function addLocalFiles(files: File[]) {
  if (!current.value || files.length === 0) return;
  const roomLeft = MAX_SCRIPT_ATTACHMENTS - pendingAttachments.value.length;
  if (roomLeft <= 0) {
    message.warning(`待发送区最多同时添加 ${MAX_SCRIPT_ATTACHMENTS} 个附件`);
    return;
  }
  const stamp = Date.now();
  const picked = files.slice(0, roomLeft);
  const added: PendingComposeAttachment[] = picked.map((f, idx) => ({
    uid: `local-${stamp}-${idx}-${f.name || 'file'}`,
    name: f.name || `粘贴图片-${idx + 1}.png`,
    size: f.size,
    mimeType: f.type,
    file: f,
  }));
  pendingAttachments.value.push(...added);
  if (files.length > roomLeft) {
    message.warning(
      `最多同时添加 ${MAX_SCRIPT_ATTACHMENTS} 个附件，已忽略多余的 ${files.length - roomLeft} 个`,
    );
  }
  const acc = accounts.value.find((a) => a.id === current.value?.accountId);
  const check = validateAttachmentsForChannel({
    attachments: pendingAttachments.value,
    platform: current.value.platform || acc?.platform || 'whatsapp',
    authType: acc?.authType,
    windowOpen: current.value.windowOpen,
  });
  attachmentErrors.value = check.invalidByUid;
  if (!check.valid && check.summaryError) {
    message.warning(check.summaryError);
  }
}

function pickAndSend() {
  if (!current.value) return;
  const input = document.createElement('input');
  input.type = 'file';
  input.multiple = true;
  input.accept =
    'image/*,video/mp4,audio/*,application/pdf,.doc,.docx,.xls,.xlsx,.ppt,.pptx,.csv,.txt,.zip,.rar';
  input.onchange = () => {
    addLocalFiles([...(input.files ?? [])]);
  };
  input.click();
}

/**
 * 粘贴剪贴板图片（截图）到输入框：放进待发送区，按回车/发送按钮一起发出。
 * 剪贴板里没有图片时什么都不做，保持正常粘贴文字。
 */
function onComposerPaste(e: ClipboardEvent) {
  if (!current.value || readOnly.value) return;
  const files = clipboardImageFiles(e.clipboardData);
  if (files.length === 0) return;
  e.preventDefault();
  addLocalFiles(files);
}

// ===== 发起私聊：只选号码，创建/打开会话（不发消息） =====
const newOpen = ref(false);
const newSending = ref(false);
const newForm = reactive({ accountId: undefined as number | undefined });
const newCountry = ref('+86');
const newPhone = ref('');
/** AUD-21：空号码点确认要明确提示，不能没反应 */
const newPhoneError = ref('');
const COUNTRY_CODES = [
  { value: '+86', label: '+86 中国' },
  { value: '+852', label: '+852 中国香港' },
  { value: '+853', label: '+853 中国澳门' },
  { value: '+886', label: '+886 中国台湾' },
  { value: '+1', label: '+1 美国/加拿大' },
  { value: '+44', label: '+44 英国' },
  { value: '+971', label: '+971 阿联酋' },
  { value: '+966', label: '+966 沙特' },
  { value: '+974', label: '+974 卡塔尔' },
  { value: '+965', label: '+965 科威特' },
  { value: '+973', label: '+973 巴林' },
  { value: '+968', label: '+968 阿曼' },
  { value: '+962', label: '+962 约旦' },
  { value: '+961', label: '+961 黎巴嫩' },
  { value: '+972', label: '+972 以色列' },
  { value: '+90', label: '+90 土耳其' },
  { value: '+20', label: '+20 埃及' },
  { value: '+27', label: '+27 南非' },
  { value: '+234', label: '+234 尼日利亚' },
  { value: '+254', label: '+254 肯尼亚' },
  { value: '+256', label: '+256 乌干达' },
  { value: '+255', label: '+255 坦桑尼亚' },
  { value: '+233', label: '+233 加纳' },
  { value: '+212', label: '+212 摩洛哥' },
  { value: '+213', label: '+213 阿尔及利亚' },
  { value: '+216', label: '+216 突尼斯' },
  { value: '+91', label: '+91 印度' },
  { value: '+92', label: '+92 巴基斯坦' },
  { value: '+880', label: '+880 孟加拉' },
  { value: '+94', label: '+94 斯里兰卡' },
  { value: '+65', label: '+65 新加坡' },
  { value: '+60', label: '+60 马来西亚' },
  { value: '+62', label: '+62 印度尼西亚' },
  { value: '+66', label: '+66 泰国' },
  { value: '+84', label: '+84 越南' },
  { value: '+63', label: '+63 菲律宾' },
  { value: '+95', label: '+95 缅甸' },
  { value: '+855', label: '+855 柬埔寨' },
  { value: '+81', label: '+81 日本' },
  { value: '+82', label: '+82 韩国' },
  { value: '+61', label: '+61 澳大利亚' },
  { value: '+64', label: '+64 新西兰' },
  { value: '+7', label: '+7 俄罗斯' },
  { value: '+49', label: '+49 德国' },
  { value: '+33', label: '+33 法国' },
  { value: '+39', label: '+39 意大利' },
  { value: '+34', label: '+34 西班牙' },
  { value: '+31', label: '+31 荷兰' },
  { value: '+32', label: '+32 比利时' },
  { value: '+48', label: '+48 波兰' },
  { value: '+55', label: '+55 巴西' },
  { value: '+52', label: '+52 墨西哥' },
  { value: '+54', label: '+54 阿根廷' },
  { value: '+56', label: '+56 智利' },
  { value: '+57', label: '+57 哥伦比亚' },
  { value: '+51', label: '+51 秘鲁' },
];
/** 已停用的号码不参与发起新会话（列表过滤 / 自动选择都只考虑 enabled !== false 的账号） */
const isNewChatAccountEnabled = (x: ChannelWaApi.Account) => x.enabled !== false;
const newAccountOptions = computed(() =>
  waAccounts.value
    .filter(isNewChatAccountEnabled)
    .map((x) => ({
      value: x.id,
      label: `${x.displayPhone || x.name || x.phoneNumberId}${x.authType === 'evolution' ? '（扫码）' : ''}`,
    })),
);
/** 当前所选发送号码是否为官方 Cloud API 账号：官方无法做发送前注册状态预检，只做格式校验 */
const newAccountIsOfficial = computed(() => {
  const acc = accounts.value.find((x) => x.id === newForm.accountId);
  return Boolean(acc && isWa(acc) && acc.authType !== 'evolution');
});
const filterCountry = (input: string, option: any) =>
  (option?.label || '').toLowerCase().includes(input.toLowerCase());

/** WhatsApp 群成员上限（2023 起官方上限 1024；如产品另有口径，只改这里） */
const GROUP_MAX_MEMBERS = 1024;

/** 区号 + 号码 → 纯数字（输入本身带 + / 00 国际前缀时不再重复拼区号）；建群成员沿用原有拼接逻辑 */
function phoneDigits(code: string, phone: string) {
  return normalizeNewChatPhone(code, phone);
}

/** 现有 COUNTRY_CODES 支持列表（格式校验与预填拆分都以此为准） */
const SUPPORTED_COUNTRY_CODES = COUNTRY_CODES.map((c) => c.value);

/** 让在途的号码校验 / 创建响应作废（输入、区号、发送号码变化时递增） */
let newChatReqSeq = 0;

/** 选一个可用的 WhatsApp 发送号码：优先当前已连接的扫码号 → 首个已连接扫码号 → 当前 WhatsApp 号 → 首个 WhatsApp 号 */
function pickWhatsAppAccountForNewChat(): number | undefined {
  const enabledWa = waAccounts.value.filter(isNewChatAccountEnabled);
  const currentAcc = accounts.value.find((x) => x.id === accountId.value);
  if (
    currentAcc &&
    isWa(currentAcc) &&
    isNewChatAccountEnabled(currentAcc) &&
    currentAcc.authType === 'evolution' &&
    currentAcc.connState === 'open'
  ) {
    return currentAcc.id;
  }
  const connectedScan = enabledWa.find(
    (x) => x.authType === 'evolution' && x.connState === 'open',
  );
  if (connectedScan) return connectedScan.id;
  if (currentAcc && isWa(currentAcc) && isNewChatAccountEnabled(currentAcc)) {
    return currentAcc.id;
  }
  return enabledWa[0]?.id;
}

/** 新建会话弹窗：实时格式校验（空号码不报错；非空时实时显示格式错误或清除错误） */
function validateNewChatInput(showEmptyError = false): NewChatPhoneCheck {
  const check = validateNewChatPhone(
    newCountry.value,
    newPhone.value,
    SUPPORTED_COUNTRY_CODES,
  );
  if (check.ok) {
    newPhoneError.value = '';
  } else if (newPhone.value.trim() || showEmptyError) {
    newPhoneError.value = check.error;
  } else {
    newPhoneError.value = '';
  }
  return check;
}

// 输入 / 区号变化：清掉旧的校验结果并实时校验，同时作废在途的校验与创建响应
watch([newCountry, newPhone], () => {
  newChatReqSeq++;
  newPhoneError.value = '';
  if (newPhone.value.trim()) validateNewChatInput();
});
// 发送号码变化：清掉旧校验状态、作废在途响应；已填号码按新账号重跑一次格式校验
watch(
  () => newForm.accountId,
  () => {
    newChatReqSeq++;
    newPhoneError.value = '';
    if (newPhone.value.trim()) validateNewChatInput();
  },
);

/** 打开「发起新对话」弹窗；可预填发送号码 / 区号 / 手机号（客户资料快捷联系用） */
function openNewChat(prefill?: {
  accountId?: number;
  country?: string;
  phone?: string;
}) {
  if (!waAccounts.value.some(isNewChatAccountEnabled)) {
    message.warning('请先启用或绑定可用的 WhatsApp 号码');
    return;
  }
  newChatReqSeq++;
  const selected = accounts.value.find((x) => x.id === accountId.value);
  const prefilled = accounts.value.find(
    (x) => x.id === prefill?.accountId && isWa(x) && isNewChatAccountEnabled(x),
  );
  newForm.accountId =
    prefilled?.id ??
    (selected && isWa(selected) && isNewChatAccountEnabled(selected)
      ? selected.id
      : pickWhatsAppAccountForNewChat());
  if (prefill?.country) newCountry.value = prefill.country;
  if (!newCountry.value) newCountry.value = '+86';
  newPhone.value = prefill?.phone ?? '';
  newPhoneError.value = '';
  newOpen.value = true;
  // 预填值与当前值相同时 watch 不会触发，这里主动校验一次（解析不出的整串号码会立即提示用户修改）
  if (newPhone.value.trim()) validateNewChatInput();
}

/**
 * 客户资料快捷联系（CRM 卡片 / 抽屉「发消息 / 联系」带 ?customerId= 跳转，或直接进入会话页）：
 * - 已有会话 → 直接打开（不校验号码、不新建、不静默发消息）；
 * - 没有会话 → 取客户 whatsapp || mobile 预填「发起新对话」弹窗，优先选已连接的扫码账号，等用户确认后走号码校验流程；
 * - 客户没有号码 → 提示先补充客户资料。
 */
async function handleCustomerQuickContact(targetCustId: number) {
  if (!targetCustId) return;
  const matched =
    conversations.value.find((x) => x.customerId === targetCustId) ||
    (
      await getWaConversationPage({
        pageNo: 1,
        pageSize: 1,
        customerId: targetCustId,
      }).catch(() => ({ list: [] as ChannelWaApi.Conversation[] }))
    ).list?.[0];
  if (matched) {
    await openConversation(matched);
    return;
  }
  let rawPhone = '';
  let customerCountryCode = '';
  try {
    const customer = await getCustomer(targetCustId);
    // 只取客户资料里的 WhatsApp / 手机号做预填，不自动发送；没有 whatsapp 时退回 mobile 让用户确认
    const waPhone = String(customer?.whatsapp || '').trim();
    rawPhone = waPhone || String(customer?.mobile || '').trim();
    customerCountryCode = String(customer?.countryCode || '').trim();
  } catch {
    // 全局错误拦截器已提示一次，这里不再重复弹
    return;
  }
  if (!rawPhone) {
    message.info(
      '该客户还没有填写 WhatsApp 号码或手机号，请先到客户资料中补充后再发起会话',
    );
    return;
  }
  if (!waAccounts.value.some(isNewChatAccountEnabled)) {
    message.warning('请先启用或绑定可用的 WhatsApp 号码');
    return;
  }
  // 客户国家能识别时优先按客户国家推断区号（如 US→+1、MX→+52），
  // 避免沿用上一次弹窗残留的 +86 把客户本地号误拼成中国号码；识别不到再回退到当前所选区号
  const preferred =
    dialCodeForCountry(customerCountryCode) || newCountry.value || '+86';
  const parts = splitNewChatPhone(rawPhone, SUPPORTED_COUNTRY_CODES, preferred);
  openNewChat({
    accountId: pickWhatsAppAccountForNewChat(),
    // 解析不出支持区号时，区号保留当前选择、整串号码填入，让用户确认修改
    country: parts.country || preferred,
    phone: parts.phone || rawPhone,
  });
  message.info('已从客户资料填入号码，请确认后点击「确认」发起会话');
}

/** 会话已创建 / 已存在但本次无法打开时的明确提示（弹窗已关闭，不能静默失败） */
const CONVERSATION_OPEN_UNCONFIRMED_MESSAGE =
  '会话已创建/已存在，但当前无法打开，可能由其他同事负责或列表刷新失败，请稍后重试';

/**
 * 新建 / 命中已有会话后：刷新列表并打开；按编号兜底查询。
 * 返回是否成功打开；找不到时由调用方给出一次明确 warning（不再静默失败）。
 */
async function openConversationAfterCreate(id: number) {
  await loadConversations(true);
  let conv = conversations.value.find((x) => x.id === id);
  if (!conv) {
    conv = await getWaConversation(id, { showErrorMessage: false }).catch(
      () => undefined,
    );
  }
  if (conv) {
    await openConversation(conv);
    return true;
  }
  return false;
}

/**
 * 名片发起私聊：先做与新建会话一致的格式校验；扫码账号先校验是否已注册，
 * 已有会话（existing）也继续走 create 兜底（后端复用原会话并恢复归档 / 补齐空会话时间），
 * 未注册 / 无法验证用 warning 精确提示一次并拦截；官方账号跳过校验直接创建。
 */
async function startChatFromContact(payload: { digits: string; name: string }) {
  const currentAcc = accounts.value.find(
    (x) => x.id === current.value?.accountId,
  );
  const accId =
    (currentAcc && isWa(currentAcc) && isNewChatAccountEnabled(currentAcc)
      ? currentAcc.id
      : undefined) ??
    pickWhatsAppAccountForNewChat();
  if (!accId) {
    message.warning('请先启用或绑定可用的 WhatsApp 号码');
    return;
  }
  const raw = String(payload.digits || '').replaceAll(/\D/g, '');
  // 名片里的号码通常已含国家码；按完整国际号码校验（与新建会话同一套规则）
  const check = validateInternationalNewChatPhone(raw, SUPPORTED_COUNTRY_CODES);
  if (!check.ok) {
    message.warning(check.error || '名片中的号码格式不正确，请复制后手动发起会话');
    return;
  }
  if (isScanAccount(accId)) {
    let verify: ChannelWaApi.NumberVerifyResult;
    try {
      verify = await verifyWaNumber(accId, check.e164, {
        showErrorMessage: false,
      });
    } catch (e: any) {
      // 校验请求异常 / 超时 / 403 / 停用账号等：优先展示后端中文业务文案，取不到再按暂时无法验证处理，不能误判为未注册
      message.warning(apiErrorText(e, WA_VERIFY_UNAVAILABLE_MESSAGE));
      return;
    }
    if (verify.status === 'unregistered') {
      message.warning(WA_NOT_REGISTERED_MESSAGE);
      return;
    } else if (verify.status === 'unknown') {
      message.warning(WA_VERIFY_UNAVAILABLE_MESSAGE);
      return;
    } else if (
      verify.status !== 'registered' &&
      verify.status !== 'existing' &&
      verify.status !== 'unsupported'
    ) {
      message.warning(WA_VERIFY_UNAVAILABLE_MESSAGE);
      return;
    }
  }
  try {
    // existing 也走 create：后端不会重复创建，但会复用原会话并把归档恢复到收件箱、补齐空会话 lastMessageTime
    const conversationId = await createWaConversation(accId, check.digits, {
      showErrorMessage: false,
    });
    const opened = await openConversationAfterCreate(conversationId);
    if (!opened) message.warning(CONVERSATION_OPEN_UNCONFIRMED_MESSAGE);
  } catch (e: any) {
    // 已关闭全局错误提示：这里按后端友好文案只提示一次
    message.error(apiErrorText(e, '创建会话失败，请稍后重试'));
  }
}

/** 把焦点放到聊天输入框，用户可以直接开始打字 */
const listScrollRef = ref<HTMLElement>();
function focusComposer() {
  const el = document.querySelector<HTMLTextAreaElement>('.im-composer textarea');
  if (!el || el.disabled) return;
  el.focus();
  // 部分浏览器在弹窗刚关闭时会抢回焦点，延后一帧再聚焦一次
  setTimeout(() => {
    if (document.activeElement !== el && !el.disabled) el.focus();
  }, 80);
}

/**
 * 新建会话成功后的收口（会话管理优化）：
 * 1) 关弹窗（调用方已关）；2) 清掉会遮挡新会话的筛选（搜索词 / 未读·收藏·归档·团队 / 状态）；
 * 3) 当前选中账号与发送账号不一致时切到发送账号；4) 会话页切回「我的」并清等级/群聊/优先级筛选；
 * 5) 刷新列表 → 把新会话置顶 → 自动打开 → 聚焦输入框。已存在相同会话时同样直接打开原会话。
 */
async function focusNewConversation(id: number, sentAccountId?: number) {
  // 2) 清本地筛选
  keyword.value = '';
  searchedKeyword.value = '';
  listFilter.value = 'all';
  statusFilter.value = 'open'; // 新建会话状态为空，按「进行中」展示

  // 3) 账号：只有当前明确选中了某个号码且与发送号码不一致时才切换；「全部账号」保持全部
  const switchAccount =
    accountId.value != null &&
    sentAccountId != null &&
    accountId.value !== sentAccountId;
  if (switchAccount) {
    accountId.value = sentAccountId;
  }

  // 4) 通知会话页：切「我的」、清筛选、必要时切到发送账号
  emit('focus-new-conversation', {
    accountId: sentAccountId,
    switchAccount,
  });
  await nextTick();

  // 5) 刷新第一页并找到新会话（后端已把空会话按创建时间排在顶部；这里再保证本地置顶）
  await loadConversations(true);
  let conv = conversations.value.find((x) => x.id === id);
  if (!conv) {
    // 兜底：按编号直接取（避免列表分页/筛选边界导致找不到）
    conv = await getWaConversation(id, { showErrorMessage: false }).catch(
      () => undefined,
    );
  }
  if (!conv) {
    // 会话已创建/已存在但打不开（如当前用户无权查看、列表刷新失败）：明确 warning，不能静默或假装成功
    message.warning(CONVERSATION_OPEN_UNCONFIRMED_MESSAGE);
    return;
  }
  conversations.value = [conv, ...conversations.value.filter((x) => x.id !== id)];
  await nextTick();
  // 列表滚到顶部，保证新会话肉眼可见（列表很长时用户可能停在中间）
  if (listScrollRef.value) listScrollRef.value.scrollTop = 0;
  await openConversation(conv);
  await nextTick();
  focusComposer();
}

async function confirmNewChat() {
  if (newSending.value) return;
  if (!newForm.accountId) {
    message.warning('请选择发送号码');
    return;
  }
  // 确认时再完整校验一次；不通过只做行内提示，不发请求、不再弹 toast
  const check = validateNewChatInput(true);
  if (!check.ok) return;
  const accountId = newForm.accountId;
  const scan = isScanAccount(accountId);
  const seq = ++newChatReqSeq;
  newSending.value = true;
  try {
    let conversationId: number | undefined;
    let wasExisting = false;
    if (scan) {
      let verify: ChannelWaApi.NumberVerifyResult;
      try {
        verify = await verifyWaNumber(accountId, check.e164, {
          showErrorMessage: false,
        });
      } catch (e: any) {
        if (seq !== newChatReqSeq || !newOpen.value) return;
        // 校验请求异常 / 超时 / 403 / 停用账号等：优先后端中文业务文案，取不到再按暂时无法验证处理，绝不误判为未注册
        newPhoneError.value = apiErrorText(e, WA_VERIFY_UNAVAILABLE_MESSAGE);
        return;
      }
      // 输入 / 账号已变化或弹窗已关闭：丢弃旧响应
      if (seq !== newChatReqSeq || !newOpen.value) return;
      if (verify.status === 'existing') {
        // 已有会话也继续走 create：后端复用原会话，并把归档恢复到收件箱、补齐空会话 lastMessageTime；
        // 不能直接拿 existingConversationId 打开，否则归档会话发消息后可能在收件箱里找不到
        wasExisting = true;
      } else if (verify.status === 'unregistered') {
        newPhoneError.value = WA_NOT_REGISTERED_MESSAGE;
        return;
      } else if (verify.status === 'unknown') {
        newPhoneError.value = WA_VERIFY_UNAVAILABLE_MESSAGE;
        return;
      } else if (verify.status === 'unsupported') {
        // 官方账号不支持发送前预检：跳过校验直接创建（扫码账号理论上不会走到这里）
      } else if (verify.status !== 'registered') {
        newPhoneError.value = WA_VERIFY_UNAVAILABLE_MESSAGE;
        return;
      }
    }
    // 无论 verify 为 registered / unsupported / existing，都调用 create 兜底：
    // 已有会话不会重复创建，但会恢复归档 / 补齐空会话时间；已关闭全局错误提示，失败只在行内提示一次
    try {
      conversationId = await createWaConversation(accountId, check.digits, {
        showErrorMessage: false,
      });
    } catch (error: any) {
      if (seq !== newChatReqSeq || !newOpen.value) return;
      // 创建 / 兜底校验失败：行内提示一次（后端已返回友好文案），不再弹第二条 toast
      newPhoneError.value = apiErrorText(error, '创建会话失败，请稍后重试');
      return;
    }
    if (conversationId == null || seq !== newChatReqSeq || !newOpen.value) return;
    newOpen.value = false;
    if (wasExisting) {
      // 已有会话沿用原路径：刷新并打开，不改动用户当前的列表筛选；打不开时给出一次明确 warning
      const opened = await openConversationAfterCreate(conversationId);
      if (!opened) message.warning(CONVERSATION_OPEN_UNCONFIRMED_MESSAGE);
    } else {
      await focusNewConversation(conversationId, accountId);
    }
  } finally {
    newSending.value = false;
  }
}


// ===== 发送模板（窗口外，或主动联系新号码） =====
const tplOpen = ref(false);
const tplLoading = ref(false);
const templates = ref<ChannelWaApi.Template[]>([]);
const tplKey = ref<string>();
const tplParams = ref<string[]>([]);
const newTo = ref(''); // 主动联系新号码时填写
const newAccountId = ref<number>();
/** 模板弹窗里新号码的格式错误（行内展示，不弹重复 toast） */
const tplError = ref('');
const approved = computed(() =>
  templates.value.filter((t) => t.status === 'APPROVED'),
);
const chosen = computed(() =>
  approved.value.find((t) => `${t.name}|${t.language}` === tplKey.value),
);
watch(chosen, (t) => {
  tplParams.value = Array.from({ length: templateParamCount(t) }, () => '');
});

async function openTemplate(newChat = false, forAccount?: number) {
  const selected = accounts.value.find((a) => a.id === accountId.value);
  const officialFirst = waAccounts.value.find(
    (a) => a.authType !== 'evolution' && isNewChatAccountEnabled(a),
  )?.id;
  const acc = newChat
    ? (forAccount ??
      (selected &&
      isWa(selected) &&
      isNewChatAccountEnabled(selected) &&
      !isScanAccount(selected.id)
        ? selected.id
        : officialFirst))
    : current.value?.accountId;
  if (!acc) return;
  // 模板入口只对官方账号显示：扫码接入的号码没有模板，可直接发普通消息
  if (isScanAccount(acc)) {
    message.info('扫码接入的号码不支持模板消息，请直接发送消息');
    return;
  }
  newAccountId.value = acc;
  newTo.value = newChat ? '' : current.value!.waId;
  tplError.value = '';
  tplKey.value = undefined;
  tplOpen.value = true;
  tplLoading.value = true;
  try {
    templates.value = await getWaTemplates(acc);
  } finally {
    tplLoading.value = false;
  }
}

/** 窗口关闭又没有可用模板时，至少让用户把写好的正文复制出去换渠道发送 */
async function copyComposerForTemplate() {
  const body = text.value.trim();
  if (!body) {
    message.warning('输入框里还没有内容');
    return;
  }
  try {
    await navigator.clipboard.writeText(body);
    message.success('已复制，可粘贴到模板变量或邮件里');
  } catch {
    message.error('复制失败，请手动选择文字复制');
  }
}

const tplSending = ref(false);
async function sendTemplate() {
  if (tplSending.value) return;
  const t = chosen.value;
  if (!t) {
    message.warning('请选择模板');
    return;
  }
  if (tplParams.value.some((p) => !p.trim())) {
    message.warning('请填写全部模板变量');
    return;
  }
  const isNew = !current.value || newTo.value !== current.value.waId;
  let to = newTo.value;
  if (isNew) {
    // 新号码与新建会话同一套格式校验：区号需在支持列表、只允许数字/空格/+/-/()、含国家码 8~15 位
    const check = validateInternationalNewChatPhone(
      newTo.value,
      SUPPORTED_COUNTRY_CODES,
    );
    tplError.value = check.ok ? '' : check.error;
    if (!check.ok) return;
    to = check.digits;
  } else {
    tplError.value = '';
  }
  tplSending.value = true;
  try {
    const sent = await sendWaMessage({
      ...(isNew
        ? { accountId: newAccountId.value, to }
        : { conversationId: current.value!.id }),
      templateName: t.name,
      templateLanguage: t.language,
      templateParams: tplParams.value,
      templatePreview: templatePreview(t, tplParams.value),
    });
    message.success('模板消息已发送');
    tplOpen.value = false;
    await loadConversations(true);
    const conv = conversations.value.find((c) => c.id === sent.conversationId);
    if (conv) await openConversation(conv);
  } finally {
    tplSending.value = false;
  }
}

// ===== 展示 =====
const STATUS_ICON: Record<string, { label: string; text: string }> = {
  sent: { label: '已发送', text: '✓' },
  delivered: { label: '已送达', text: '✓✓' },
  read: { label: '已读', text: '✓✓' },
  failed: { label: '发送失败', text: '!' },
};
const MEDIA_LABEL: Record<string, string> = {
  image: '图片',
  video: '视频',
  audio: '语音',
  document: '文件',
  sticker: '表情',
};
const initials = (c: ChannelWaApi.Conversation) => {
  // 已关联 CRM 客户优先用客户名称/头像首字母（其次 WhatsApp 昵称，最后号码）
  const raw = (c.remarkName || cleanText(c.customerName) || cleanText(c.profileName) || c.waId || '?').trim();
  const ch = raw.replace(/^[+\s]+/, '').slice(0, 1);
  return (ch || '?').toUpperCase();
};
const AVATAR_GRADIENTS = [
  'linear-gradient(180deg, #FFAB2E 0%, #FF9500 100%)', // 琥珀橙
  'linear-gradient(180deg, #FF6259 0%, #FF3B30 100%)', // 珊瑚红
  'linear-gradient(180deg, #3395FF 0%, #007AFF 100%)', // 苹果蓝
  'linear-gradient(180deg, #4CD964 0%, #28CD41 100%)', // 翡翠绿
  'linear-gradient(180deg, #C678F0 0%, #AF52DE 100%)', // 鸢尾紫
  'linear-gradient(180deg, #7472E8 0%, #5856D6 100%)', // 靛青蓝
  'linear-gradient(180deg, #2AD4CB 0%, #00B5AD 100%)', // 湖水青
  'linear-gradient(180deg, #FF5C85 0%, #FF2D55 100%)', // 玫瑰粉
];
const avatarBg = (c: ChannelWaApi.Conversation) => {
  const seed = String(c.remarkName || c.customerName || c.profileName || c.waId || c.id || '');
  let h = 0;
  for (let i = 0; i < seed.length; i++) h = (h * 31 + seed.charCodeAt(i)) >>> 0;
  return AVATAR_GRADIENTS[h % AVATAR_GRADIENTS.length];
};
const smartTime = (t?: number | string) => {
  if (!t) return '';
  const ms = toMs(t);
  if (!ms) return '';
  const d = new Date(ms);
  const now = new Date();
  if (
    d.getFullYear() === now.getFullYear() &&
    d.getMonth() === now.getMonth() &&
    d.getDate() === now.getDate()
  ) {
    return fmtDateTime(t, 'HH:mm');
  }
  const yest = new Date(now);
  yest.setDate(now.getDate() - 1);
  if (
    d.getFullYear() === yest.getFullYear() &&
    d.getMonth() === yest.getMonth() &&
    d.getDate() === yest.getDate()
  ) {
    return '昨天';
  }
  return fmtDateTime(t, 'MM-DD');
};
/** 隐藏了手机号的 WhatsApp 联系人：waId 是「隐藏编号@lid」，不是号码 */
const hiddenNumber = (c?: { waId?: string }) => !!c?.waId?.endsWith('@lid');
/** 隐藏号码联系人很多时用隐藏编号末 4 位区分 */
const waNumber = (c: ChannelWaApi.Conversation) =>
  c.group
    ? 'WhatsApp 群聊'
    : hiddenNumber(c)
      ? `隐藏号码联系人 ·${c.waId.replace('@lid', '').slice(-4)}`
      : `+${c.waId}`;
const contact = (c: ChannelWaApi.Conversation) =>
  cleanText(c.profileName) ||
  (isWa(c)
    ? waNumber(c)
    : c.platform === 'web'
      ? `官网访客 ${c.waId.slice(-4).toUpperCase()}`
      : `${plat(c).label} 用户`);

/**
 * 会话展示名（列表/聊天窗标题）：
 * 备注名（业务员手动设置）> 已关联 CRM 客户名称 > 未关联客户时展示完整国际电话号码（+86…）。
 * 群聊仍优先展示群名称。
 */
const convTitle = (c: ChannelWaApi.Conversation) =>
  pickConversationTitle(
    c,
    hiddenNumber(c) && isWa(c)
      ? `隐藏号码联系人 ·${c.waId.replace('@lid', '').slice(-4)}`
      : contact(c) || '未知号码',
  );
const hm = (t?: number | string) => fmtDateTime(t, 'HH:mm');
const md = (t?: number | string) => fmtDateTime(t, 'MM-DD');
</script>

<template>
  <Page
    auto-content-height
    :class="{ 'apple-im': embedded }"
    :content-class="embedded ? '!p-0' : undefined"
  >
    <div
      v-if="
        !accountsLoading &&
        accounts.length === 0 &&
        conversations.length === 0 &&
        listFilter === 'all'
      "
      class="flex h-full items-center justify-center rounded bg-white"
    >
      <Empty description="还没有绑定 WhatsApp、Facebook 或 Instagram 账号">
        <Button type="primary" @click="router.push('/v3/channel')"
          >去绑定账号</Button
        >
      </Empty>
    </div>

    <div v-else class="im-panes relative flex h-full gap-3">
      <!-- 实时连接状态：断线时整页可见，重连后自动消失（不依赖是否选中了某个会话） -->
      <div
        v-if="liveBannerVisible"
        class="im-live-banner"
        role="status"
        aria-live="polite"
      >
        <span class="im-live-banner__dot"></span>
        <span>实时连接已断开，正在重连…（期间每 10 秒自动刷新）</span>
        <button type="button" class="im-live-banner__retry" @click="reconnectNow">
          立即重连
        </button>
      </div>

      <!-- 会话列表 -->
      <div
        class="im-list flex shrink-0 flex-col overflow-hidden rounded-xl border border-solid border-[#E5E5EA] bg-white"
        :class="narrow ? (current ? 'hidden' : 'w-full') : 'w-80'"
      >
        <div class="im-list-header flex flex-col gap-2.5 px-3.5 pt-3.5 pb-2">
          <div class="flex items-center gap-2">
            <h2
              class="m-0 min-w-0 flex-1 truncate text-[19px] font-bold tracking-tight text-[#1D1D1F]"
            >
              {{ listTitle }}
            </h2>
            <Popover
              v-if="props.view !== 'team'"
              :open="batchAiPopOpen"
              trigger="click"
              placement="bottomRight"
              :arrow="false"
              @open-change="
                (v: boolean) => {
                  if (batchAiStatus.totalCount === 0 || batchAiSaving) {
                    batchAiPopOpen = false;
                    return;
                  }
                  batchAiPopOpen = v;
                }
              "
            >
              <template #content>
                <div class="im-batch-ai-card">
                  <div class="flex items-start gap-2.5">
                    <span
                      class="im-batch-ai-icon"
                      :class="batchAiAllOn ? 'is-off' : 'is-on'"
                    >
                      <IconifyIcon
                        :icon="batchAiAllOn ? 'lucide:pause-circle' : 'lucide:sparkles'"
                        class="size-4"
                      />
                    </span>
                    <div class="min-w-0 flex-1">
                      <div class="text-[13.5px] font-bold text-[#1D1D1F]">
                        {{ batchAiAllOn ? '关闭全部 AI 托管' : '开启全部 AI 托管' }}
                      </div>
                      <div class="mt-0.5 text-[11.5px] text-[#636366] tabular-nums">
                        {{ batchAiScopeLabel }} · 共 <b>{{ batchAiStatus.totalCount }}</b> 个（已开 {{ batchAiStatus.enabledCount }}）
                      </div>
                    </div>
                  </div>
                  <p class="m-0 mt-2.5 text-[12px] leading-relaxed text-[#48484A]">
                    {{
                      batchAiAllOn
                        ? '关闭后将转为人工接待，AI 暂停自动回复所有私聊与群聊消息。'
                        : '开启后将按「AI 助手 → 设底线并上岗」里的接待设置自动回复范围内所有私聊与群聊消息。'
                    }}
                  </p>
                  <div class="mt-3 grid grid-cols-2 gap-2">
                    <button
                      type="button"
                      class="im-batch-ai-btn im-batch-ai-btn--cancel"
                      :disabled="batchAiSaving"
                      @click="batchAiPopOpen = false"
                    >
                      取消
                    </button>
                    <button
                      type="button"
                      class="im-batch-ai-btn"
                      :class="
                        batchAiAllOn
                          ? 'im-batch-ai-btn--dark'
                          : 'im-batch-ai-btn--primary'
                      "
                      :disabled="batchAiSaving"
                      @click="toggleBatchAi(!batchAiAllOn)"
                    >
                      {{
                        batchAiSaving
                          ? '处理中…'
                          : batchAiAllOn
                            ? '确认关闭'
                            : '确认开启'
                      }}
                    </button>
                  </div>
                </div>
              </template>
              <Tooltip :title="batchAiPopOpen ? '' : batchAiTooltip">
                <label
                  class="im-ai-toggle im-ai-toggle--global whitespace-nowrap"
                  :class="{
                    'is-disabled': batchAiStatus.totalCount === 0,
                    'is-on': batchAiAllOn,
                  }"
                  @click.prevent
                >
                  <Switch
                    size="small"
                    :checked="batchAiAllOn"
                    :disabled="batchAiStatus.totalCount === 0"
                    :loading="batchAiSaving"
                    aria-label="全部对话 AI 托管总开关"
                    @click.stop="requestBatchAiConfirm"
                  />
                  <span>全AI托管</span>
                </label>
              </Tooltip>
            </Popover>
            <Dropdown v-if="waAccounts.length > 0" trigger="click">
              <button
                type="button"
                class="im-new-btn"
                aria-label="新建会话或群聊"
                title="新建会话或群聊"
              >
                <IconifyIcon icon="lucide:plus" class="size-4" />
              </button>
              <template #overlay>
                <Menu @click="onNewMenu">
                  <MenuItem key="private">
                    <span class="inline-flex items-center gap-2">
                      <IconifyIcon icon="lucide:message-square-plus" class="size-3.5 text-[#007AFF]" />
                      <span>发起私聊</span>
                    </span>
                  </MenuItem>
                  <MenuItem key="group">
                    <span class="inline-flex items-center gap-2">
                      <IconifyIcon icon="lucide:users" class="size-3.5 text-[#28CD41]" />
                      <span>新建群聊</span>
                    </span>
                  </MenuItem>
                </Menu>
              </template>
            </Dropdown>
          </div>

          <!-- iOS 风格无边框圆角搜索栏 -->
          <div class="im-search-box">
            <IconifyIcon icon="lucide:search" class="im-search-box__icon" />
            <input
              v-model="keyword"
              type="search"
              class="im-search-box__input"
              placeholder="搜索客户、号码、备注名"
              aria-label="搜索会话"
              @keydown.enter="loadConversations()"
              @search="loadConversations()"
            />
            <button
              v-if="keyword"
              type="button"
              class="im-search-box__clear"
              aria-label="清空搜索"
              @click="
                keyword = '';
                loadConversations();
              "
            >
              <IconifyIcon icon="lucide:x" class="size-3" />
            </button>
          </div>

          <Select
            v-if="!embedded"
            v-model:value="accountId"
            size="small"
            :options="accountOptions"
          />
          <slot name="list-controls"></slot>

          <div class="im-status-pills" role="group" aria-label="会话状态">
            <button
              v-for="s in STATUS_FILTER"
              :key="s.value || 'all'"
              type="button"
              class="im-status-pill"
              :class="{ on: statusFilter === s.value }"
              @click="statusFilter = s.value"
            >
              {{ s.value ? s.label : '全部' }}
            </button>
          </div>

          <div
            class="im-list-tabs flex"
            role="tablist"
            aria-label="会话筛选"
          >
            <button
              v-for="f in FILTER_OPTIONS"
              :key="f.value"
              type="button"
              role="tab"
              :aria-selected="listFilter === f.value"
              class="im-list-tab"
              :class="{ 'is-active': listFilter === f.value }"
              @click="listFilter = f.value as any"
            >
              {{ f.label }}
            </button>
          </div>
        </div>

        <div ref="listScrollRef" class="im-list-scroll flex-1 overflow-auto pb-2" role="listbox" aria-label="会话列表">
          <Spin :spinning="listLoading">
            <div
              v-if="listLoadError"
              class="flex flex-col items-center justify-center gap-2.5 px-6 py-14 text-center"
            >
              <div
                class="grid size-11 place-items-center rounded-2xl bg-[#FFECEB] text-[#D70015]"
              >
                <IconifyIcon icon="lucide:wifi-off" class="size-5" />
              </div>
              <div class="text-[13px] text-[#636366]">
                {{ listLoadError }}
              </div>
              <button
                type="button"
                class="im-pill-action im-pill-action--link !h-7 !text-[12px]"
                @click="loadConversations()"
              >
                重新加载
              </button>
            </div>
            <div
              v-else-if="conversations.length === 0"
              class="flex flex-col items-center justify-center gap-2 px-6 py-14 text-center"
            >
              <div
                class="grid size-11 place-items-center rounded-2xl bg-black/[0.04] text-[#636366]"
              >
                <IconifyIcon icon="lucide:inbox" class="size-5" />
              </div>
              <div class="text-[13px] text-[#636366]">
                {{ emptyDescription }}
              </div>
              <button
                v-if="keyword || listFilter !== 'all' || statusFilter !== 'open'"
                type="button"
                class="im-pill-action im-pill-action--link !mt-1 !h-7 !text-[12px]"
                @click="
                  keyword = '';
                  listFilter = 'all';
                  statusFilter = 'open';
                  loadConversations();
                "
              >
                清空筛选
              </button>
            </div>
            <div
              v-for="c in conversations"
              :key="c.id"
              :aria-label="`打开会话 ${convTitle(c)}`"
              class="im-contact flex cursor-pointer items-start gap-3"
              :class="{ 'im-selected': current?.id === c.id }"
              role="option"
              tabindex="0"
              :aria-selected="current?.id === c.id"
              @click="openConversation(c)"
              @keydown.enter.prevent="openConversation(c)"
              @keydown.space.prevent="openConversation(c)"
            >
              <img
                v-if="c.avatarUrl"
                :src="c.avatarUrl"
                loading="lazy"
                alt=""
                class="im-avatar im-avatar--md"
              />
              <span
                v-else
                class="im-avatar im-avatar--md"
                :style="{ background: avatarBg(c) }"
                aria-hidden="true"
                >{{ initials(c) }}</span
              >
              <div class="flex min-w-0 flex-1 flex-col gap-0.5">
                <!-- 第一行：联系人名称 + 右侧智能时间 -->
                <div class="flex items-center justify-between gap-2">
                  <span
                    class="min-w-0 flex-1 truncate text-[14px] font-semibold leading-5 text-[#1D1D1F]"
                  >
                    <IconifyIcon
                      v-if="c.starred"
                      icon="lucide:star"
                      class="mr-1 inline size-3.5 align-[-2px] text-amber-500"
                    />
                    <IconifyIcon
                      v-if="c.group"
                      icon="lucide:users"
                      class="mr-1 inline size-3.5 align-[-2px] text-[#6E6E73]"
                    />{{ convTitle(c) }}
                  </span>
                  <span
                    class="shrink-0 text-[11.5px] tabular-nums"
                    :class="
                      c.unreadCount
                        ? 'font-semibold text-[#007AFF]'
                        : 'text-[#8E8E93]'
                    "
                    >{{ smartTime(c.lastMessageTime) }}</span
                  >
                </div>

                <!-- 第二行：最新消息摘要 + 蓝色未读角标 -->
                <div class="flex items-center justify-between gap-2">
                  <span class="min-w-0 flex-1 truncate text-[12.5px] leading-[18px] text-[#6E6E73]">
                    <span v-if="c.teamPublic" class="mr-1 font-medium text-[#FF9500]"
                      >[公开]</span
                    ><span
                      v-if="teamView && c.handlerName"
                      class="mr-1 font-medium text-[#007AFF]"
                      >[{{ c.handlerName }}]</span
                    >{{ friendlyMessagePreview(c.lastMessagePreview, '暂未发送消息') }}
                  </span>
                  <span
                    v-if="c.unreadCount"
                    class="flex h-[18px] min-w-[18px] shrink-0 items-center justify-center rounded-full bg-[#007AFF] px-1.5 text-[11px] font-semibold text-white tabular-nums"
                  >
                    {{ c.unreadCount > 99 ? '99+' : c.unreadCount }}
                  </span>
                </div>

                <!-- 第三行：渠道品牌色标签 + 客户所在国家与当地时间 + AI 接待状态 + 等级/优先级药丸 -->
                <div class="mt-0.5 flex flex-wrap items-center gap-x-2 gap-y-1">
                  <span
                    class="text-[11px] font-semibold leading-4"
                    :style="{
                      color: PLATFORM_DOT[c.platform || 'whatsapp'] || '#007AFF',
                    }"
                  >
                    {{
                      props.accountId
                        ? c.group
                          ? '群聊'
                          : plat(c).label
                        : accountName(c.accountId) || plat(c).label
                    }}
                  </span>
                  <span
                    v-if="!c.group && convLocationClock(c)"
                    class="inline-flex shrink-0 items-center gap-1 whitespace-nowrap text-[11px] leading-4"
                    :title="`${convLocationClock(c)?.country}当地时间 ${convLocationClock(c)?.time}（${convLocationClock(c)?.statusText}）`"
                  >
                    <span>{{ convLocationClock(c)?.flag }}</span>
                    <span class="text-[#3A3A3C]">{{ convLocationClock(c)?.country }}</span>
                    <span class="font-medium tabular-nums text-[#1D1D1F]">{{
                      convLocationClock(c)?.time
                    }}</span>
                    <span
                      :class="
                        convLocationClock(c)?.isWorkTime
                          ? 'text-[#15803D]'
                          : 'text-[#86868B]'
                      "
                    >
                      {{ convLocationClock(c)?.statusText }}
                    </span>
                  </span>
                  <span
                    v-if="c.aiEnabled"
                    class="rounded-full bg-[#F3EEFF] px-1.5 text-[10.5px] font-medium leading-[17px] text-[#7C3AED]"
                    >AI 接待中</span
                  >
                  <span
                    v-if="(c.priority ?? 0) > 0"
                    class="rounded-full px-1.5 text-[10.5px] font-medium leading-[17px]"
                    :style="{
                      color: priorityMeta(c.priority)?.color,
                      background: `${priorityMeta(c.priority)?.color}14`,
                    }"
                  >
                    {{ priorityMeta(c.priority)?.label }}
                  </span>
                  <span
                    v-if="c.customerLevel"
                    class="rounded-full bg-[#FFF4E0] px-1.5 text-[10.5px] font-medium leading-[17px] text-[#B25E00]"
                    >{{ levelLabel(c.customerLevel) }}</span
                  >
                  <span
                    v-if="(!statusFilter || searchedKeyword) && c.status && c.status !== 'open'"
                    class="rounded-full bg-black/[0.05] px-1.5 text-[10.5px] leading-[17px] text-[#6E6E73]"
                  >
                    {{ statusLabel(c.status) }}
                  </span>
                </div>
              </div>
            </div>
            <div v-if="convHasMore" class="mt-2 flex justify-center pb-2">
              <button
                type="button"
                class="im-pill-action im-pill-action--soft"
                :disabled="loadingMoreConvs"
                @click="loadMoreConversations()"
              >
                {{ loadingMoreConvs ? '加载中…' : '加载更多会话' }}
              </button>
            </div>
          </Spin>
        </div>
      </div>

      <!-- 聊天区 -->
      <div
        class="im-thread min-w-0 flex-1 flex-col overflow-hidden rounded-xl border border-solid border-[#E5E5EA] bg-white"
        :class="narrow && !current ? 'hidden' : 'flex'"
      >
        <div
          v-if="!current"
          class="flex h-full flex-col items-center justify-center gap-3 px-6 text-center"
        >
          <div class="im-empty-glyph">
            <IconifyIcon icon="lucide:messages-square" class="size-7" />
          </div>
          <div class="text-[16px] font-semibold text-[#1D1D1F]">
            选择一个会话开始沟通
          </div>
          <div class="max-w-xs text-[13px] leading-relaxed text-[#86868B]">
            左侧选择客户消息即可查看上下文，支持 AI 自动接待、多语言互译与知识库辅助起草。
          </div>
        </div>
        <template v-else>
          <div
            class="im-toolbar flex shrink-0 flex-wrap items-center justify-between gap-x-3 gap-y-2 px-5 py-3"
            :class="narrow ? '!px-3' : ''"
          >
            <div class="flex min-w-[220px] flex-1 items-center gap-3">
              <Button
                v-if="narrow"
                type="text"
                shape="circle"
                size="small"
                class="shrink-0"
                aria-label="返回会话列表"
                @click="backToList"
              >
                <IconifyIcon icon="lucide:chevron-left" class="size-5" />
              </Button>
              <img
                v-if="current.avatarUrl"
                :src="current.avatarUrl"
                alt=""
                class="im-avatar im-avatar--md"
              />
              <span
                v-else
                class="im-avatar im-avatar--md"
                :style="{ background: avatarBg(current) }"
                aria-hidden="true"
                >{{ initials(current) }}</span
              >
              <div class="min-w-0 flex-1">
                <div class="flex flex-wrap items-center gap-x-1.5 gap-y-1">
                  <div class="flex min-w-0 max-w-full items-center gap-1">
                    <span
                      class="truncate text-[16px] font-bold leading-6 tracking-tight text-[#1D1D1F]"
                      :title="convTitle(current)"
                    >
                      {{ convTitle(current) }}
                    </span>
                    <button
                      type="button"
                      class="im-icon-ghost shrink-0"
                      :aria-label="remarkTitle"
                      :title="remarkTitle"
                      @click="openRemark"
                    >
                      <IconifyIcon icon="lucide:pencil" class="size-3.5" />
                    </button>
                  </div>
                  <button
                    v-if="current.customerName"
                    type="button"
                    class="im-crm-chip im-crm-chip--blue max-w-[180px] truncate"
                    @click="
                      router.push({
                        path: '/v3/crm',
                        query: { customerId: String(current.customerId) },
                      })
                    "
                  >
                    客户 · {{ cleanText(current.customerName) }}
                  </button>
                  <button
                    v-else-if="current.clueName"
                    type="button"
                    class="im-crm-chip im-crm-chip--teal max-w-[180px] truncate"
                    @click="
                      router.push({ path: '/v3/crm', query: { triage: '1' } })
                    "
                  >
                    待甄别 · {{ cleanText(current.clueName) }}
                  </button>
                  <button
                    v-if="!current.customerId && !current.group && !readOnly"
                    type="button"
                    class="im-crm-chip im-crm-chip--blue shrink-0"
                    :disabled="capturingCustomer"
                    title="从会话内容自动提取买家姓名、国家、邮箱、WhatsApp与产品需求并建档为正式客户"
                    @click="handleCaptureToCustomer"
                  >
                    {{ capturingCustomer ? '收录中…' : '+ 收录为客户' }}
                  </button>
                </div>
                <div
                  class="mt-1 flex flex-wrap items-center gap-x-2 gap-y-1 text-[12px] leading-5 text-[#86868B]"
                >
                  <span class="shrink-0 whitespace-nowrap">{{ plat(current).label }}</span>
                  <span
                    v-if="currentLocationClock"
                    class="inline-flex shrink-0 items-center gap-1 whitespace-nowrap rounded-full bg-[#F2F2F7] px-2 py-0.5 text-[11.5px] leading-4 text-[#3A3A3C]"
                    :title="`${currentLocationClock.country}当地时间 ${currentLocationClock.time}（${currentLocationClock.statusText}）`"
                  >
                    <span>{{ currentLocationClock.flag }}</span>
                    <span class="font-medium">{{ currentLocationClock.country }}</span>
                    <span class="font-semibold tabular-nums text-[#1D1D1F]">{{
                      currentLocationClock.time
                    }}</span>
                    <span
                      :class="
                        currentLocationClock.isWorkTime
                          ? 'font-medium text-[#15803D]'
                          : 'text-[#6E6E73]'
                      "
                    >
                      {{ currentLocationClock.statusText }}
                    </span>
                  </span>
                  <template v-if="isWa(current) && hiddenNumber(current)">
                    <span class="text-[#C7C7CC]">·</span>
                    <Tooltip
                      title="对方在 WhatsApp 上隐藏了手机号，可以照常收发消息；对方之后带上号码时会自动合并到号码会话"
                    >
                      <span class="shrink-0 cursor-help whitespace-nowrap">隐藏号码</span>
                    </Tooltip>
                  </template>
                  <template v-else-if="current.group">
                    <span class="text-[#C7C7CC]">·</span>
                    <span class="shrink-0 whitespace-nowrap">群聊</span>
                  </template>
                  <template v-else-if="isWa(current)">
                    <span class="text-[#C7C7CC]">·</span>
                    <span class="shrink-0 whitespace-nowrap tabular-nums">+{{ current.waId }}</span>
                  </template>
                  <span
                    v-if="current.remarkName"
                    class="max-w-[160px] truncate text-[#A1A1A6]"
                    >（{{ contact(current) }}）</span
                  >
                  <span class="text-[#C7C7CC]">·</span>
                  <Tooltip
                    v-if="current.windowOpen"
                    :title="`回复窗口在 ${fmtDateTime(current.windowExpireTime)} 关闭`"
                  >
                    <span class="inline-flex shrink-0 items-center gap-1 whitespace-nowrap text-[#248A3D]">
                      <span class="size-1.5 rounded-full bg-[#34C759]"></span>
                      24h 窗口内
                    </span>
                  </Tooltip>
                  <span
                    v-else
                    class="inline-flex shrink-0 items-center gap-1 whitespace-nowrap text-[#C93400]"
                  >
                    <span class="size-1.5 rounded-full bg-[#FF9500]"></span>
                    {{ isWa(current) ? '仅可发模板' : '等待客户来信' }}
                  </span>
                  <!-- 窄屏没有右侧客户栏时，阶段在这里快捷改 -->
                  <span
                    v-if="current.customerId && customerStage !== undefined"
                    class="contents xl:hidden"
                  >
                    <Select
                      :value="customerStage"
                      size="small"
                      class="w-24"
                      :options="
                        stageOptions().map((o) => ({
                          label: o.label,
                          value: o.value,
                        }))
                      "
                      @change="(v: any) => changeStage(Number(v))"
                    />
                  </span>
                </div>
              </div>
            </div>

            <!-- 顶栏右侧：AI 托管开关 + 转交 + 收藏 + 更多 + 标为已解决 -->
            <div class="flex shrink-0 flex-wrap items-center gap-1.5">
              <Tooltip
                :title="
                  live
                    ? '实时推送已连接，新消息会立即出现'
                    : '消息连接恢复中，将自动刷新最新消息'
                "
              >
                <span
                  class="inline-block size-2 rounded-full"
                  :class="live ? 'bg-[#34C759]' : 'bg-[#D1D1D6]'"
                ></span>
              </Tooltip>

              <label
                v-if="isWa(current)"
                class="im-ai-toggle whitespace-nowrap"
                :title="aiReplyLabel"
              >
                <Switch
                  size="small"
                  :checked="!!current.aiEnabled"
                  :disabled="readOnly"
                  :loading="aiSaving"
                  :aria-label="aiReplyLabel"
                  @change="(v) => toggleConversationAi(!!v)"
                />
                <span>AI 托管</span>
              </label>

              <Tag
                v-if="currentSuppressed && isWa(current)"
                color="red"
                class="m-0 !rounded-full"
                title="该客户在发送策略黑名单：AI 不会自动回复，外发消息会被拦截；到「AI 助手 → 设底线并上岗 → 黑名单」可移出"
              >
                已拉黑
              </Tag>

              <Tag v-if="readOnly" color="orange" class="m-0 !rounded-full"
                >同事公开 · 只读</Tag
              >

              <button
                v-if="!readOnly"
                type="button"
                class="im-pill-action im-pill-action--soft"
                :title="
                  current.handlerName
                    ? `当前处理人：${current.handlerName}，点击转交给其他同事`
                    : '转交给同事'
                "
                @click="openTransfer"
              >
                转交
              </button>

              <Tooltip :title="current.starred ? '取消收藏' : '收藏会话'">
                <button
                  type="button"
                  class="im-circle-action"
                  :class="{ 'is-starred': current.starred }"
                  :aria-label="current.starred ? '取消收藏' : '收藏会话'"
                  @click="toggleStar(current)"
                >
                  <IconifyIcon icon="lucide:star" class="size-4" />
                </button>
              </Tooltip>

              <Dropdown v-if="!readOnly" :trigger="['click']">
                <button
                  type="button"
                  class="im-circle-action"
                  aria-label="更多操作"
                >
                  <IconifyIcon icon="lucide:ellipsis" class="size-4" />
                </button>
                <template #overlay>
                  <Menu @click="(e: any) => onMenu(String(e.key))">
                    <MenuItem v-if="current.status === 'pending'" key="status-open" @click="setStatus('open')">
                      回到进行中
                    </MenuItem>
                    <MenuItem v-else-if="current.status !== 'resolved'" key="status-pending" @click="setStatus('pending')">
                      标为待处理
                    </MenuItem>
                    <MenuItem key="archive">{{
                      current.archived ? '移出归档' : '归档会话'
                    }}</MenuItem>
                    <MenuItem key="remark">设置备注名</MenuItem>
                    <MenuItem key="transfer">转交给同事</MenuItem>
                    <MenuItem key="team-public">{{
                      current.teamPublic ? '取消公开给团队' : '公开给团队'
                    }}</MenuItem>
                  </Menu>
                </template>
              </Dropdown>

              <template v-if="readOnly"></template>
              <button
                v-else-if="current.status === 'resolved'"
                type="button"
                class="im-pill-action im-pill-action--soft"
                @click="setStatus('open')"
              >
                重新打开
              </button>
              <button
                v-else
                type="button"
                class="im-pill-action im-pill-action--primary"
                @click="setStatus('resolved')"
              >
                标为已解决
              </button>
            </div>
          </div>

          <div
            ref="chatBox"
            class="im-messages flex-1 overflow-auto bg-[#F5F5F8] px-6 py-5"
          >
            <AiHealthBanner />
        <div
          v-if="chatLoadError"
          class="mb-3 flex items-center justify-between gap-3 rounded-2xl border border-solid border-[#FF9500]/30 bg-[#FFF8EB] px-3.5 py-2.5 text-[13px] text-[#9A5B00]"
        >
          <span class="inline-flex items-center gap-2">
            <IconifyIcon
              icon="lucide:alert-triangle"
              class="size-4 shrink-0 text-[#FF9500]"
            />
            {{ chatLoadError }}
          </span>
          <button
            type="button"
            class="im-pill-action im-pill-action--primary shrink-0"
            @click="retryOpenConversation"
          >
            重试
          </button>
        </div>
            <div v-if="messages.length" class="mb-3 flex justify-center">
              <button
                type="button"
                class="im-pill-action im-pill-action--soft"
                :disabled="loadingEarlier"
                @click="loadEarlier()"
              >
                {{ loadingEarlier ? '加载中…' : '加载更早消息' }}
              </button>
            </div>
            <Spin :spinning="chatLoading">
              <template v-for="it in timeline" :key="it.key">
                <div
                  v-if="it.kind === 'event' && it.ev.kind === 'activity'"
                  class="mb-3 flex justify-center"
                >
                  <span
                    class="rounded-full bg-[#EEF0F3] px-3 py-1 text-xs text-[#6E6E73]"
                    >{{ it.ev.content }} · {{ hm(it.ev.createTime) }}</span
                  >
                </div>
                <div
                  v-else-if="it.kind === 'event'"
                  class="mb-3 flex justify-end"
                >
                  <div
                    class="cg-bubble max-w-[70%] rounded-[18px] bg-[rgba(255,204,0,0.18)] px-3.5 py-2.5 text-sm leading-[22px] text-[#5C3B00]"
                  >
                    <div
                      class="mb-1 flex items-center gap-2 text-[11px] font-semibold text-[#A05A00]"
                    >
                      <IconifyIcon icon="lucide:lock" class="size-3" />内部备注
                      · 客户看不到
                    </div>
                    <div class="whitespace-pre-wrap break-words">
                      {{ cleanText(it.ev.content) }}
                    </div>
                    <div
                      class="mt-1 flex items-center justify-end gap-2 text-[11px] text-[#A05A00]/80"
                    >
                      <span
                        >{{ it.ev.userName }} · {{ md(it.ev.createTime) }}
                        {{ hm(it.ev.createTime) }}</span
                      >
                      <a
                        v-if="String(it.ev.userId) === String(myUserId)"
                        class="!text-[#A05A00] underline"
                        @click="removeNote(it.ev)"
                        >删除</a
                      >
                    </div>
                  </div>
                </div>
                <div
                  v-else-if="it.kind === 'msg'"
                  class="im-msg-wrap group relative mb-4 flex flex-col"
                  :class="
                    it.m.direction === 2 ? 'items-end' : 'items-start'
                  "
                >
                  <div
                    class="im-msg-actions absolute z-10 hidden items-center gap-1 rounded-full border border-solid border-black/[0.06] bg-white px-1.5 py-1 shadow-sm group-hover:flex"
                    :class="
                      it.m.direction === 2
                        ? 'right-1 -top-2'
                        : 'left-1 -top-2'
                    "
                  >
                    <button
                      type="button"
                      class="im-msg-action"
                      title="复制消息内容"
                      @click="copyMessage(it.m)"
                    >
                      <IconifyIcon icon="lucide:copy" class="size-3" />
                      <span>复制</span>
                    </button>
                    <button
                      type="button"
                      class="im-msg-action"
                      title="引用到输入框"
                      @click="quoteMessage(it.m)"
                    >
                      <IconifyIcon icon="lucide:quote" class="size-3" />
                      <span>引用</span>
                    </button>
                    <button
                      type="button"
                      class="im-msg-action"
                      title="转发到其他会话"
                      @click="openForward(it.m)"
                    >
                      <IconifyIcon icon="lucide:forward" class="size-3" />
                      <span>转发</span>
                    </button>
                    <button
                      type="button"
                      class="im-msg-action"
                      title="收藏优质回复到话术库（AI 自动提炼标题、分类与变量）"
                      @click="openSaveMessageToScript(it.m)"
                    >
                      <IconifyIcon icon="lucide:star" class="size-3 text-[#FF9500]" />
                      <span>加入话术库</span>
                    </button>
                  </div>
                  <div
                    class="cg-bubble im-bubble max-w-[72%] px-4 py-2.5 text-[14px] leading-[22px]"
                    :class="
                      it.m.direction === 2
                        ? it.m.aiGenerated
                          ? 'im-bubble--ai [&_a]:text-white [&_a]:underline'
                          : 'im-bubble--out [&_a]:text-white [&_a]:underline'
                        : 'im-bubble--in'
                    "
                  >
                    <!-- 群聊：标出是群里哪位成员发的 -->
                    <div
                      v-if="
                        current?.group &&
                        it.m.direction !== 2 &&
                        (it.m.senderName || it.m.senderWaId)
                      "
                      class="mb-0.5 text-xs font-semibold text-[#0071E3]"
                    >
                      {{
                        it.m.senderName ||
                        (it.m.senderWaId?.endsWith('@lid')
                          ? '群成员'
                          : `+${it.m.senderWaId}`)
                      }}
                    </div>
                    <MessageImage
                      v-if="isWa(current) && it.m.type === 'image'"
                      :message="it.m"
                    />
                    <MessageVideo
                      v-else-if="isWa(current) && it.m.type === 'video'"
                      :message="it.m"
                    />
                    <MessageAudio
                      v-else-if="isWa(current) && it.m.type === 'audio'"
                      :message="it.m"
                    />
                    <MessageSticker
                      v-else-if="
                        isWa(current) &&
                        (it.m.type === 'sticker' ||
                          it.m.type === 'lottieStickerMessage')
                      "
                      :message="it.m"
                    />
                    <MessageContact
                      v-else-if="it.m.type === 'contacts'"
                      :message="it.m"
                      @start-chat="startChatFromContact"
                    />
                    <MessageLocation
                      v-else-if="it.m.type === 'location'"
                      :message="it.m"
                    />
                    <template v-else-if="MEDIA_LABEL[it.m.type]">
                      <a
                        v-if="isImage(it.m)"
                        :href="it.m.fileUrl"
                        target="_blank"
                        rel="noopener"
                      >
                        <img
                          :src="it.m.fileUrl"
                          class="mb-1 max-h-60 max-w-full rounded"
                          loading="lazy"
                          decoding="async"
                          alt=""
                        />
                      </a>
                      <div
                        v-else
                        class="mb-1.5 flex items-center justify-between gap-2.5 rounded-xl px-3 py-2 text-xs"
                        :class="
                          it.m.direction === 2
                            ? 'bg-white/18 text-white'
                            : 'bg-[#F5F5F7] text-[#1D1D1F]'
                        "
                      >
                        <div class="flex min-w-0 flex-1 items-center gap-2">
                          <span
                            class="shrink-0 rounded-md px-1.5 py-0.5 text-[10px] font-bold"
                            :style="{
                              background: fileBadgeMeta(
                                it.m.fileName,
                                it.m.mimeType,
                              ).bg,
                              color: fileBadgeMeta(
                                it.m.fileName,
                                it.m.mimeType,
                              ).color,
                            }"
                          >
                            {{
                              fileBadgeMeta(it.m.fileName, it.m.mimeType).label
                            }}
                          </span>
                          <div class="min-w-0 flex-1">
                            <div class="truncate font-medium">
                              {{ it.m.fileName || MEDIA_LABEL[it.m.type] }}
                            </div>
                            <div
                              v-if="it.m.fileSize"
                              class="text-[11px] opacity-75 tabular-nums"
                            >
                              {{ formatFileSize(it.m.fileSize) }}
                            </div>
                          </div>
                        </div>
                        <a
                          v-if="it.m.fileUrl"
                          :href="it.m.fileUrl"
                          target="_blank"
                          rel="noopener"
                          class="shrink-0 font-semibold"
                          :class="
                            it.m.direction === 2
                              ? '!text-white underline'
                              : '!text-[#0071E3] hover:underline'
                          "
                          >下载</a
                        >
                        <Button
                          v-else-if="it.m.mediaId || it.m.direction === 1"
                          size="small"
                          type="link"
                          class="!h-auto shrink-0 !p-0 !text-xs"
                          :loading="mediaLoading === it.m.id"
                          @click="loadMedia(it.m)"
                        >
                          {{
                            it.m.type === 'image' || it.m.type === 'sticker'
                              ? '查看'
                              : '下载'
                          }}
                        </Button>
                      </div>
                    </template>
                    <div
                      v-if="it.m.type === 'template'"
                      class="mb-1 text-xs"
                      :class="
                        it.m.direction === 2
                          ? 'text-white/85'
                          : 'text-[#6E6E73]'
                      "
                    >
                      [模板 {{ it.m.templateName }}]
                    </div>
                    <div
                      v-if="
                        it.m.type !== 'lottieStickerMessage' &&
                        it.m.type !== 'contacts' &&
                        it.m.type !== 'location' &&
                        (it.m.textBody || (!MEDIA_LABEL[it.m.type] && !it.m.fileUrl && !it.m.templateName))
                      "
                      class="whitespace-pre-wrap break-words"
                    >
                      <template v-if="it.m.textBody">{{ it.m.textBody }}</template>
                      <span
                        v-else
                        class="text-[12.5px] italic"
                        :class="it.m.direction === 2 ? 'text-white/75' : 'text-[#8E8E93]'"
                      >
                        [非文本消息（图片/贴纸/语音或分享），请在原平台查看]
                      </span>
                    </div>
                    <div
                      v-if="tPrefs.chat && translations[it.m.id]"
                      class="mt-1.5 whitespace-pre-wrap break-words border-0 border-t border-dashed pt-1.5 text-[13px]"
                      :class="
                        it.m.direction === 2
                          ? 'border-white/40 text-white/90'
                          : 'border-[#D2D2D7] text-[#6E6E73]'
                      "
                    >
                      {{ translations[it.m.id] }}
                    </div>
                  </div>
                  <div
                    class="im-bubble-meta mt-1.5 flex items-center gap-1.5 px-1 text-[11px] text-[#8E8E93]"
                    :class="
                      it.m.direction === 2 ? 'justify-end' : 'justify-start'
                    "
                  >
                    <span v-if="it.m.aiGenerated" class="font-medium text-[#7C5CE6]"
                      >AI 自动回复 ·</span
                    >
                    <button
                      v-if="it.m.aiGenerated && !readOnly && it.m.textBody"
                      type="button"
                      class="cursor-pointer border-0 bg-transparent p-0 text-[11px] font-medium text-[#7C3AED] hover:underline"
                      @click="openTeachFromMessage(it.m)"
                    >
                      调教 AI ·
                    </button>
                    <span
                      v-if="it.m.aiGenerated && correctedMsgIds[it.m.id]"
                      class="font-medium text-[#15803D]"
                      >✓ 已记入长期记忆 ·</span
                    >
                    <span
                      >{{ md(it.m.messageTime) }}
                      {{ hm(it.m.messageTime) }}</span
                    >
                    <Tooltip
                      v-if="it.m.direction === 2 && it.m.status"
                      :title="
                        it.m.errorMessage
                          ? friendlySendError(
                              it.m.errorMessage,
                              current?.platform,
                            )
                          : STATUS_ICON[it.m.status]?.label
                      "
                    >
                      <span
                        :class="
                          it.m.status === 'failed'
                            ? 'rounded bg-red-50 px-1 font-bold text-[#D70015]'
                            : it.m.status === 'read'
                              ? 'font-semibold text-[#007AFF]'
                              : ''
                        "
                      >
                        {{ STATUS_ICON[it.m.status]?.text }}
                      </span>
                    </Tooltip>
                  </div>
                  <!-- 2.0 零点击时间识别器：买家提及未来跟进时间时一键设提醒 -->
                  <div
                    v-if="suggestedFollowUpForMsg(it.m)"
                    class="mt-1.5 flex items-center"
                  >
                    <span
                      v-if="scheduledMsgIds[it.m.id]"
                      class="inline-flex items-center gap-1 rounded-full bg-[#EAF9EE] px-2.5 py-0.5 text-[11.5px] font-medium text-[#15803D]"
                    >
                      <IconifyIcon icon="lucide:check" class="size-3" />
                      已预约 {{ suggestedFollowUpForMsg(it.m)!.label }} 跟进
                    </span>
                    <button
                      v-else
                      type="button"
                      class="inline-flex cursor-pointer items-center gap-1 rounded-full border border-solid border-[#007AFF]/25 bg-white px-2.5 py-0.5 text-[11.5px] text-[#0071E3] shadow-sm transition hover:bg-[#E8F2FF]"
                      :disabled="schedulingMsgId === it.m.id"
                      @click="quickScheduleFollowUp(it.m, suggestedFollowUpForMsg(it.m)!)"
                    >
                      <IconifyIcon icon="lucide:calendar-clock" class="size-3" />
                      <span>
                        识别到买家约 {{ suggestedFollowUpForMsg(it.m)!.label }} 沟通 ·
                        <b>{{ schedulingMsgId === it.m.id ? '设置中…' : '一键设跟进提醒' }}</b>
                      </span>
                    </button>
                  </div>
                </div>
              </template>
            </Spin>
          </div>

          <!-- AI 草稿独立悬浮卡片（参考图：紫边白卡置于输入框上方） -->
          <div v-if="aiDraft" class="im-draft-wrap">
            <div class="im-draft p-3.5 text-sm">
              <div
                class="mb-1.5 flex items-center gap-1.5 text-xs font-semibold text-[#8B5CF6]"
              >
                <IconifyIcon icon="lucide:sparkles" class="size-3.5" />
                <span
                  >AI 草稿 ·
                  {{
                    DRAFT_REASON[aiDraft.reason || ''] ?? aiDraft.reason
                  }}</span
                >
                <span
                  v-if="aiDraft.reasonDetail"
                  class="font-normal text-[#86868B]"
                  >（{{ aiDraft.reasonDetail }}）</span
                >
              </div>
              <div
                v-if="aiDraft.content"
                class="line-clamp-4 whitespace-pre-wrap text-[13.5px] leading-[22px] text-[#1D1D1F]"
              >
                {{ aiDraft.content }}
              </div>
              <div
                v-if="draftTranslation"
                class="mt-2 rounded-lg bg-[#F5F3FF] px-2.5 py-1.5 text-[12.5px] leading-[19px] text-[#4B3A78]"
              >
                <div class="mb-0.5 text-[11px] font-medium text-[#8B5CF6]">
                  中文译文（供你核对）
                </div>
                <div class="whitespace-pre-wrap break-words">
                  {{ draftTranslation }}
                </div>
              </div>
              <div class="mt-3 flex flex-wrap items-center gap-2">
                <button
                  v-if="aiDraft.content && current.windowOpen"
                  type="button"
                  class="im-pill-action im-pill-action--primary"
                  :disabled="sending"
                  @click="sendDraftNow"
                >
                  发送
                </button>
                <button
                  v-if="aiDraft.content && current.windowOpen"
                  type="button"
                  class="im-pill-action im-pill-action--soft"
                  @click="useDraft"
                >
                  放进输入框修改
                </button>
                <button
                  v-if="aiDraft.content && !readOnly"
                  type="button"
                  class="im-pill-action im-pill-action--soft !text-[#7C3AED]"
                  @click="openTeachFromDraft"
                >
                  调教 AI
                </button>
                <button
                  type="button"
                  class="im-pill-action im-pill-action--soft"
                  @click="discardDraft"
                >
                  不用
                </button>
              </div>
            </div>
          </div>

          <!-- 2.0 改稿即教学：人工修订 AI 草稿发出后轻提示沉淀进问答库 -->
          <div
            v-if="editLearnCandidate"
            class="mx-4 mb-1.5 flex flex-wrap items-center justify-between gap-2 rounded-xl border border-solid border-[#8B5CF6]/25 bg-[#FAF8FF] px-3 py-1.5 text-[12px] text-[#5B21B6]"
          >
            <span class="min-w-0 truncate">
              💡 要让 AI 记住刚才修改的话术口径并加入问答库吗？
            </span>
            <div class="flex shrink-0 items-center gap-2">
              <button
                type="button"
                class="cursor-pointer rounded-full border-0 bg-[#7C3AED] px-2.5 py-0.5 text-[11.5px] font-medium text-white hover:bg-[#6D28D9]"
                :disabled="learningFaq"
                @click="saveEditAsFaq"
              >
                {{ learningFaq ? '提炼中…' : '一键记住' }}
              </button>
              <button
                type="button"
                class="cursor-pointer border-0 bg-transparent p-0 text-[11.5px] text-[#86868B] hover:text-[#1D1D1F]"
                @click="editLearnCandidate = undefined"
              >
                忽略
              </button>
            </div>
          </div>

          <div
            class="im-composer"
            :class="{
              'im-composer--note': composeMode === 'note',
              'im-composer--teach': composeMode === 'teach',
            }"
          >
            <template v-if="composeMode === 'teach'">
              <div
                class="mb-1.5 flex flex-wrap items-center justify-between gap-2 text-xs text-[#6D28D9]"
              >
                <span class="inline-flex items-center gap-1.5 font-semibold">
                  <IconifyIcon icon="lucide:brain-circuit" class="size-3.5" />
                  <span>调教 AI 模式 · 内部指令，绝不会发给客户</span>
                </span>
                <div class="flex items-center gap-2">
                  <button
                    type="button"
                    class="cursor-pointer border-0 bg-transparent text-xs font-medium text-[#7C3AED] hover:underline"
                    @click="inspectorTab = 'memory'"
                  >
                    查看全部记忆
                  </button>
                  <button
                    v-if="!readOnly"
                    type="button"
                    class="cursor-pointer border-0 bg-transparent text-xs font-medium text-[#0071E3] hover:underline"
                    @click="composeMode = 'reply'"
                  >
                    切回回复客户
                  </button>
                </div>
              </div>

              <div
                v-if="teachContext?.aiReply || teachContext?.customerMsg"
                class="mb-2 flex items-start justify-between gap-2 rounded-lg border border-solid border-[#7C3AED]/20 bg-white/90 px-2.5 py-1.5 text-[11.5px] text-[#515154]"
              >
                <div class="min-w-0 flex-1 space-y-0.5">
                  <div class="font-semibold text-[#7C3AED]">
                    {{ teachContext.sourceLabel || '关联会话上下文' }}
                  </div>
                  <div v-if="teachContext.customerMsg" class="truncate">
                    客户：{{ teachContext.customerMsg }}
                  </div>
                  <div v-if="teachContext.aiReply" class="truncate">
                    AI 原回复：{{ teachContext.aiReply }}
                  </div>
                </div>
                <button
                  type="button"
                  class="shrink-0 cursor-pointer border-0 bg-transparent p-0 text-[#86868B] hover:text-[#1D1D1F]"
                  title="取消关联"
                  @click="teachContext = undefined"
                >
                  <IconifyIcon icon="lucide:x" class="size-3.5" />
                </button>
              </div>

              <div class="mb-2 flex flex-wrap gap-1.5">
                <button
                  v-for="chip in TEACH_QUICK_CHIPS"
                  :key="chip"
                  type="button"
                  class="cursor-pointer rounded-full border border-solid border-[#7C3AED]/20 bg-white px-2.5 py-0.5 text-[11px] text-[#5B21B6] transition hover:bg-[#EDE9FE]"
                  @click="teachText = chip"
                >
                  {{ chip }}
                </button>
              </div>

              <Textarea
                v-model:value="teachText"
                :auto-size="{ minRows: 2, maxRows: 4 }"
                :maxlength="500"
                class="!rounded-lg !border-[#7C3AED]/25 !bg-white !px-2.5 !py-2"
                placeholder="直接用大白话告诉 AI 以后怎么回（Enter 保存调教，Shift+Enter 换行，不会发给客户）"
                @keydown="onTeachKeydown"
              />
              <div class="mt-2 flex flex-wrap items-center justify-between gap-2">
                <div class="flex items-center gap-1.5 text-[11.5px] text-[#6E6E73]">
                  <span>生效范围：</span>
                  <button
                    type="button"
                    class="cursor-pointer rounded-full border-0 px-2 py-0.5 text-[11px] font-medium transition"
                    :class="
                      teachScope === 'all'
                        ? 'bg-[#7C3AED] text-white'
                        : 'bg-[#EDE9FE] text-[#5B21B6]'
                    "
                    @click="teachScope = 'all'"
                  >
                    我的长期记忆（所有会话）
                  </button>
                  <button
                    type="button"
                    class="cursor-pointer rounded-full border-0 px-2 py-0.5 text-[11px] font-medium transition"
                    :class="
                      teachScope === 'scenario'
                        ? 'bg-[#7C3AED] text-white'
                        : 'bg-[#EDE9FE] text-[#5B21B6]'
                    "
                    @click="teachScope = 'scenario'"
                  >
                    同类客户场景
                  </button>
                </div>
                <div class="flex items-center gap-2">
                  <Button
                    size="small"
                    shape="round"
                    :loading="teachSaving"
                    :disabled="!teachText.trim()"
                    @click="submitInlineTeach(false)"
                  >
                    仅保存记忆
                  </Button>
                  <Button
                    type="primary"
                    size="small"
                    shape="round"
                    class="!border-[#7C3AED] !bg-[#7C3AED]"
                    :loading="teachSaving"
                    :disabled="!teachText.trim()"
                    @click="submitInlineTeach(true)"
                  >
                    保存并重生成草稿
                  </Button>
                </div>
              </div>
            </template>
            <template v-else-if="composeMode === 'note'">
              <div
                class="mb-1.5 flex items-center justify-between text-xs text-[#9A4400]"
              >
                <span class="font-medium"
                  >内部备注 · 只有团队能看到，不会发给客户</span
                >
                <button
                  v-if="!readOnly"
                  type="button"
                  class="cursor-pointer border-0 bg-transparent text-xs font-medium text-[#0071E3] hover:underline"
                  @click="composeMode = 'reply'"
                >
                  切回回复
                </button>
              </div>
              <Textarea
                v-model:value="noteText"
                :auto-size="{ minRows: 2, maxRows: 5 }"
                :maxlength="1990"
                class="!rounded-lg !bg-[#FFF9E6] !px-2.5 !py-2"
                placeholder="写给同事看的备注，Enter 保存，Shift+Enter 换行"
                @keydown="onNoteKeydown"
              />
              <div class="mt-2 flex justify-end">
                <Button
                  type="primary"
                  size="small"
                  shape="round"
                  class="!border-[#B25E00] !bg-[#B25E00]"
                  :loading="noteSaving"
                  :disabled="!noteText.trim()"
                  @click="sendNote"
                  >添加备注</Button
                >
              </div>
            </template>
            <template v-else-if="current.windowOpen">
              <div
                v-if="slashOpen"
                class="mb-2 overflow-hidden rounded-xl border border-solid border-black/[0.08] bg-white shadow-md"
                role="listbox"
                aria-label="话术库"
              >
                <div
                  class="border-0 border-b border-solid border-[#F2F2F7] px-3 py-1.5 text-xs text-[#86868B]"
                >
                  话术库 · ↑↓ 选择，回车带入正文与配套文件，Esc 关闭
                </div>
                <div
                  v-for="(q, i) in slashList"
                  :key="q.id"
                  role="option"
                  :aria-selected="i === slashIndex"
                  class="cursor-pointer px-3 py-1.5"
                  :class="
                    i === slashIndex ? 'bg-[#E8F2FC]' : 'hover:bg-[#F5F5F7]'
                  "
                  @mouseenter="slashIndex = i"
                  @mousedown.prevent="useSlash(q)"
                >
                  <div class="flex items-center gap-1.5 text-[13px] font-medium text-[#1D1D1F]">
                    <span class="truncate">{{ q.title }}</span>
                    <span
                      v-if="scriptCatName(q.categoryId)"
                      class="shrink-0 rounded bg-[#F2F2F7] px-1.5 py-0.5 text-[10.5px] font-normal text-[#6E6E73]"
                    >
                      {{ scriptCatName(q.categoryId) }}
                    </span>
                    <span
                      v-if="q.attachments?.length"
                      class="inline-flex shrink-0 items-center gap-0.5 rounded bg-[#E8F2FF] px-1.5 py-0.5 text-[10.5px] font-medium text-[#0071E3]"
                    >
                      <IconifyIcon icon="lucide:paperclip" class="size-2.5" />
                      {{ q.attachments.length }} 个附件
                    </span>
                  </div>
                  <div class="truncate text-xs text-[#86868B]">
                    {{ q.content }}
                  </div>
                </div>
              </div>
              <Textarea
                v-model:value="text"
                :auto-size="{ minRows: 1, maxRows: 5 }"
                :maxlength="4096"
                placeholder="输入消息，输入 /关键词 快速调用话术库，可直接粘贴截图"
                @keydown="onKeydown"
                @paste="onComposerPaste"
              />

              <!-- 待发送附件区：支持从话术库一键带入或本地上传，发送前可自由移除 -->
              <div
                v-if="pendingAttachments.length > 0"
                class="mt-2 flex flex-wrap gap-2"
              >
                <div
                  v-for="att in pendingAttachments"
                  :key="att.uid"
                  class="flex max-w-full items-center gap-2 rounded-xl border border-solid px-2.5 py-1.5 text-[12px] transition"
                  :class="
                    attachmentErrors[att.uid]
                      ? 'border-[#FF3B30] bg-[#FFF2F2] text-[#D70015]'
                      : 'border-black/[0.07] bg-[#F5F5F7] text-[#1D1D1F]'
                  "
                  :title="attachmentErrors[att.uid] || att.name"
                >
                  <span
                    class="shrink-0 rounded px-1.5 py-0.5 text-[10px] font-bold"
                    :style="{
                      background: fileBadgeMeta(att.name, att.mimeType).bg,
                      color: fileBadgeMeta(att.name, att.mimeType).color,
                    }"
                  >
                    {{ fileBadgeMeta(att.name, att.mimeType).label }}
                  </span>
                  <a
                    v-if="att.url"
                    :href="att.url"
                    target="_blank"
                    rel="noopener"
                    class="max-w-[180px] truncate font-medium !text-inherit hover:underline"
                  >
                    {{ att.name }}
                  </a>
                  <span v-else class="max-w-[180px] truncate font-medium">
                    {{ att.name }}
                  </span>
                  <span
                    v-if="att.size"
                    class="shrink-0 text-[11px] opacity-70 tabular-nums"
                  >
                    ({{ formatFileSize(att.size) }})
                  </span>
                  <span
                    v-if="attachmentErrors[att.uid]"
                    class="shrink-0 text-[11px] font-medium text-[#D70015]"
                  >
                    · 不兼容
                  </span>
                  <button
                    type="button"
                    class="grid size-5 shrink-0 cursor-pointer place-items-center rounded-full border-0 bg-transparent p-0 text-[#86868B] hover:bg-black/[0.08] hover:text-[#FF3B30]"
                    :aria-label="`移除待发附件 ${att.name}`"
                    title="移除此附件"
                    @click="removePendingAttachment(att.uid)"
                  >
                    <IconifyIcon icon="lucide:x" class="size-3.5" />
                  </button>
                </div>
              </div>

              <div
                v-if="tPrefs.input && (inputTranslation || inputTranslating)"
                class="mt-2 rounded-lg bg-[#F5F5F7] px-3 py-2 text-sm"
              >
                <div
                  class="mb-1 flex items-center justify-between text-xs text-[#86868B]"
                >
                  <span>{{
                    inputTranslating
                      ? '正在翻译…'
                      : inputTranslationMode === 'toChinese'
                        ? '中文译文（供你核对，不会替换原文）'
                        : '译文（客户的语言）'
                  }}</span>
                  <a
                    v-if="
                      inputTranslation && inputTranslationMode === 'toCustomer'
                    "
                    @click="useTranslation"
                    >用译文替换</a
                  >
                </div>
                <div class="whitespace-pre-wrap text-[#1D1D1F]">
                  {{ inputTranslation }}
                </div>
              </div>
              <div class="im-send-tools mt-2 flex items-center justify-between">
                <div class="flex items-center gap-1">
                  <Tooltip title="添加本地文件到待发送区">
                    <button
                      type="button"
                      class="im-tool-btn"
                      :disabled="fileSending || sending"
                      aria-label="添加附件"
                      @click="pickAndSend"
                    >
                      <IconifyIcon icon="lucide:paperclip" class="size-4" />
                    </button>
                  </Tooltip>
                  <Popover
                    v-model:open="quickOpen"
                    trigger="click"
                    placement="topLeft"
                  >
                    <template #content>
                      <div class="w-[340px]">
                        <div class="mb-2 flex items-center justify-between">
                          <span class="text-[13px] font-bold text-[#1D1D1F]">
                            话术库
                          </span>
                          <div class="flex items-center gap-2 text-[12px]">
                            <button
                              type="button"
                              class="hidden cursor-pointer border-0 bg-transparent p-0 text-[#0071E3] hover:underline xl:inline"
                              @click="
                                quickOpen = false;
                                inspectorTab = 'scripts';
                              "
                            >
                              固定在右侧栏
                            </button>
                            <button
                              type="button"
                              class="cursor-pointer border-0 bg-transparent p-0 text-[#86868B] hover:text-[#1D1D1F]"
                              @click="
                                quickOpen = false;
                                router.push({
                                  path: '/v3/settings',
                                  query: { tab: 'quickReplies' },
                                });
                              "
                            >
                              管理 ›
                            </button>
                          </div>
                        </div>
                        <div class="flex gap-1.5">
                          <Select
                            v-model:value="scriptCatFilter"
                            size="small"
                            class="w-32 shrink-0"
                            :options="scriptCatOptions"
                            :get-popup-container="
                              (trigger: any) => trigger?.parentNode
                            "
                          />
                          <InputSearch
                            v-model:value="quickKeyword"
                            allow-clear
                            size="small"
                            class="flex-1"
                            placeholder="搜索标题或内容"
                            @search="loadQuick"
                          />
                        </div>
                        <Spin :spinning="quickLoading">
                          <div class="mt-2.5 flex max-h-80 flex-col gap-2 overflow-auto pr-0.5">
                            <div
                              v-if="quickError && !quickLoading"
                              class="flex items-center justify-between gap-2 rounded-lg bg-[#FFF2F0] px-2.5 py-2 text-[12px] leading-[18px] text-[#CF1322]"
                              role="alert"
                            >
                              <span>{{ quickError }}</span>
                              <button
                                type="button"
                                class="shrink-0 cursor-pointer border-0 bg-transparent p-0 text-[12px] font-semibold text-[#0071E3] hover:underline"
                                @click="loadQuick"
                              >
                                重试
                              </button>
                            </div>
                            <Empty
                              v-if="
                                !quickLoading &&
                                !quickError &&
                                quickList.length === 0
                              "
                              :image="Empty.PRESENTED_IMAGE_SIMPLE"
                              description="暂无匹配话术，可在「设置 → 话术库」添加"
                            />
                            <div
                              v-for="q in quickList"
                              :key="q.id"
                              class="rounded-xl border border-solid border-black/[0.06] bg-[#F9F9FB] p-2.5 transition hover:border-[#007AFF]/40 hover:bg-white"
                            >
                              <div class="flex items-center justify-between gap-2">
                                <div class="min-w-0 flex-1 truncate text-[13px] font-semibold text-[#1D1D1F]">
                                  {{ q.title }}
                                  <Tag
                                    v-if="q.scope === 'personal'"
                                    class="ml-1"
                                    color="default"
                                  >
                                    个人
                                  </Tag>
                                </div>
                                <button
                                  type="button"
                                  class="shrink-0 cursor-pointer rounded-full border-0 bg-[#007AFF] px-2.5 py-0.5 text-[11.5px] font-semibold text-white hover:bg-[#0062CC]"
                                  @click="useQuick(q)"
                                >
                                  使用
                                </button>
                              </div>
                              <div class="mt-1 line-clamp-2 whitespace-pre-wrap text-[12px] leading-[18px] text-[#6E6E73]">
                                {{ q.content }}
                              </div>
                              <div
                                v-if="q.attachments?.length"
                                class="mt-1.5 flex flex-wrap gap-1"
                              >
                                <span
                                  v-for="(att, ai) in q.attachments"
                                  :key="`${att.url}-${ai}`"
                                  class="inline-flex max-w-full items-center gap-1 rounded-md bg-white px-1.5 py-0.5 text-[11px] text-[#3A3A3C] shadow-[0_0_0_0.5px_rgba(0,0,0,0.08)]"
                                >
                                  <span
                                    class="rounded px-1 text-[9.5px] font-bold"
                                    :style="{
                                      background: fileBadgeMeta(att.name, att.mimeType).bg,
                                      color: fileBadgeMeta(att.name, att.mimeType).color,
                                    }"
                                  >
                                    {{ fileBadgeMeta(att.name, att.mimeType).label }}
                                  </span>
                                  <span class="max-w-[160px] truncate">{{ att.name }}</span>
                                  <span v-if="att.size" class="text-[#86868B]">
                                    ({{ formatFileSize(att.size) }})
                                  </span>
                                </span>
                              </div>
                            </div>
                          </div>
                        </Spin>
                      </div>
                    </template>
                    <Tooltip title="打开话术库（按分类选用话术与配套文件）">
                      <button
                        type="button"
                        class="inline-flex h-[30px] cursor-pointer items-center gap-1 rounded-full border-0 bg-[#F2F2F7] px-2.5 text-[12px] font-medium text-[#3A3A3C] transition hover:bg-[#E5E5EA] hover:text-[#1D1D1F]"
                        aria-label="话术库"
                      >
                        <IconifyIcon icon="lucide:book-marked" class="size-3.5 text-[#007AFF]" />
                        <span>话术库</span>
                      </button>
                    </Tooltip>
                  </Popover>
                  <Tooltip
                    v-if="isWa(current) && !isScanAccount(current.accountId)"
                    title="发送模板"
                  >
                    <button
                      type="button"
                      class="im-tool-btn"
                      aria-label="发送模板"
                      @click="openTemplate()"
                    >
                      <IconifyIcon icon="lucide:file-text" class="size-4" />
                    </button>
                  </Tooltip>
                  <Popover
                    v-model:open="aiMenuOpen"
                    trigger="click"
                    placement="topLeft"
                  >
                    <template #content>
                      <div class="flex w-64 flex-col gap-0.5 p-0.5">
                        <div class="px-2 py-1 text-[11px] font-semibold text-[#86868B]">
                          ✦ 租户自配 AI 商务助手（可敲 /ai 唤起）
                        </div>
                        <button
                          type="button"
                          class="flex cursor-pointer flex-col rounded-lg border-0 bg-transparent px-2.5 py-1.5 text-left transition hover:bg-[#F5F3FF]"
                          :disabled="aiLoading"
                          @click="aiCompose"
                        >
                          <span class="text-[12.5px] font-semibold text-[#7C3AED]">✦ 根据上下文自动起草回复</span>
                          <span class="text-[11px] text-[#86868B]">结合企业知识库与本厂成交案例起草</span>
                        </button>
                        <button
                          v-for="opt in AI_POLISH_OPTIONS"
                          :key="opt.scene"
                          type="button"
                          class="flex cursor-pointer flex-col rounded-lg border-0 bg-transparent px-2.5 py-1.5 text-left transition hover:bg-[#F5F5F7]"
                          :disabled="aiLoading"
                          @click="runImPolish(opt.scene)"
                        >
                          <span class="text-[12.5px] font-medium text-[#1D1D1F]">{{ opt.label }}</span>
                          <span class="text-[11px] text-[#86868B]">{{ opt.desc }}</span>
                        </button>
                      </div>
                    </template>
                    <Tooltip title="AI 起草 / 商务改写（支持敲 /ai）">
                      <button
                        type="button"
                        class="im-tool-btn im-tool-btn--ai"
                        :disabled="aiLoading"
                        aria-label="AI 帮写"
                      >
                        <IconifyIcon icon="lucide:sparkles" class="size-4" :class="{ 'animate-pulse': aiLoading }" />
                      </button>
                    </Tooltip>
                  </Popover>
                  <Tooltip title="直接在会话里调教 AI 并写入长期记忆（不会发给客户）">
                    <button
                      type="button"
                      class="inline-flex h-[30px] cursor-pointer items-center gap-1 rounded-full border-0 bg-[#F5F3FF] px-2.5 text-[12px] font-medium text-[#7C3AED] transition hover:bg-[#EDE9FE]"
                      aria-label="调教 AI"
                      @click="openInlineTeach()"
                    >
                      <IconifyIcon icon="lucide:brain-circuit" class="size-3.5" />
                      <span>调教 AI</span>
                    </button>
                  </Tooltip>
                  <Tooltip title="写内部备注（客户看不到）">
                    <button
                      type="button"
                      class="im-tool-btn"
                      aria-label="内部备注"
                      @click="composeMode = 'note'"
                    >
                      <IconifyIcon icon="lucide:lock" class="size-3.5" />
                    </button>
                  </Tooltip>
                </div>
                <button
                  type="button"
                  class="im-send-circle"
                  :disabled="(!text.trim() && pendingAttachments.length === 0) || sending || !!chatLoadError"
                  aria-label="发送消息"
                  @click="sendText"
                >
                  <IconifyIcon icon="lucide:arrow-up" class="size-4" />
                </button>
              </div>
            </template>
            <div
              v-else
              class="flex items-center justify-between gap-3 rounded-xl bg-[#FFF8EB] px-3.5 py-2.5 text-[13px] text-[#9A5B00]"
            >
              <div class="flex items-center gap-2">
                <IconifyIcon icon="lucide:clock" class="size-4 shrink-0 text-[#FF9500]" />
                <span>{{
                  isWa(current)
                    ? '客户超过 24 小时未回复，当前仅可发送已审核的模板消息。'
                    : `客户超过 24 小时未回复，等对方再次来信后即可直接回复。`
                }}</span>
              </div>
              <div class="flex shrink-0 items-center gap-2">
                <button
                  type="button"
                  class="im-pill-action im-pill-action--soft"
                  @click="composeMode = 'note'"
                >
                  写内部备注
                </button>
                <button
                  v-if="isWa(current) && !isScanAccount(current.accountId)"
                  type="button"
                  class="im-pill-action im-pill-action--primary"
                  @click="openTemplate()"
                >
                  发送模板
                </button>
              </div>
            </div>
          </div>
        </template>
      </div>

      <!-- 客户信息与话术库侧栏（支持在「客户资料」与「话术库」之间一键切换） -->
      <aside
        v-if="current"
        class="im-inspector hidden w-80 shrink-0 flex-col gap-4 overflow-auto bg-white p-5 xl:flex"
      >
        <div
          class="grid shrink-0 grid-cols-3 gap-1 rounded-xl bg-[#F2F2F7] p-1"
          role="tablist"
          aria-label="右侧栏视图"
        >
          <button
            type="button"
            role="tab"
            :aria-selected="inspectorTab === 'profile'"
            class="cursor-pointer rounded-lg border-0 py-1 text-[12px] font-semibold transition"
            :class="
              inspectorTab === 'profile'
                ? 'bg-white text-[#1D1D1F] shadow-sm'
                : 'bg-transparent text-[#6E6E73] hover:text-[#1D1D1F]'
            "
            @click="inspectorTab = 'profile'"
          >
            客户资料
          </button>
          <button
            type="button"
            role="tab"
            :aria-selected="inspectorTab === 'scripts'"
            class="cursor-pointer rounded-lg border-0 py-1 text-[12px] font-semibold transition"
            :class="
              inspectorTab === 'scripts'
                ? 'bg-white text-[#0071E3] shadow-sm'
                : 'bg-transparent text-[#6E6E73] hover:text-[#1D1D1F]'
            "
            @click="inspectorTab = 'scripts'"
          >
            话术库
          </button>
          <button
            type="button"
            role="tab"
            :aria-selected="inspectorTab === 'memory'"
            class="cursor-pointer rounded-lg border-0 py-1 text-[12px] font-semibold transition"
            :class="
              inspectorTab === 'memory'
                ? 'bg-white text-[#7C3AED] shadow-sm'
                : 'bg-transparent text-[#6E6E73] hover:text-[#1D1D1F]'
            "
            @click="inspectorTab = 'memory'"
          >
            AI 记忆
          </button>
        </div>

        <!-- 右侧栏 Tab 3：AI 记忆面板（与「调教与长期记忆」共用同一套数据，实时同步） -->
        <ImMemoryPanel
          v-if="inspectorTab === 'memory'"
          ref="memoryPanelRef"
        />

        <!-- 右侧栏 Tab 2：话术库面板（快捷建分类/加话术 + 分类重命名删除 + 卡片操作菜单 + 插入话术） -->
        <template v-else-if="inspectorTab === 'scripts'">
          <div class="flex flex-col gap-2">
            <div class="grid grid-cols-2 gap-1.5">
              <button
                type="button"
                class="inline-flex cursor-pointer items-center justify-center gap-1 rounded-lg border border-black/10 bg-white px-2 py-1.5 text-[11.5px] font-semibold text-[#1D1D1F] transition hover:border-[#0071E3]/40 hover:text-[#0071E3]"
                @click="scriptModalRef?.openCreateCategory()"
              >
                <IconifyIcon icon="lucide:folder-plus" class="size-3.5" />
                <span>+ 新建分类</span>
              </button>
              <button
                type="button"
                class="inline-flex cursor-pointer items-center justify-center gap-1 rounded-lg border-0 bg-[#0071E3] px-2 py-1.5 text-[11.5px] font-semibold text-white transition hover:bg-[#0062CC]"
                @click="scriptModalRef?.openCreateItem(currentDefaultScriptCategoryId())"
              >
                <IconifyIcon icon="lucide:plus" class="size-3.5" />
                <span>+ 添加话术</span>
              </button>
            </div>

            <div class="text-[11.5px] font-semibold text-[#6E6E73]">选择分类</div>
            <Select
              :open="scriptCatDropdownOpen"
              v-model:value="scriptCatFilter"
              size="small"
              class="w-full"
              :options="scriptCatOptions"
              @dropdown-visible-change="
                (v: boolean) => (scriptCatDropdownOpen = v)
              "
            >
              <template #option="{ value, label }">
                <div class="group flex items-center justify-between gap-1">
                  <span class="min-w-0 flex-1 truncate">{{ label }}</span>
                  <span
                    v-if="typeof value === 'number' && canEditScriptCategory(value)"
                    class="hidden shrink-0 items-center gap-1 group-hover:inline-flex"
                    @click.stop
                    @mousedown.stop.prevent
                  >
                    <button
                      type="button"
                      class="cursor-pointer border-0 bg-transparent p-0.5 text-[#6E6E73] hover:text-[#0071E3]"
                      title="重命名分类"
                      @click.stop="
                        (() => {
                          scriptCatDropdownOpen = false;
                          const cat = scriptCategories.find((c) => c.id === value);
                          if (cat) scriptModalRef?.openRenameCategory(cat);
                        })()
                      "
                    >
                      <IconifyIcon icon="lucide:pencil" class="size-3" />
                    </button>
                    <button
                      type="button"
                      class="cursor-pointer border-0 bg-transparent p-0.5 text-[#6E6E73] hover:text-[#FF3B30]"
                      title="删除分类"
                      @click.stop="
                        (() => {
                          scriptCatDropdownOpen = false;
                          const cat = scriptCategories.find((c) => c.id === value);
                          if (cat) handleDeleteScriptCategory(cat);
                        })()
                      "
                    >
                      <IconifyIcon icon="lucide:trash-2" class="size-3" />
                    </button>
                  </span>
                </div>
              </template>
              <template #dropdownRender="{ menuNode: menu }">
                <ScriptDropdownVNodes :vnodes="menu" />
                <div
                  class="mt-1 border-t border-black/[0.06] px-2 pb-1 pt-1.5"
                  @mousedown.prevent
                >
                  <button
                    type="button"
                    class="flex w-full cursor-pointer items-center gap-1 rounded border-0 bg-transparent px-1 py-1 text-left text-xs font-medium text-[#0071E3] hover:bg-[#F0F7FF]"
                    @click="
                      scriptCatDropdownOpen = false;
                      scriptModalRef?.openCreateCategory();
                    "
                  >
                    <IconifyIcon icon="lucide:plus" class="size-3.5" />
                    <span>新建分类</span>
                  </button>
                </div>
              </template>
            </Select>
            <InputSearch
              v-model:value="quickKeyword"
              allow-clear
              size="small"
              placeholder="搜索话术标题或正文"
              @search="loadQuick"
            />
          </div>

          <Spin :spinning="quickLoading" wrapper-class-name="flex-1 min-h-0">
            <div class="flex flex-col gap-2.5">
              <div
                v-if="quickError && !quickLoading"
                class="flex items-center justify-between gap-2 rounded-lg bg-[#FFF2F0] px-2.5 py-2 text-[12px] leading-[18px] text-[#CF1322]"
                role="alert"
              >
                <span>{{ quickError }}</span>
                <button
                  type="button"
                  class="shrink-0 cursor-pointer border-0 bg-transparent p-0 text-[12px] font-semibold text-[#0071E3] hover:underline"
                  @click="loadQuick"
                >
                  重试
                </button>
              </div>
              <Empty
                v-if="!quickLoading && !quickError && quickList.length === 0"
                :image="Empty.PRESENTED_IMAGE_SIMPLE"
                description="暂无匹配话术"
              >
                <Button
                  size="small"
                  type="primary"
                  ghost
                  @click="scriptModalRef?.openCreateItem(currentDefaultScriptCategoryId())"
                >
                  + 添加第一条话术
                </Button>
              </Empty>

              <div
                v-for="q in quickList"
                :key="q.id"
                class="flex flex-col gap-2 rounded-2xl border border-solid border-black/[0.06] bg-[#F8F8FA] p-3 transition hover:border-[#007AFF]/35 hover:bg-white"
              >
                <div class="flex items-start justify-between gap-2">
                  <div class="min-w-0 flex-1 text-[13.5px] font-bold text-[#1D1D1F]">
                    {{ q.title }}
                  </div>
                  <div class="flex shrink-0 items-center gap-1">
                    <Tag
                      v-if="q.scope === 'personal'"
                      class="m-0"
                      color="default"
                    >
                      个人
                    </Tag>
                    <Dropdown :trigger="['click']" placement="bottomRight">
                      <button
                        type="button"
                        class="grid size-6 cursor-pointer place-items-center rounded-md border-0 bg-transparent text-[#86868B] hover:bg-black/[0.06] hover:text-[#1D1D1F]"
                        title="更多操作"
                      >
                        <IconifyIcon icon="lucide:more-horizontal" class="size-3.5" />
                      </button>
                      <template #overlay>
                        <Menu>
                          <MenuItem
                            v-if="canEditScript(q)"
                            key="edit"
                            @click="scriptModalRef?.openEditItem(q)"
                          >
                            编辑话术
                          </MenuItem>
                          <MenuItem
                            v-if="canEditScript(q)"
                            key="move"
                            @click="scriptModalRef?.openMoveCategory(q)"
                          >
                            修改所属分类
                          </MenuItem>
                          <MenuItem
                            key="copy"
                            @click="copyQuickContent(q)"
                          >
                            复制话术
                          </MenuItem>
                          <MenuItem
                            v-if="canEditScript(q)"
                            key="delete"
                            danger
                            @click="handleDeleteQuick(q)"
                          >
                            删除话术
                          </MenuItem>
                        </Menu>
                      </template>
                    </Dropdown>
                  </div>
                </div>

                <div class="line-clamp-4 whitespace-pre-wrap text-[12.5px] leading-[19px] text-[#515154]">
                  {{ q.content }}
                </div>

                <div v-if="q.attachments?.length" class="flex flex-col gap-1">
                  <div
                    v-for="(att, ai) in q.attachments"
                    :key="`${att.url}-${ai}`"
                    class="flex items-center gap-1.5 rounded-lg bg-white px-2 py-1 text-[11.5px] text-[#1D1D1F] shadow-[0_0_0_0.5px_rgba(0,0,0,0.06)]"
                  >
                    <span
                      class="shrink-0 rounded px-1 py-0.5 text-[9.5px] font-bold"
                      :style="{
                        background: fileBadgeMeta(att.name, att.mimeType).bg,
                        color: fileBadgeMeta(att.name, att.mimeType).color,
                      }"
                    >
                      {{ fileBadgeMeta(att.name, att.mimeType).label }}
                    </span>
                    <span class="min-w-0 flex-1 truncate">{{ att.name }}</span>
                    <span
                      v-if="att.size"
                      class="shrink-0 text-[10.5px] tabular-nums text-[#86868B]"
                    >
                      {{ formatFileSize(att.size) }}
                    </span>
                  </div>
                </div>

                <div class="flex items-center justify-between pt-0.5">
                  <span class="text-[11px] text-[#86868B]">
                    {{ scriptCatName(q.categoryId) || '未分类' }}
                  </span>
                  <button
                    type="button"
                    class="inline-flex cursor-pointer items-center gap-1 rounded-lg border-0 bg-[#0071E3] px-3 py-1 text-[12px] font-semibold text-white transition hover:bg-[#0062CC]"
                    :disabled="readOnly || !current.windowOpen"
                    @click="useQuick(q)"
                  >
                    <IconifyIcon icon="lucide:file-input" class="size-3.5" />
                    <span>插入话术</span>
                  </button>
                </div>
              </div>
            </div>
          </Spin>

          <div class="mt-auto pt-1 text-center">
            <button
              type="button"
              class="cursor-pointer border-0 bg-transparent p-0 text-[12px] text-[#0071E3] hover:underline"
              @click="
                router.push({
                  path: '/v3/settings',
                  query: { tab: 'quickReplies' },
                })
              "
            >
              前往「设置 → 话术库」新建或维护 ›
            </button>
          </div>
        </template>

        <template v-else>
        <!-- 联系人头像名片（居中彩色单字大头像 + 名称 + 公司/账号副标题 + 标签药丸） -->
        <div class="flex flex-col items-center gap-2 pb-1 text-center">
          <img
            v-if="current.avatarUrl"
            :src="current.avatarUrl"
            alt=""
            class="im-avatar im-avatar--lg"
          />
          <span
            v-else
            class="im-avatar im-avatar--lg"
            :style="{ background: avatarBg(current) }"
            aria-hidden="true"
            >{{ initials(current) }}</span
          >
          <div class="w-full min-w-0">
            <div class="truncate text-[16px] font-bold tracking-tight text-[#1D1D1F]">
              {{ customer?.name || convTitle(current) }}
            </div>
            <div class="mt-0.5 truncate text-[12px] text-[#86868B]">
              {{
                customer?.companyName ||
                `${plat(current).label} · ${
                  isWa(current)
                    ? waNumber(current)
                    : accountName(current.accountId)
                }`
              }}
            </div>
          </div>

          <!-- 客户标签行（参考图：阶段蓝药丸 + 等级暖黄药丸 + 客户标签 + 添加标签） -->
          <div
            v-if="current.customerId && customerStage !== undefined"
            class="mt-1 flex flex-wrap justify-center gap-1.5"
          >
            <span
              class="rounded-full bg-[#E8F2FF] px-2.5 py-0.5 text-[11px] font-semibold text-[#007AFF]"
            >
              {{ stageLabel(customerStage) }}
            </span>
            <span
              v-if="customer?.level"
              class="rounded-full bg-[#FFF4E0] px-2.5 py-0.5 text-[11px] font-semibold text-[#B25E00]"
            >
              {{ levelLabel(customer.level) }}
            </span>
            <span
              v-for="t in customerTags"
              :key="t"
              class="rounded-full bg-[#F2F2F7] px-2.5 py-0.5 text-[11px] font-medium text-[#424245]"
            >
              {{ tagName(t) || t }}
            </span>
            <Popover
              trigger="click"
              placement="bottomRight"
              :open="tagEditOpen"
              @open-change="openTagEdit"
            >
              <template #content>
                <div class="flex w-72 flex-col gap-2">
                  <div class="text-xs text-gray-500">客户标签</div>
                  <Select
                    v-model:value="tagDraft"
                    mode="multiple"
                    size="small"
                    placeholder="选择标签"
                    :options="
                      tagOptions.map((t) => ({ label: t.name, value: t.id }))
                    "
                    option-filter-prop="label"
                  />
                  <div class="text-xs text-gray-500">客户分组</div>
                  <Select
                    v-model:value="groupDraft"
                    size="small"
                    allow-clear
                    placeholder="不分组"
                    :options="
                      groupOptions.map((g) => ({
                        label: g.name,
                        value: g.id,
                      }))
                    "
                  />
                  <div class="text-right">
                    <Button size="small" type="primary" shape="round" @click="saveTags"
                      >保存</Button
                    >
                  </div>
                </div>
              </template>
              <button
                type="button"
                class="cursor-pointer rounded-full border border-dashed border-[#D2D2D7] bg-white px-2 py-0.5 text-[11px] text-[#6E6E73] hover:border-[#007AFF] hover:text-[#007AFF]"
              >
                + 标签
              </button>
            </Popover>
          </div>
          <div
            v-else-if="!current.group"
            class="mt-1 flex flex-col items-center gap-1.5 text-[12px] text-[#86868B]"
          >
            <span
              v-if="currentLocationClock"
              class="inline-flex shrink-0 items-center gap-1 whitespace-nowrap rounded-full bg-[#F5F5F7] px-2.5 py-0.5 text-[11.5px] text-[#3A3A3C]"
            >
              {{ currentLocationClock.flag }} {{ currentLocationClock.country }} ·
              <span class="font-medium tabular-nums text-[#1D1D1F]">{{
                currentLocationClock.time
              }}</span>
              <span>{{ currentLocationClock.statusText }}</span>
            </span>
            <div class="flex items-center gap-1.5">
              <span>{{
                current.clueName
                  ? `待甄别来信：${current.clueName}`
                  : '尚未关联 CRM 客户'
              }}</span>
              <button
                v-if="!readOnly"
                type="button"
                class="cursor-pointer rounded-full border-none bg-[#007AFF] px-2.5 py-0.5 text-[11px] font-semibold text-white hover:bg-[#0062CC]"
                :disabled="capturingCustomer"
                @click="handleCaptureToCustomer"
              >
                {{ capturingCustomer ? '收录中…' : '✦ 收录为客户' }}
              </button>
            </div>
          </div>
        </div>

        <!-- 7 轮智能触达进度（所有已关联 CRM 客户均展示：有计划显示进度条，无计划显示暂无进行中） -->
        <div v-if="current.customerId" class="mb-2.5">
          <OutreachDetailPanel
            compact
            :customer-id="current.customerId"
            @fill-draft="(s) => { text = s; }"
          />
        </div>

        <!-- 客户档案 iOS Inset Grouped 信息卡（关联客户时置顶展示核心业务信息） -->
        <template v-if="current.customerId && customerStage !== undefined">
          <div class="im-info-group">
            <div v-if="customer?.countryCode" class="im-info-row">
              <span class="im-info-label">国家与时区</span>
              <span class="truncate text-[12.5px] font-medium text-[#1D1D1F]">
                {{ countryFlag(customer.countryCode) }}
                {{ countryName(customer.countryCode) || customer.countryCode }}
                <template v-if="customerClock">
                  · {{ customerClock.icon }} {{ customerClock.time }}
                </template>
              </span>
            </div>
            <div class="im-info-row">
              <span class="im-info-label">客户等级</span>
              <div class="inline-flex items-center gap-1" role="group" aria-label="标记客户等级">
                <button
                  v-for="lv in CUSTOMER_LEVELS"
                  :key="lv.value"
                  type="button"
                  class="im-level-pill"
                  :class="{ on: customer?.level === lv.value }"
                  :disabled="levelSaving || readOnly"
                  :title="customer?.level === lv.value ? `点击取消 ${lv.label} 类标记` : `标记为 ${lv.label} 类客户`"
                  @click="setCustomerLevel(lv.value)"
                >
                  {{ lv.label }}
                </button>
              </div>
            </div>
            <div class="im-info-row">
              <span class="im-info-label">客户负责人</span>
              <span class="truncate text-[13px] font-medium text-[#1D1D1F]">
                {{ customer?.ownerUserName || '-' }}
              </span>
            </div>
            <div v-if="customer?.mobile" class="im-info-row">
              <span class="im-info-label">联系电话</span>
              <span class="truncate text-[13px] font-medium tabular-nums text-[#1D1D1F]">
                {{ customer.mobile }}
              </span>
            </div>
            <div v-if="customer?.email" class="im-info-row">
              <span class="im-info-label">联系邮箱</span>
              <span class="truncate text-[12.5px] font-medium text-[#1D1D1F]">
                {{ customer.email }}
              </span>
            </div>
            <div v-if="(customer as any)?.source" class="im-info-row">
              <span class="im-info-label">线索来源</span>
              <span class="truncate text-[12.5px] font-medium text-[#1D1D1F]">
                {{ sourceLabel((customer as any).source) }}
              </span>
            </div>
            <div v-if="(customer as any)?.formSource" class="im-info-row">
              <span class="im-info-label">表单来源</span>
              <span class="truncate text-[12.5px] font-medium text-[#1D1D1F]">
                {{ (customer as any).formSource }}
              </span>
            </div>
            <div class="im-info-row">
              <span class="im-info-label">下次跟进</span>
              <span
                class="text-[13px] font-medium tabular-nums"
                :class="
                  customer?.contactNextTime ? 'text-[#C93400]' : 'text-[#86868B]'
                "
              >
                {{ fmtDateTime(customer?.contactNextTime, 'MM-DD HH:mm', '未预约') }}
              </span>
            </div>
          </div>

          <!-- 客户阶段步进条 -->
          <div class="flex flex-col gap-2">
            <div class="flex items-center justify-between text-[12px]">
              <span class="font-semibold text-[#6E6E73]">跟进阶段</span>
              <span class="font-medium text-[#007AFF]">{{
                stageLabel(customerStage)
              }}</span>
            </div>
            <div class="flex gap-1">
              <button
                v-for="s in stageSteps"
                :key="s.value"
                type="button"
                class="flex flex-1 cursor-pointer flex-col items-center gap-1 border-0 bg-transparent p-0"
                :title="`切换阶段为「${s.label}」`"
                @click="changeStage(s.value)"
              >
                <span
                  class="block h-1.5 w-full rounded-full transition-colors"
                  :class="s.done ? 'bg-[#007AFF]' : 'bg-[#E5E5EA]'"
                ></span>
                <span
                  class="text-[10.5px]"
                  :class="
                    s.on ? 'font-semibold text-[#007AFF]' : 'text-[#8E8E93]'
                  "
                  >{{ s.label }}</span
                >
              </button>
            </div>
          </div>

          <!-- 📌 交易备忘（边聊天边记报价、单值与寄样单号，自动与 CRM 同步） -->
          <div class="rounded-2xl border border-[#E5E5EA] bg-white p-3">
            <div class="mb-1.5 flex items-center justify-between">
              <span class="inline-flex items-center gap-1 text-[12px] font-semibold text-[#0071E3]">
                <IconifyIcon icon="lucide:layout-grid" class="size-3.5" />
                交易备忘
              </span>
              <Popover
                :open="imBoardOpen"
                trigger="click"
                placement="left"
                @open-change="openImBoardEdit"
              >
                <template #content>
                  <div class="flex w-64 flex-col gap-2 p-1">
                    <div class="text-[12px] font-bold text-[#1D1D1F]">
                      更新交易备忘（同步至客户档案）
                    </div>
                    <div class="flex gap-1.5">
                      <Select
                        v-model:value="imBoardForm.currency"
                        size="small"
                        class="w-24"
                        :options="CURRENCIES.map((c) => ({ label: c.code, value: c.code }))"
                      />
                      <InputNumber
                        v-model:value="imBoardForm.amount"
                        size="small"
                        :min="0"
                        placeholder="预估单值"
                        class="flex-1"
                      />
                    </div>
                    <DemandProductSelect
                      v-model="imBoardForm.demandProductIds"
                      size="small"
                      placeholder="搜索或选择需求产品"
                    />
                    <Input
                      v-model:value="imBoardForm.quoteTerms"
                      size="small"
                      placeholder="报价条款，如 FOB $18.5"
                    />
                    <Input
                      v-model:value="imBoardForm.sampleInfo"
                      size="small"
                      placeholder="样品进展或快递单号"
                    />
                    <div class="mt-1 flex justify-end gap-1.5">
                      <Button size="small" @click="imBoardOpen = false">取消</Button>
                      <Button
                        size="small"
                        type="primary"
                        :loading="imBoardSaving"
                        @click="saveImBoard"
                      >
                        保存
                      </Button>
                    </div>
                  </div>
                </template>
                  <div class="flex items-center gap-2">
                    <button
                      v-if="aiHealth.configured && messages.length >= 2"
                      type="button"
                      class="cursor-pointer border-0 bg-transparent p-0 text-[11.5px] font-medium text-[#7C3AED] hover:underline"
                      :disabled="aiBoardExtracting"
                      @click="extractImBoardByAi"
                    >
                      {{ aiBoardExtracting ? '提炼中…' : '✦ AI 提炼' }}
                    </button>
                    <a class="text-[11.5px] text-[#0071E3]">编辑</a>
                  </div>
                </Popover>
            </div>
            <div
              v-if="
                customerBoard.amount ||
                (customer as any)?.demandProduct ||
                customerBoard.productQty ||
                customerBoard.quoteTerms ||
                customerBoard.sampleInfo
              "
              class="flex flex-col gap-1 text-[12px] text-[#3A3A3C]"
            >
              <div v-if="customerBoard.amount" class="font-bold text-[#0071E3]">
                预估单值：{{ formatDealMoney(customerBoard.amount, customerBoard.currency) }}
              </div>
              <div v-if="(customer as any)?.demandProduct || customerBoard.productQty" class="truncate">
                需求产品：{{ (customer as any)?.demandProduct || customerBoard.productQty }}
              </div>
              <div v-if="customerBoard.quoteTerms" class="truncate">
                最新报价：{{ customerBoard.quoteTerms }}
              </div>
              <div v-if="customerBoard.sampleInfo" class="truncate">
                寄样进展：{{ customerBoard.sampleInfo }}
              </div>
            </div>
            <div v-else class="text-[11.5px] text-[#8E8E93]">
              聊天中确认的需求产品与报价可随时记录，自动同步至客户档案。
            </div>
          </div>

          <!-- 最近跟进（淡紫柔光摘要卡，呼应参考图「AI 小结 / 跟进摘要」） -->
          <div class="im-summary-card">
            <div class="flex items-center justify-between">
              <span class="inline-flex items-center gap-1 text-[12px] font-semibold text-[#7C3AED]">
                <IconifyIcon icon="lucide:sparkles" class="size-3.5" />
                最近跟进
              </span>
              <span
                v-if="customer?.contactLastTime"
                class="text-[11px] tabular-nums text-[#8E8E93]"
              >
                {{ fmtDateTime(customer.contactLastTime, 'MM-DD HH:mm') }}
              </span>
            </div>
            <div class="mt-1.5 text-[12.5px] leading-[19px] text-[#3A3A3C]">
              {{
                followUpSummaryText(
                  customer?.contactLastContent,
                  customer?.contactLastTime,
                )
              }}
            </div>
          </div>
        </template>

        <!-- 会话协作与属性 iOS 分组卡 -->
        <div class="im-info-group">
          <div class="im-info-row">
            <span class="im-info-label">会话处理人</span>
            <span class="flex items-center gap-1.5 text-[13px] font-medium text-[#1D1D1F]">
              <span class="truncate">{{ current.handlerName || '-' }}</span>
              <a
                v-if="!readOnly"
                class="shrink-0 text-xs font-normal text-[#007AFF]"
                @click="openTransfer"
                >转交</a
              >
            </span>
          </div>
          <div class="im-info-row">
            <span class="im-info-label">优先级</span>
            <Select
              :value="current.priority ?? 0"
              size="small"
              :bordered="false"
              class="-mr-2 w-24 text-right"
              :options="
                PRIORITY_OPTIONS.map((o) => ({
                  label: o.label,
                  value: o.value,
                }))
              "
              aria-label="优先级"
              @change="(v: any) => setPriority(Number(v))"
            />
          </div>
          <div class="im-info-row">
            <Tooltip
              :title="
                readOnly
                  ? '同事公开给团队的会话：可查看消息、写内部备注'
                  : '打开后公司全部成员都能在「团队会话」中查看此会话'
              "
            >
              <span class="im-info-label cursor-help">公开给团队</span>
            </Tooltip>
            <Switch
              size="small"
              :checked="!!current.teamPublic"
              :disabled="readOnly"
              :loading="teamPublicSaving"
              aria-label="公开给团队"
              @change="(v: any) => toggleTeamPublic(!!v)"
            />
          </div>
          <div class="im-info-row">
            <span class="im-info-label">所属渠道</span>
            <span class="truncate text-[12.5px] font-medium text-[#6E6E73]">{{
              accountName(current.accountId) || plat(current).label
            }}</span>
          </div>
          <div v-if="currentSuppressed && isWa(current)" class="im-info-row">
            <span class="im-info-label">发送状态</span>
            <span class="text-[12.5px] font-semibold text-[#FF3B30]">
              已拉黑 · AI 不自动回复
            </span>
          </div>
        </div>

        <div v-if="otherConversations.length" class="flex flex-col gap-1.5">
          <div class="text-[12px] font-semibold text-[#6E6E73]">
            该客户的其他会话
          </div>
          <button
            v-for="o in otherConversations"
            :key="o.id"
            type="button"
            class="flex cursor-pointer items-center gap-2 rounded-xl border-0 bg-[#F5F5F7] px-3 py-2 text-left transition-colors hover:bg-[#EBEBF0]"
            @click="openConversation(o)"
          >
            <span
              class="inline-block size-2 shrink-0 rounded-full"
              :style="{ background: PLATFORM_DOT[o.platform || 'whatsapp'] }"
            ></span>
            <span class="flex min-w-0 flex-1 flex-col">
              <span class="truncate text-[11px] text-[#86868B]"
                >{{ accountName(o.accountId) || plat(o).label }} ·
                {{ smartTime(o.lastMessageTime) }}</span
              >
              <span class="truncate text-[12.5px] text-[#1D1D1F]">{{
                friendlyMessagePreview(o.lastMessagePreview, '暂未发送消息')
              }}</span>
            </span>
            <span
              v-if="o.status === 'resolved'"
              class="shrink-0 text-[11px] text-[#8E8E93]"
              >已解决</span
            >
          </button>
        </div>

        <template v-if="current.customerId && customerStage !== undefined">
          <div class="mt-auto flex flex-col gap-2 pt-1">
            <div class="flex gap-2">
              <button
                type="button"
                class="im-pill-action im-pill-action--soft flex-1 justify-center !h-8"
                @click="openFollow"
              >
                写跟进
              </button>
              <button
                type="button"
                class="im-pill-action im-pill-action--link flex-1 justify-center !h-8"
                @click="
                  router.push({
                    path: '/v3/crm',
                    query: { customerId: String(current.customerId) },
                  })
                "
              >
                打开全景档案 ›
              </button>
            </div>
          </div>
        </template>
        </template>
      </aside>
    </div>

    <Modal
      v-model:open="followOpen"
      destroy-on-close
      title="写客户跟进"
      ok-text="保存记录"
      :width="480"
      wrap-class-name="ap-modal-sheet"
      :confirm-loading="followSaving"
      @ok="saveFollow"
    >
      <div class="ap-sheet-lead">
        <span class="ap-sheet-icon ap-sheet-icon--purple">
          <IconifyIcon icon="lucide:notebook-pen" class="size-5" />
        </span>
        <div class="ap-sheet-subtitle">
          记录本次沟通重点与客户意向，同步沉淀至 CRM 客户档案。
        </div>
      </div>
      <div class="ap-sheet-body">
        <div class="ap-sheet-field">
          <label class="ap-sheet-label">跟进内容</label>
          <Textarea
            v-model:value="followForm.content"
            :auto-size="{ minRows: 4, maxRows: 8 }"
            :maxlength="2000"
            placeholder="这次聊了什么、客户的反馈、下一步要推进的事项…"
          />
        </div>
        <div class="ap-sheet-field">
          <label class="ap-sheet-label">下次联系提醒</label>
          <div>
            <Segmented
              v-model:value="followForm.days"
              :options="FOLLOW_DAYS"
            />
          </div>
        </div>
      </div>
    </Modal>

    <Modal
      v-model:open="remarkOpen"
      destroy-on-close
      :title="remarkTitle"
      ok-text="保存"
      :width="440"
      wrap-class-name="ap-modal-sheet"
      @ok="saveRemark"
    >
      <div class="ap-sheet-body">
        <div class="ap-sheet-field">
          <label class="ap-sheet-label">
            <span>{{ current?.group ? '群聊显示名称' : '客户备注名称' }}</span>
            <span class="ap-sheet-optional">仅改这里的显示名，不会修改 CRM 客户名称</span>
          </label>
          <Input
            v-model:value="remarkText"
            :maxlength="100"
            allow-clear
            :placeholder="
              current?.group
                ? '例如：迪拜灯具客户群'
                : '例如：Rashid（迪拜灯具批发商）'
            "
          />
        </div>
      </div>
    </Modal>

    <Modal
      v-model:open="transferOpen"
      destroy-on-close
      title="转交给同事"
      ok-text="确认转交"
      :width="460"
      wrap-class-name="ap-modal-sheet"
      :confirm-loading="transferSubmitting"
      @ok="doTransfer"
    >
      <div class="ap-sheet-lead">
        <span class="ap-sheet-icon">
          <IconifyIcon icon="lucide:arrow-right-left" class="size-5" />
        </span>
        <div class="ap-sheet-subtitle">
          转交后由所选同事继续接待此会话，你的「我的会话」列表中将不再显示；当前 AI 托管开关保持不变。
        </div>
      </div>
      <div class="ap-sheet-body">
        <div class="ap-sheet-field">
          <label class="ap-sheet-label">接收同事</label>
          <Select
            v-model:value="transferTo"
            show-search
            option-filter-prop="label"
            class="w-full"
            placeholder="搜索并选择同事姓名"
            :options="users.map((u) => ({ value: u.id, label: u.nickname }))"
          />
        </div>
        <div
          v-if="aiHealth.configured && messages.length >= 2"
          class="rounded-xl bg-[#FAF8FF] px-3 py-2.5 text-[12.5px]"
        >
          <Checkbox v-model:checked="transferWithAiSummary">
            <span class="font-medium text-[#5B21B6]">✦ 自动附带 3 行 AI 交接便利贴</span>
          </Checkbox>
          <div class="mt-0.5 pl-6 text-[11.5px] text-[#86868B]">
            自动在内部备注生成买家背景、意向产品/报价与当前卡点，接手同事 5 秒看懂。
          </div>
        </div>
      </div>
    </Modal>

<Modal
    v-model:open="forwardOpen"
    title="转发消息"
    ok-text="转发"
    :confirm-loading="forwardSending"
    :width="480"
    wrap-class-name="ap-modal-sheet"
    @ok="confirmForward"
  >
    <div class="ap-sheet-body">
      <div class="ap-sheet-field">
        <label class="ap-sheet-label">选择要转发到的会话</label>
        <Input
          v-model:value="forwardKeyword"
          allow-clear
          placeholder="搜索客户名称 / 号码"
          aria-label="搜索要转发到的会话"
          class="mb-2"
        />
        <Select
          v-model:value="forwardTargetId"
          class="w-full"
          aria-label="选择要转发到的会话"
          placeholder="选择会话"
          :options="
            forwardTargets.map((c) => ({
              label: `${c.remarkName || c.profileName || c.customerName || '未命名'}${c.waId ? ' · +' + c.waId : ''}`,
              value: c.id,
            }))
          "
          show-search
          :filter-option="false"
        />
      </div>
      <div class="ap-sheet-field">
        <label class="ap-sheet-label">将发送的内容</label>
        <div class="rounded-lg bg-[#F5F5F7] p-2.5 text-[12.5px] whitespace-pre-wrap text-[#3A3A3C]">
          {{ forwardMsg ? `[转发] ${forwardMsg.textBody || ''}` : '' }}
        </div>
      </div>
    </div>
  </Modal>

<Modal
    v-model:open="newOpen"
    destroy-on-close
    title="发起新对话"
    ok-text="确认"
    :confirm-loading="newSending"
    :closable="!newSending"
    :keyboard="!newSending"
    :mask-closable="!newSending"
    :cancel-button-props="{ disabled: newSending }"
    :width="560"
    wrap-class-name="ap-modal-sheet"
    @ok="confirmNewChat"
  >
    <div class="nc-body">
      <div v-if="waAccounts.length > 1" class="nc-field">
        <div class="nc-label">发送号码</div>
        <Select
          v-model:value="newForm.accountId"
          :options="newAccountOptions"
          :disabled="newSending"
          class="w-full"
          aria-label="发送号码"
          placeholder="选择发送号码"
        />
      </div>
      <div class="nc-phone">
        <Select
          v-model:value="newCountry"
          :options="COUNTRY_CODES"
          :filter-option="filterCountry"
          show-search
          class="nc-code"
          :disabled="newSending"
          aria-label="区号"
          placeholder="区号"
        />
        <Input
          v-model:value="newPhone"
          class="nc-input"
          :status="newPhoneError ? 'error' : undefined"
          :aria-invalid="Boolean(newPhoneError)"
          aria-label="电话号码"
          placeholder="请输入电话号码"
          allow-clear
          :disabled="newSending"
          @update:value="newPhoneError = ''"
          @press-enter="confirmNewChat"
        />
      </div>
      <p v-if="newPhoneError" class="nc-error" role="alert">{{ newPhoneError }}</p>
      <p v-else-if="newAccountIsOfficial" class="nc-hint">
        当前为官方 Cloud API 账号：不支持发送前核验号码是否已注册，将直接创建会话，发送结果以回执为准。
      </p>
      <p v-else class="nc-hint">
        输入号码后将自动校验国家/地区区号与号码格式；扫码接入的号码在确认时还会校验是否已注册 WhatsApp。
      </p>
    </div>
  </Modal>

<Modal
    v-model:open="groupOpen"
    destroy-on-close
    title="新建 WhatsApp 群聊"
    ok-text="创建群聊"
    :confirm-loading="groupSending"
    :width="620"
    wrap-class-name="ap-modal-sheet"
    @ok="sendGroup"
  >
    <div class="gc-body">
      <div v-if="evolutionAccounts.length > 1" class="gc-field">
        <div class="gc-label">建群号码</div>
        <Select
          v-model:value="groupForm.accountId"
          :options="
            evolutionAccounts.map((x) => ({
              value: x.id,
              label: x.displayPhone || x.name || '扫码号码',
            }))
          "
          aria-label="建群号码"
          placeholder="选择用于建群的号码"
        />
      </div>
      <div class="gc-field">
        <div class="gc-label">群聊名称</div>
        <Input
          v-model:value="groupForm.subject"
          :maxlength="25"
          allow-clear
          aria-label="群聊名称"
          placeholder="请输入群聊名称"
        >
          <template #suffix>
            <span class="gc-count">{{ groupForm.subject.length }} / 25</span>
          </template>
        </Input>
      </div>
      <div class="gc-field">
        <div class="gc-label">初始成员</div>
        <div class="gc-actions">
          <button type="button" class="gc-action" @click="openPicker('contacts')">
            <IconifyIcon icon="lucide:user-plus" class="size-4" />
            <span>从联系人添加</span>
          </button>
          <button type="button" class="gc-action" @click="openPicker('conversations')">
            <IconifyIcon icon="lucide:message-square-plus" class="size-4" />
            <span>从会话添加</span>
          </button>
        </div>
        <div class="gc-add">
          <Select
            v-model:value="memberCountry"
            :options="COUNTRY_CODES"
            :filter-option="filterCountry"
            show-search
            class="gc-code"
            aria-label="区号"
            placeholder="区号"
          />
          <Input
            v-model:value="memberPhone"
            class="gc-input"
            aria-label="成员电话号码"
            :placeholder="memberCountry + ' 请输入电话号码'"
            allow-clear
            @press-enter="addManualMember"
          />
          <button type="button" class="gc-plus" aria-label="添加成员" @click="addManualMember">
            <IconifyIcon icon="lucide:plus" class="size-4" />
          </button>
        </div>
        <div v-if="groupMembers.length > 0" class="gc-chips">
          <span v-for="m in groupMembers" :key="m.phone" class="gc-chip">
            <span class="gc-chip-text">{{ m.name || m.phone }}</span>
            <button type="button" class="gc-chip-x" aria-label="移除成员" @click="removeMember(m.phone)">
              ×
            </button>
          </span>
        </div>
        <p class="gc-hint">
          已添加 {{ groupMembers.length }} / {{ GROUP_MAX_MEMBERS }} 位成员
        </p>
      </div>
    </div>
  </Modal>

  <Modal
    v-model:open="pickerOpen"
    destroy-on-close
    :title="pickerMode === 'contacts' ? '从联系人添加' : '从会话添加'"
    ok-text="添加"
    :width="520"
    wrap-class-name="ap-modal-sheet"
    @ok="confirmPick"
  >
    <div class="pk-body">
      <Input
        v-model:value="pickerKeyword"
        placeholder="搜索名称或号码"
        allow-clear
        @change="loadPicker"
      />
      <div class="pk-list">
        <button
          v-for="row in pickerRows"
          :key="row.phone"
          type="button"
          class="pk-row"
          :class="{ 'pk-row--on': pickedPhones.includes(row.phone) }"
          @click="togglePick(row.phone)"
        >
          <span class="pk-name">{{ row.name || row.phone }}</span>
          <span class="pk-phone">{{ row.phone }}</span>
        </button>
        <p v-if="!pickerLoading && pickerRows.length === 0" class="pk-empty">
          没有匹配的联系人
        </p>
      </div>
    </div>
  </Modal>

    <Modal
      v-model:open="tplOpen"
      destroy-on-close
      title="发送模板消息"
      ok-text="发送模板"
      :width="540"
      wrap-class-name="ap-modal-sheet"
      @ok="sendTemplate"
    >
      <Spin :spinning="tplLoading">
        <div class="ap-sheet-lead">
          <span class="ap-sheet-icon ap-sheet-icon--purple">
            <IconifyIcon icon="lucide:file-text" class="size-5" />
          </span>
          <div class="ap-sheet-subtitle">
            超出 24 小时会话窗口或使用官方 API 主动触达客户时，可发送已通过 Meta 审核的模板消息。
          </div>
        </div>
        <div class="ap-sheet-body">
          <div class="ap-sheet-field">
            <label class="ap-sheet-label">客户号码</label>
            <Input
              v-model:value="newTo"
              :disabled="!!current && newTo === current.waId"
              :status="tplError ? 'error' : undefined"
              :aria-invalid="Boolean(tplError)"
              placeholder="含国家码，例如 +14155550100"
              @update:value="tplError = ''"
            />
            <p v-if="tplError" class="nc-error" role="alert">
              {{ tplError }}
            </p>
          </div>
          <div class="ap-sheet-field">
            <label class="ap-sheet-label">消息模板</label>
            <Select
              v-model:value="tplKey"
              placeholder="选择已审核通过的模板"
              :options="
                approved.map((t) => ({
                  label: `${t.name}（${t.language}）`,
                  value: `${t.name}|${t.language}`,
                }))
              "
              :not-found-content="
                tplLoading ? '加载中…' : '没有已审核的模板'
              "
            />
          </div>
          <div
            v-if="!tplLoading && approved.length === 0"
            class="ap-sheet-field rounded-2xl bg-[#FFF8EB] p-3.5 text-[12.5px] leading-relaxed text-[#9A5B00]"
          >
            <div class="mb-1 font-semibold text-[#8A4B00]">
              还没有审核通过的模板
            </div>
            <p class="m-0">
              模板要在 Meta 的 WhatsApp 管理后台创建并提交审核（通常几分钟到
              24
              小时）。审核通过后重新打开这个弹窗即可选择；急的话可以先把内容复制出去，走邮件等其它渠道联系客户。
            </p>
            <div class="mt-2.5 flex flex-wrap items-center gap-2">
              <button
                type="button"
                class="im-pill-action"
                @click="copyComposerForTemplate"
              >
                复制输入框内容
              </button>
              <a
                class="im-pill-action"
                href="https://business.facebook.com/wa/manage/message-templates/"
                target="_blank"
                rel="noopener noreferrer"
              >
                打开 Meta 模板管理
              </a>
            </div>
          </div>
          <div
            v-for="(_, i) in tplParams"
            :key="i"
            class="ap-sheet-field"
          >
            <label class="ap-sheet-label">模板变量 #{{ i + 1 }}</label>
            <Input
              v-model:value="tplParams[i]"
              :placeholder="`填写变量 {{${i + 1}}} 的内容`"
            />
          </div>
          <div
            v-if="chosen"
            class="rounded-2xl bg-[#F5F5F8] p-3.5"
          >
            <div class="mb-2 text-[11px] font-semibold text-[#86868B]">
              发送效果预览
            </div>
            <div
              class="ml-auto max-w-[88%] rounded-[16px_16px_4px_16px] bg-[#007AFF] px-3.5 py-2.5 text-[13.5px] leading-relaxed text-white whitespace-pre-wrap shadow-sm"
            >
              {{ templatePreview(chosen, tplParams) }}
            </div>
          </div>
        </div>
      </Spin>
    </Modal>

    <Modal
      v-model:open="correctModalOpen"
      destroy-on-close
      title="纠正 AI 回复并记入长期记忆"
      :confirm-loading="correctSaving"
      ok-text="记住并生效"
      cancel-text="取消"
      @ok="submitCorrectMemory"
    >
      <div class="space-y-3 pt-1">
        <div
          v-if="correctTargetMsg?.content"
          class="rounded-xl bg-[#F5F5F7] px-3 py-2 text-[12px] leading-relaxed text-[#636366]"
        >
          <div class="mb-1 text-[11px] font-medium text-[#86868B]">
            原 AI 自动回复：
          </div>
          <div class="line-clamp-3 whitespace-pre-wrap">
            {{ correctTargetMsg.content }}
          </div>
        </div>
        <div>
          <div class="mb-1.5 text-[12.5px] font-medium text-[#1D1D1F]">
            告诉 AI 下次遇到类似情况该怎么答：
          </div>
          <Input.TextArea
            v-model:value="correctRuleText"
            :rows="3"
            placeholder="例如：不要直接给底价，客户未报采购数量前先礼貌询问数量与目的港，再转我确认。"
            :maxlength="240"
            show-count
          />
          <div class="mt-1 text-[11.5px] text-[#636366]">
            保存后会自动生效，回复外语客户时也会严格遵守。
          </div>
        </div>
      </div>
    </Modal>

    <ImScriptLibraryModal
      ref="scriptModalRef"
      :categories="scriptCategories"
      @saved="reloadScriptLibrary"
    />
  </Page>
</template>

<style scoped>
.apple-im {
  height: 100%;
  color: #1d1d1f;
}

/* 实时连接断开的整页提示条：橙色、轻量、重连后消失 */
.im-live-banner {
  position: absolute;
  top: 10px;
  left: 50%;
  z-index: 40;
  display: inline-flex;
  gap: 6px;
  align-items: center;
  max-width: calc(100% - 24px);
  padding: 6px 12px;
  font-size: 12px;
  font-weight: 600;
  color: #8a5200;
  white-space: nowrap;
  pointer-events: none;
  background: #fff4e0;
  border: 0.5px solid rgb(255 149 0 / 45%);
  border-radius: 999px;
  box-shadow: 0 4px 14px rgb(0 0 0 / 8%);
  transform: translateX(-50%);
  animation: ap-fade-up 200ms var(--ap-ease-out) both;
}

.im-live-banner__retry {
  padding: 2px 8px;
  font-size: 11.5px;
  font-weight: 600;
  color: #8a5200;
  pointer-events: auto;
  cursor: pointer;
  background: rgb(255 255 255 / 70%);
  border: 0.5px solid rgb(255 149 0 / 45%);
  border-radius: 999px;
}

.im-live-banner__retry:hover {
  background: #fff;
}

.im-live-banner__dot {
  width: 6px;
  height: 6px;
  background: #ff9500;
  border-radius: 50%;
  box-shadow: 0 0 0 2px rgb(255 149 0 / 20%);
}
.apple-im .im-panes {
  gap: 0;
  min-height: 0;
  overflow: hidden;
  background: var(--ap-surface);
  border-radius: 0;
  box-shadow: none;
}
.apple-im .im-list {
  width: 312px;
  background: #f6f6f9;
  border: 0;
  border-right: 0.5px solid var(--ap-separator);
  border-radius: 0;
}
.im-list-header {
  border-bottom: 0.5px solid rgb(0 0 0 / 5%);
}
/* 苹果通讯录彩色渐变单字头像 */
.im-avatar {
  display: inline-grid;
  flex: none;
  place-items: center;
  object-fit: cover;
  color: #fff;
  font-weight: 600;
  border-radius: 50%;
  user-select: none;
  box-shadow:
    inset 0 0.5px 0 rgb(255 255 255 / 35%),
    0 1px 3px rgb(0 0 0 / 10%);
}
.im-avatar--md {
  width: 38px;
  height: 38px;
  font-size: 15px;
}
.im-avatar--lg {
  width: 56px;
  height: 56px;
  font-size: 22px;
  box-shadow:
    inset 0 1px 0 rgb(255 255 255 / 38%),
    0 4px 12px rgb(0 0 0 / 10%);
}
/* iOS 风格无边框圆角搜索栏 */
.im-search-box {
  display: flex;
  align-items: center;
  gap: 6px;
  height: 34px;
  padding: 0 10px;
  background: rgb(118 118 128 / 11%);
  border-radius: 10px;
  transition:
    background-color var(--ap-dur-fast),
    box-shadow var(--ap-dur-fast);
}
.im-search-box:focus-within {
  background: #fff;
  box-shadow:
    0 0 0 2px rgb(0 122 255 / 24%),
    0 1px 4px rgb(0 0 0 / 5%);
}
.im-search-box__icon {
  flex: none;
  width: 14px;
  height: 14px;
  color: #8e8e93;
}
.im-search-box__input {
  flex: 1;
  min-width: 0;
  height: 100%;
  padding: 0;
  font-size: 13px;
  color: #1d1d1f;
  background: transparent;
  border: 0;
  outline: none;
}
.im-search-box__input::placeholder {
  color: #8e8e93;
}
.im-search-box__input::-webkit-search-cancel-button {
  display: none;
}
.im-search-box__clear {
  display: grid;
  flex: none;
  place-items: center;
  width: 16px;
  height: 16px;
  padding: 0;
  color: #fff;
  cursor: pointer;
  background: #aeaeb2;
  border: 0;
  border-radius: 50%;
}
.im-search-box__clear:hover {
  background: #8e8e93;
}
.im-status-pills {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 2px;
  padding: 2.5px;
  background: rgb(118 118 128 / 10%);
  border-radius: 9px;
}
.im-status-pill {
  height: 26px;
  padding: 0 6px;
  font-size: 12px;
  font-weight: 500;
  color: var(--ap-label-2);
  white-space: nowrap;
  cursor: pointer;
  background: transparent;
  border: 0;
  border-radius: 7px;
  transition:
    background-color 160ms cubic-bezier(0.16, 1, 0.3, 1),
    color 160ms cubic-bezier(0.16, 1, 0.3, 1),
    box-shadow 160ms cubic-bezier(0.16, 1, 0.3, 1),
    transform 140ms cubic-bezier(0.16, 1, 0.3, 1);
}
.im-status-pill:hover:not(.on) {
  color: var(--ap-label);
}
.im-status-pill:active {
  transform: scale(0.97);
}
.im-status-pill.on {
  font-weight: 600;
  color: var(--ap-label);
  background: #fff;
  box-shadow:
    0 1px 3px rgb(0 0 0 / 8%),
    0 0 0 0.5px rgb(0 0 0 / 4%);
}
.im-list-tabs {
  gap: 4px;
  justify-content: space-between;
}
.im-list-tab {
  padding: 3px 7px;
  font-size: 11.5px;
  font-weight: 500;
  color: #636366;
  white-space: nowrap;
  cursor: pointer;
  background: transparent;
  border: 0;
  border-radius: 999px;
  transition:
    background-color 150ms cubic-bezier(0.16, 1, 0.3, 1),
    color 150ms cubic-bezier(0.16, 1, 0.3, 1);
}
.im-list-tab:hover:not(.is-active) {
  color: #1d1d1f;
  background: rgb(0 0 0 / 4%);
}
.im-list-tab.is-active {
  font-weight: 600;
  color: #0071e3;
  background: rgb(0 113 227 / 11%);
}
.im-contact {
  position: relative;
  margin: 3px 8px;
  padding: 10px 11px;
  border: 0;
  border-radius: 12px;
  transition:
    background-color 160ms cubic-bezier(0.16, 1, 0.3, 1),
    box-shadow 160ms cubic-bezier(0.16, 1, 0.3, 1),
    transform 140ms cubic-bezier(0.16, 1, 0.3, 1);
}
.im-contact:hover:not(.im-selected) {
  background: rgb(0 0 0 / 3.5%);
}
.im-contact:active {
  transform: scale(0.992);
}
.im-contact.im-selected {
  background: #fff;
  color: var(--ap-label);
  box-shadow:
    0 2px 10px rgb(0 0 0 / 6%),
    0 0 0 0.5px rgb(0 0 0 / 5%);
}
.im-contact:focus-visible,
.apple-im button:focus-visible {
  outline: 2px solid #0071e3;
  outline-offset: 2px;
}
.apple-im .im-thread {
  border: 0;
  border-radius: 0;
  min-height: 0;
  background: #f5f5f8;
}
.im-empty-glyph {
  display: grid;
  place-items: center;
  width: 60px;
  height: 60px;
  color: #0071e3;
  background: linear-gradient(180deg, #fff 0%, #eef4ff 100%);
  border-radius: 20px;
  box-shadow:
    0 4px 16px rgb(0 113 227 / 12%),
    0 0 0 0.5px rgb(0 113 227 / 14%);
}
.apple-im .im-toolbar {
  flex-shrink: 0;
  height: auto;
  min-height: 64px;
  margin: 0;
  padding: 11px 20px;
  border: 0;
  border-bottom: 0.5px solid var(--ap-separator);
  border-radius: 0;
  background: rgb(255 255 255 / 92%);
  backdrop-filter: blur(18px);
  box-shadow: none;
}
.im-icon-ghost {
  display: inline-grid;
  flex: none;
  place-items: center;
  width: 22px;
  height: 22px;
  padding: 0;
  color: #636366;
  cursor: pointer;
  background: transparent;
  border: 0;
  border-radius: 6px;
  transition:
    color 150ms cubic-bezier(0.16, 1, 0.3, 1),
    background-color 150ms cubic-bezier(0.16, 1, 0.3, 1);
}
.im-icon-ghost:hover {
  color: #1d1d1f;
  background: rgb(0 0 0 / 5%);
}
.im-crm-chip {
  display: inline-flex;
  align-items: center;
  height: 20px;
  padding: 0 8px;
  font-size: 11px;
  font-weight: 600;
  white-space: nowrap;
  cursor: pointer;
  border: 0;
  border-radius: 999px;
}
.im-crm-chip--blue {
  color: #0071e3;
  background: rgb(0 113 227 / 10%);
}
.im-crm-chip--blue:hover {
  background: rgb(0 113 227 / 16%);
}
.im-crm-chip--teal {
  color: #00827c;
  background: rgb(0 199 190 / 14%);
}
.im-ai-toggle {
  display: inline-flex;
  gap: 6px;
  align-items: center;
  padding: 4px 10px 4px 6px;
  font-size: 12px;
  font-weight: 500;
  color: #3a3a3c;
  cursor: pointer;
  background: #f5f5f7;
  border-radius: 999px;
}
.im-ai-toggle--global {
  flex-shrink: 0;
  gap: 5px;
  padding: 3px 9px 3px 5px;
  font-size: 11.5px;
  font-weight: 600;
  transition: background 0.16s ease, color 0.16s ease;
}
.im-ai-toggle--global:hover {
  background: #ebebef;
}
.im-ai-toggle--global.is-on {
  color: #1f7a34;
  background: #eaf9ee;
}
.im-ai-toggle--global.is-disabled {
  cursor: not-allowed;
  opacity: 0.55;
}
.im-batch-ai-card {
  width: 268px;
  padding: 2px;
}
.im-batch-ai-icon {
  display: inline-flex;
  flex-shrink: 0;
  align-items: center;
  justify-content: center;
  width: 32px;
  height: 32px;
  border-radius: 10px;
}
.im-batch-ai-icon.is-on {
  color: #0071e3;
  background: #e8f2ff;
}
.im-batch-ai-icon.is-off {
  color: #48484a;
  background: #f2f2f7;
}
.im-batch-ai-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  height: 32px;
  font-size: 12.5px;
  font-weight: 600;
  cursor: pointer;
  border: none;
  border-radius: 9px;
  transition:
    background-color 160ms cubic-bezier(0.16, 1, 0.3, 1),
    color 160ms cubic-bezier(0.16, 1, 0.3, 1),
    transform 120ms cubic-bezier(0.16, 1, 0.3, 1);
}
.im-batch-ai-btn:active:not(:disabled) {
  transform: scale(0.97);
}
.im-batch-ai-btn:disabled {
  cursor: not-allowed;
  opacity: 0.55;
}
.im-batch-ai-btn--cancel {
  color: #3a3a3c;
  background: #f2f2f7;
}
.im-batch-ai-btn--cancel:hover:not(:disabled) {
  background: #e5e5ea;
}
.im-batch-ai-btn--primary {
  color: #fff;
  background: #0071e3;
}
.im-batch-ai-btn--primary:hover:not(:disabled) {
  background: #0077ed;
}
.im-batch-ai-btn--dark {
  color: #fff;
  background: #1d1d1f;
}
.im-batch-ai-btn--dark:hover:not(:disabled) {
  background: #3a3a3c;
}
.im-pill-action {
  display: inline-flex;
  gap: 5px;
  align-items: center;
  height: 30px;
  padding: 0 13px;
  font-size: 12.5px;
  font-weight: 600;
  white-space: nowrap;
  cursor: pointer;
  border: 0;
  border-radius: 999px;
  transition:
    background-color var(--ap-dur-fast),
    color var(--ap-dur-fast),
    transform var(--ap-dur-fast) var(--ap-ease),
    opacity var(--ap-dur-fast);
}
.im-pill-action:active:not(:disabled) {
  transform: scale(0.96);
}
.im-pill-action:disabled {
  opacity: 0.45;
  cursor: not-allowed;
}
.im-pill-action--primary {
  color: #fff;
  background: #0071e3;
  box-shadow: 0 2px 8px rgb(0 113 227 / 24%);
}
.im-pill-action--primary:hover:not(:disabled) {
  background: #0066cc;
}
.im-pill-action--soft {
  color: #3a3a3c;
  background: #f2f2f7;
}
.im-pill-action--soft:hover:not(:disabled) {
  color: #1d1d1f;
  background: #e5e5ea;
}
.im-pill-action--link {
  color: #0071e3;
  background: rgb(0 113 227 / 8%);
}
.im-pill-action--link:hover:not(:disabled) {
  background: rgb(0 113 227 / 14%);
}
.im-circle-action {
  display: grid;
  flex: none;
  place-items: center;
  width: 30px;
  height: 30px;
  padding: 0;
  color: #636366;
  cursor: pointer;
  background: #f2f2f7;
  border: 0;
  border-radius: 50%;
  transition:
    background-color 160ms cubic-bezier(0.16, 1, 0.3, 1),
    color 160ms cubic-bezier(0.16, 1, 0.3, 1),
    transform 140ms cubic-bezier(0.16, 1, 0.3, 1);
}
.im-circle-action:hover {
  color: #1d1d1f;
  background: #e5e5ea;
}
.im-circle-action:active {
  transform: scale(0.94);
}
.im-circle-action.is-starred {
  color: #ff9500;
  background: #fff4e0;
}
.apple-im .im-messages {
  min-height: 100px;
  padding: 20px 24px;
  flex: 1;
  background: #f5f5f8;
}
.im-bubble {
  word-break: break-word;
  animation: imBubbleIn 200ms cubic-bezier(0.16, 1, 0.3, 1) both;
}
.im-bubble--in {
  color: #1d1d1f;
  background: #fff;
  border-radius: 18px 18px 18px 5px;
  box-shadow:
    0 1px 2px rgb(0 0 0 / 5%),
    0 0 0 0.5px rgb(0 0 0 / 4%);
}
.im-bubble--out {
  color: #fff;
  background: #0071e3;
  border-radius: 18px 18px 5px 18px;
  box-shadow: 0 2px 8px rgb(0 113 227 / 22%);
}
.im-bubble--ai {
  color: #fff;
  background: linear-gradient(135deg, #6d4ce6 0%, #0071e3 100%);
  border-radius: 18px 18px 5px 18px;
  box-shadow: 0 3px 12px rgb(92 86 230 / 22%);
}

/* 蓝色 / 渐变气泡里选中文字：全局选中色是「蓝色 20%」，铺在蓝底上几乎看不出来，
   改成浅蓝底 + 深蓝字，选中范围一眼可见（复制聊天内容时尤其需要） */
.im-bubble--out::selection,
.im-bubble--out ::selection,
.im-bubble--ai::selection,
.im-bubble--ai ::selection {
  color: #003a70;
  background: #d6ecff;
}

/* 深色主题下白字气泡的选中色再亮一点，保证对比 */
.dark .im-bubble--out::selection,
.dark .im-bubble--out ::selection,
.dark .im-bubble--ai::selection,
.dark .im-bubble--ai ::selection {
  color: #002b52;
  background: #b9dcff;
}
.apple-im .im-composer {
  flex-shrink: 0;
  max-height: 52%;
  overflow: auto;
  margin: 0 20px 18px;
  padding: 12px 16px;
  background: var(--ap-surface);
  border: 0;
  border-radius: 18px;
  box-shadow:
    0 2px 12px rgb(0 0 0 / 5%),
    0 0 0 0.5px rgb(0 0 0 / 6%);
  transition:
    background-color 200ms cubic-bezier(0.16, 1, 0.3, 1),
    box-shadow 200ms cubic-bezier(0.16, 1, 0.3, 1);
}
.apple-im .im-composer--note {
  background: #fffdf4;
  box-shadow:
    0 2px 12px rgb(178 94 0 / 8%),
    0 0 0 1px rgb(178 94 0 / 20%);
}
.apple-im .im-composer--teach {
  background: #faf8ff;
  box-shadow:
    0 2px 12px rgb(124 58 237 / 10%),
    0 0 0 1px rgb(124 58 237 / 28%);
}
.apple-im .im-composer:focus-within {
  box-shadow:
    0 0 0 2.5px var(--ap-accent-ring),
    0 4px 16px rgb(0 0 0 / 7%);
}
.apple-im .im-composer :deep(.ant-input) {
  border: 0;
  background: transparent !important;
  box-shadow: none !important;
}
.apple-im .im-composer :deep(.ant-btn) {
  border-radius: 8px;
}
.apple-im .im-draft {
  border: 1px solid rgb(175 82 222 / 26%);
  background: #fff;
  border-radius: 16px;
  box-shadow: 0 4px 18px rgb(175 82 222 / 8%);
}
.im-draft-wrap {
  padding: 0 20px 10px;
  background: #f5f5f8;
  animation: imPanelIn 200ms cubic-bezier(0.16, 1, 0.3, 1);
}
.im-new-btn {
  display: grid;
  flex: none;
  place-items: center;
  width: 28px;
  height: 28px;
  color: #0071e3;
  cursor: pointer;
  background: #e8f2ff;
  border: 0;
  border-radius: 50%;
  transition:
    background-color 160ms cubic-bezier(0.16, 1, 0.3, 1),
    transform 140ms cubic-bezier(0.16, 1, 0.3, 1);
}
.im-new-btn:hover {
  background: #d8e9ff;
}
.im-new-btn:active {
  transform: scale(0.92);
}
.im-tool-btn {
  display: grid;
  place-items: center;
  width: 30px;
  height: 30px;
  color: #636366;
  cursor: pointer;
  background: transparent;
  border: 0;
  border-radius: 50%;
  transition:
    background-color 160ms cubic-bezier(0.16, 1, 0.3, 1),
    color 160ms cubic-bezier(0.16, 1, 0.3, 1),
    transform 140ms cubic-bezier(0.16, 1, 0.3, 1);
}
.im-tool-btn:hover:not(:disabled) {
  color: #1d1d1f;
  background: #f2f2f7;
}
.im-tool-btn--ai {
  color: #7c3aed;
}
.im-tool-btn--ai:hover:not(:disabled) {
  color: #6d28d9;
  background: rgb(139 92 246 / 10%);
}
.im-tool-btn:active {
  transform: scale(0.92);
}
.im-send-circle {
  display: grid;
  flex: none;
  place-items: center;
  width: 32px;
  height: 32px;
  color: #fff;
  cursor: pointer;
  background: #0071e3;
  border: 0;
  border-radius: 50%;
  box-shadow: 0 2px 8px rgb(0 113 227 / 28%);
  transition:
    background-color 160ms cubic-bezier(0.16, 1, 0.3, 1),
    transform 140ms cubic-bezier(0.16, 1, 0.3, 1),
    opacity 160ms ease;
}
.im-send-circle:hover:not(:disabled) {
  background: #0066cc;
}
.im-send-circle:active:not(:disabled) {
  transform: scale(0.92);
}
.im-send-circle:disabled {
  cursor: not-allowed;
  opacity: 0.35;
  box-shadow: none;
}
.im-info-group {
  overflow: hidden;
  background: #f5f5f7;
  border-radius: 14px;
}
.im-info-row {
  display: flex;
  gap: 10px;
  align-items: center;
  justify-content: space-between;
  min-height: 38px;
  padding: 5px 13px;
}
.im-info-row + .im-info-row {
  border-top: 0.5px solid rgb(0 0 0 / 6%);
}
.im-info-label {
  flex: none;
  font-size: 12.5px;
  color: #636366;
}
.im-level-pill {
  display: inline-grid;
  place-items: center;
  width: 24px;
  height: 22px;
  padding: 0;
  font-size: 11.5px;
  font-weight: 600;
  color: #636366;
  cursor: pointer;
  background: #fff;
  border: 0.5px solid rgb(60 60 67 / 14%);
  border-radius: 6px;
  transition:
    background-color 150ms cubic-bezier(0.16, 1, 0.3, 1),
    color 150ms cubic-bezier(0.16, 1, 0.3, 1),
    border-color 150ms cubic-bezier(0.16, 1, 0.3, 1),
    transform 120ms cubic-bezier(0.16, 1, 0.3, 1);
}
.im-level-pill:hover:not(:disabled):not(.on) {
  color: #0071e3;
  border-color: rgb(0 113 227 / 35%);
  background: #eef5ff;
}
.im-level-pill.on {
  color: #fff;
  background: #0071e3;
  border-color: #0071e3;
}
.im-level-pill:active:not(:disabled) {
  transform: scale(0.94);
}
.im-level-pill:disabled {
  cursor: not-allowed;
  opacity: 0.5;
}
.im-summary-card {
  padding: 11px 13px;
  background: linear-gradient(180deg, #faf7ff 0%, #f5f0ff 100%);
  border: 0.5px solid rgb(139 92 246 / 18%);
  border-radius: 14px;
  animation: imPanelIn 200ms cubic-bezier(0.16, 1, 0.3, 1);
}
.apple-im .im-inspector {
  width: 276px;
  border: 0;
  border-left: 0.5px solid var(--ap-separator);
  border-radius: 0;
  padding: 18px 16px;
  background: var(--ap-surface);
}
.im-send-tools {
  flex-wrap: wrap;
  gap: 10px;
  align-items: center;
}
.im-send-tools > :last-child {
  margin-left: auto;
  flex-shrink: 0;
}
@media (width <= 1450px) and (width >= 1024px) {
  .apple-im .im-list {
    width: 288px;
  }
  .apple-im .im-inspector {
    width: 252px;
  }
  .apple-im .im-toolbar {
    padding: 10px 14px;
  }
}
@media (width <= 1100px) {
  .apple-im .im-inspector {
    display: none;
  }
  .apple-im .im-list {
    width: 268px;
  }
}
@media (width <= 1023px) {
  .apple-im .im-list {
    width: 100%;
  }
}
@media (width <= 760px) {
  .apple-im .im-composer {
    margin: 0 10px 10px;
    padding: 10px 12px;
  }
  .apple-im .im-messages {
    padding: 14px;
  }
}
.apple-im ::selection {
  color: #1d1d1f;
  background: rgb(0 113 227 / 16%);
}
.im-list-scroll::-webkit-scrollbar,
.apple-im .im-messages::-webkit-scrollbar,
.apple-im .im-inspector::-webkit-scrollbar,
.apple-im .im-composer::-webkit-scrollbar,
.pk-list::-webkit-scrollbar {
  width: 6px;
  height: 6px;
}
.im-list-scroll::-webkit-scrollbar-track,
.apple-im .im-messages::-webkit-scrollbar-track,
.apple-im .im-inspector::-webkit-scrollbar-track,
.apple-im .im-composer::-webkit-scrollbar-track,
.pk-list::-webkit-scrollbar-track {
  background: transparent;
}
.im-list-scroll::-webkit-scrollbar-thumb,
.apple-im .im-messages::-webkit-scrollbar-thumb,
.apple-im .im-inspector::-webkit-scrollbar-thumb,
.apple-im .im-composer::-webkit-scrollbar-thumb,
.pk-list::-webkit-scrollbar-thumb {
  background: rgb(60 60 67 / 18%);
  border-radius: 999px;
}
.im-list-scroll::-webkit-scrollbar-thumb:hover,
.apple-im .im-messages::-webkit-scrollbar-thumb:hover,
.apple-im .im-inspector::-webkit-scrollbar-thumb:hover,
.apple-im .im-composer::-webkit-scrollbar-thumb:hover,
.pk-list::-webkit-scrollbar-thumb:hover {
  background: rgb(60 60 67 / 32%);
}
@keyframes imBubbleIn {
  from {
    opacity: 0;
    transform: translateY(5px);
  }
  to {
    opacity: 1;
    transform: translateY(0);
  }
}
@keyframes imPanelIn {
  from {
    opacity: 0;
    transform: translateY(4px);
  }
  to {
    opacity: 1;
    transform: translateY(0);
  }
}
@media (prefers-reduced-motion: reduce) {
  .im-bubble,
  .im-draft-wrap,
  .im-summary-card {
    animation: none;
  }
  .im-contact,
  .im-status-pill,
  .im-pill-action,
  .im-circle-action,
  .im-tool-btn,
  .im-send-circle,
  .im-new-btn,
  .im-batch-ai-btn {
    transition:
      background-color 0.12s ease,
      color 0.12s ease,
      border-color 0.12s ease,
      opacity 0.12s ease;
  }
  .im-contact:active,
  .im-status-pill:active,
  .im-pill-action:active,
  .im-circle-action:active,
  .im-tool-btn:active,
  .im-send-circle:active,
  .im-new-btn:active,
  .im-batch-ai-btn:active {
    transform: none;
  }
}
/* ===== 发起新对话 / 新建群聊（新版弹窗） ===== */
.nc-body {
  padding: 4px 2px 0;
}
.nc-field {
  display: flex;
  flex-direction: column;
  gap: 8px;
  margin-bottom: 14px;
}
.nc-label {
  font-size: 14px;
  font-weight: 600;
  color: #1c1c1e;
}
.nc-phone {
  display: flex;
  gap: 8px;
}
.nc-code {
  width: 136px;
  flex: none;
}
.nc-input {
  flex: 1;
}
.nc-hint {
  margin-top: 10px;
  font-size: 13px;
  color: #636366;
}
.gc-body {
  display: flex;
  flex-direction: column;
  gap: 18px;
  padding: 2px 2px 0;
}
.gc-field {
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.gc-label {
  font-size: 15px;
  font-weight: 600;
  color: #1c1c1e;
}
.gc-count {
  font-size: 12px;
  color: #636366;
}
.gc-actions {
  display: flex;
  gap: 20px;
}
.gc-action {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 0;
  border: 0;
  background: none;
  color: #1c1c1e;
  font-size: 14px;
  cursor: pointer;
}
.gc-action:hover {
  color: #0071e3;
}
.gc-add {
  display: flex;
  gap: 8px;
  align-items: center;
}
.gc-code {
  width: 136px;
  flex: none;
}
.gc-input {
  flex: 1;
}
.gc-plus {
  width: 36px;
  height: 36px;
  flex: none;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  border: 1px solid #d2d2d7;
  border-radius: 10px;
  background: #fff;
  color: #1c1c1e;
  cursor: pointer;
}
.gc-plus:hover {
  border-color: #0071e3;
  color: #0071e3;
}
.gc-chips {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}
.gc-chip {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 4px 8px 4px 10px;
  border-radius: 999px;
  background: #f2f2f7;
  font-size: 13px;
  color: #1c1c1e;
}
.gc-chip-x {
  border: 0;
  background: none;
  color: #8e8e93;
  font-size: 15px;
  line-height: 1;
  cursor: pointer;
}
.gc-chip-x:hover {
  color: #ff3b30;
}
.gc-hint {
  font-size: 12px;
  color: #636366;
}
.pk-body {
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.pk-list {
  max-height: 340px;
  overflow: auto;
  display: flex;
  flex-direction: column;
}
.pk-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 10px 12px;
  border: 0;
  border-radius: 10px;
  background: none;
  text-align: left;
  cursor: pointer;
}
.pk-row:hover {
  background: #f2f2f7;
}
.pk-row--on {
  background: #e8f1ff;
}
.pk-name {
  font-size: 14px;
  color: #1c1c1e;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.pk-phone {
  flex: none;
  font-size: 12px;
  color: #636366;
}
.pk-empty {
  padding: 24px 0;
  text-align: center;
  color: #636366;
  font-size: 13px;
}


.im-msg-action {
  display: inline-flex;
  gap: 2px;
  align-items: center;
  padding: 1px 5px;
  font-size: 11px;
  color: #48484a;
  cursor: pointer;
  background: transparent;
  border: 0;
  border-radius: 999px;
}

.im-msg-action:hover {
  color: #0071e3;
  background: rgb(0 113 227 / 8%);
}

@media (hover: none) {
  /* 触屏没有 hover：操作条常驻，避免无法使用 */
  .im-msg-wrap .im-msg-actions {
    position: static;
    display: flex;
    margin-bottom: 3px;
    box-shadow: none;
  }
}

.nc-error {
  margin: 6px 0 0;
  font-size: 12px;
  color: #d70015;
}
</style>
