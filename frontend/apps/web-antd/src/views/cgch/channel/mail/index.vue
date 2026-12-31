<script lang="ts" setup>
/**
 * 邮件工作台：左侧邮箱与文件夹，中间邮件列表，右侧正文、往来记录与回复。
 * 邮件 HTML 放在禁用脚本的 iframe 里展示，避免来信中的脚本执行。
 */
import { fmtDateTime } from '#/utils/datetime';
import { cleanMailPreview, mailListErrorText, stripHtmlTags } from './mail-preview';
import { decodeHtmlEntities } from '#/utils/html-entities';
import type { ChannelMailApi } from '#/api/channel/mail';
import type { AiPolishScene, ChannelAiApi } from '#/api/channel/ai';
import type { MailTemplateApi } from '#/api/channel/mail-template';
import { getMailTemplates } from '#/api/channel/mail-template';
import { ApSkeleton } from '#/components/apple';
import AiHealthBanner, {
  refreshTenantAiHealth,
  useTenantAiStatus,
} from '#/components/apple/AiHealthBanner.vue';
import { Tinymce } from '#/components/tinymce';
import {
  assistLearnFaq,
  assistPolish,
  closeDraft,
  draftMail,
  DRAFT_REASON,
  getPendingDraft,
} from '#/api/channel/ai';

import {
  clearComposeDraft,
  loadComposeDraft,
  saveComposeDraft,
  useSharedMailDraftStore,
} from './mail-drafts';

import {
  computed,
  onActivated,
  onMounted,
  onUnmounted,
  reactive,
  ref,
  watch,
} from 'vue';
import { onBeforeRouteLeave, useRoute, useRouter } from 'vue-router';

import { Page } from '@vben/common-ui';
import { IconifyIcon } from '@vben/icons';

import { onChannelRealtime } from '#/utils/channel-realtime';

import {
  Badge,
  Button,
  Empty,
  Input,
  message,
  Modal,
  Pagination,
  Popconfirm,
  Popover,
  Select,
  Spin,
  Tag,
  Textarea,
  Tooltip,
} from 'ant-design-vue';

import {
  formatSize,
  getMail,
  getMailAccountList,
  getMailPage,
  getMailThread,
  sendMail,
  syncMailAccount,
  batchArchiveMail,
  batchReadMail,
  batchTrashMail,
  trashMail,
  uploadMailAttachment,
} from '#/api/channel/mail';
import {
  loadTranslatePrefs,
  looksChinese,
  needsChineseTranslation,
  translateTexts,
} from '#/api/channel/translate';

defineOptions({ name: 'CgchChannelMail' });

/** 嵌入「会话」页时：邮箱由左栏选择，隐藏本页的邮箱下拉 */
const props = defineProps<{
  accountId?: number;
  embedded?: boolean;
  openId?: number;
}>();

const router = useRouter();
const route = useRoute();

const VIEWS: { key: ChannelMailApi.View; label: string }[] = [
  { key: 'inbox', label: '收件箱' },
  { key: 'unreplied', label: '未回复' },
  { key: 'archive', label: '归档' },
  { key: 'sent', label: '已发送' },
  { key: 'trash', label: '已删除' },
];

const accounts = ref<ChannelMailApi.Account[]>([]);
const accountId = ref<number | undefined>(props.accountId); // undefined = 全部邮箱
watch(
  () => props.accountId,
  (v) => {
    accountId.value = v;
  },
);
const view = ref<ChannelMailApi.View>('inbox');
const keyword = ref('');
/** 只看客户邮件：服务端按发件人域名/系统前缀过滤营销通知（MAIL-01） */
const onlyCustomer = ref(false);
/** 列表批量选择（已读/未读/归档/删除）（MAIL-01） */
const selectedIds = ref<number[]>([]);
function toggleSelect(id: number) {
  selectedIds.value = selectedIds.value.includes(id)
    ? selectedIds.value.filter((x) => x !== id)
    : [...selectedIds.value, id];
}
function selectAllVisible() {
  const visible = list.value.map((m) => m.id);
  const allSelected =
    visible.length > 0 && visible.every((id) => selectedIds.value.includes(id));
  selectedIds.value = allSelected
    ? selectedIds.value.filter((id) => !visible.includes(id))
    : Array.from(new Set([...selectedIds.value, ...visible]));
}
function setOnlyCustomer(v: boolean) {
  onlyCustomer.value = v;
  pageNo.value = 1;
  selectedIds.value = [];
  void loadList();
}
const batchBusy = ref(false);
async function batchAction(
  kind: 'archive' | 'read' | 'restore' | 'trash' | 'unread',
) {
  const ids = [...selectedIds.value];
  if (ids.length === 0 || batchBusy.value) return;
  if (kind === 'trash') {
    const ok = await new Promise<boolean>((resolve) => {
      Modal.confirm({
        title: `删除选中的 ${ids.length} 封邮件？`,
        content: '删除后会移到「已删除」，可以在左侧「已删除」里找回',
        okText: '删除',
        okButtonProps: { danger: true },
        cancelText: '取消',
        onOk: () => resolve(true),
        onCancel: () => resolve(false),
      });
    });
    if (!ok) return;
  }
  batchBusy.value = true;
  try {
    if (kind === 'trash') await batchTrashMail(ids);
    else if (kind === 'archive') await batchArchiveMail(ids, false);
    else if (kind === 'restore') await batchArchiveMail(ids, true);
    else await batchReadMail(ids, kind === 'read');
    message.success(
      kind === 'trash'
        ? `已删除 ${ids.length} 封（可在「已删除」里找回）`
        : kind === 'archive'
          ? `已归档 ${ids.length} 封`
          : kind === 'restore'
            ? `已恢复 ${ids.length} 封到收件箱`
            : kind === 'read'
              ? `已标记 ${ids.length} 封为已读`
              : `已标记 ${ids.length} 封为未读`,
    );
    selectedIds.value = [];
    if (current.value && ids.includes(current.value.id)) leaveMail();
    await loadList();
  } catch (error: any) {
    message.error(error?.message || '批量操作失败，请重试');
  } finally {
    batchBusy.value = false;
  }
}
const pageNo = ref(1);
const pageSize = 20;
const total = ref(0);
const list = ref<ChannelMailApi.Message[]>([]);
const listLoading = ref(false);

const current = ref<ChannelMailApi.Message>();
const thread = ref<ChannelMailApi.Message[]>([]);
const detailLoading = ref(false);

const accountOptions = computed(() => [
  { label: '全部邮箱', value: undefined as any },
  ...accounts.value.map((a) => ({ label: a.email, value: a.id })),
]);
const unrepliedTotal = computed(() =>
  accounts.value.reduce((n, a) => n + (a.unrepliedCount ?? 0), 0),
);

const accountsLoading = ref(true);
/** 避免首次挂载时 onActivated 与 onMounted 重复请求 */
let mountedOnce = false;

// 页面被 KeepAlive 时，从看板/通知再次带 openId 进来不会重新 onMounted：监听 openId 直接打开邮件
watch(
  () => props.openId,
  async (id) => {
    if (!id || current.value?.id === id) return;
    await open({ id } as ChannelMailApi.Message).catch(() => {});
  },
);

const accountsError = ref('');
async function loadAccounts() {
  accountsLoading.value = true;
  accountsError.value = '';
  try {
    accounts.value = await getMailAccountList();
  } catch (error: any) {
    // 邮箱账号加载失败不能表现成"没有绑定邮箱"，否则用户会以为配置丢了
    accountsError.value = error?.message || '邮箱账号加载失败，请检查网络后重试';
    message.warning(accountsError.value);
  } finally {
    accountsLoading.value = false;
  }
}

const listError = ref('');

let listSeq = 0;
async function loadList() {
  // 快速切换文件夹/邮箱时，先发后到的旧响应不能覆盖新数据
  const seq = ++listSeq;
  listLoading.value = true;
  listError.value = '';
  try {
    const res = await getMailPage({
      pageNo: pageNo.value,
      pageSize,
      accountId: accountId.value,
      view: view.value,
      keyword: keyword.value || undefined,
      onlyCustomer: onlyCustomer.value || undefined,
    });
    if (seq !== listSeq) return;
    list.value = res.list;
    total.value = res.total;
    selectedIds.value = [];
  } catch (error: any) {
    if (seq !== listSeq) return;
    // 加载失败要和「文件夹为空」区分开，否则用户会以为邮件没了
    list.value = [];
    total.value = 0;
    listError.value = error?.message || '邮件列表加载失败';
  } finally {
    if (seq === listSeq) listLoading.value = false;
  }
}

watch([accountId, view], () => {
  pageNo.value = 1;
  if (current.value && hasReplyContent()) {
    stashReply(current.value.id);
    message.info('这封邮件的回复已暂存，重新打开可以接着写');
  }
  current.value = undefined;
  aiDraft.value = undefined;
  aiDraftManual.value = false;
  loadList();
});

/**
 * 把「当前打开的是哪封邮件」写进地址栏（?id=），
 * 刷新、收藏、把链接发给同事都能回到同一封；原来 hash 一直是 ?channel=mail。
 */
function syncMailUrl(id?: number) {
  const query: Record<string, any> = { ...route.query };
  if (id) query.id = String(id);
  else delete query.id;
  if (String(route.query.id ?? '') === String(query.id ?? '')) return;
  void router.replace({ query });
}

let mailOpenSeq = 0;
async function open(item: ChannelMailApi.Message) {
  const seq = ++mailOpenSeq;
  // 同一封邮件只是刷新详情时，保留正在编辑的内容，不走暂存/恢复
  const sameMail = current.value?.id === item.id;
  // 切到别的邮件前，先把当前这封没发出去的回复存起来，重开时能接着写
  if (current.value && !sameMail) stashReply(current.value.id);
  detailLoading.value = true;
  try {
    const [detail, history] = await Promise.all([
      getMail(item.id),
      getMailThread(item.id),
    ]);
    if (seq !== mailOpenSeq) return;
    current.value = detail;
    thread.value = history;
    syncMailUrl(detail.id);
    item.readStatus = true;
    if (!sameMail) {
      restoreReply(detail.id);
      aiDraftManual.value = false;
    }
    // 已经填过内容（或已经采用过草稿）就不再弹 AI 草稿卡片，避免重复
    const draft =
      detail.direction === 1 && !replyText.value.trim()
        ? ((await getPendingDraft('mail', detail.id, { showErrorMessage: false }).catch(() => null)) ?? undefined)
        : undefined;
    if (seq !== mailOpenSeq) return;
    showPendingMailDraft(draft);
  } finally {
    if (seq === mailOpenSeq) {
      detailLoading.value = false;
    }
  }
}

const syncing = ref(false);
async function syncAll() {
  syncing.value = true;
  try {
    const ids = accountId.value
      ? [accountId.value]
      : accounts.value.map((a) => a.id!);
    let n = 0;
    for (const id of ids) n += await syncMailAccount(id);
    message.success(n > 0 ? `收到 ${n} 封新邮件` : '没有新邮件');
    await Promise.all([loadAccounts(), loadList()]);
  } finally {
    syncing.value = false;
  }
}

async function trash() {
  if (!current.value) return;
  await trashMail(current.value.id);
  message.success('已移到已删除');
  current.value = undefined;
  await loadList();
}

/** 从「已删除」恢复到收件箱（AUD-02） */
async function restoreCurrent() {
  const m = current.value;
  if (!m) return;
  await batchArchiveMail([m.id], true);
  message.success('已恢复到收件箱');
  current.value = undefined;
  await loadList();
}

/** 归档当前邮件（列表批量归档共用同一接口） */
async function archiveCurrent() {
  const m = current.value;
  if (!m) return;
  await batchArchiveMail([m.id], false);
  message.success('已归档');
  leaveMail();
  await loadList();
}

/** 标记为未读（外贸场景常见的"稍后再看"） */
async function markCurrentUnread() {
  const m = current.value;
  if (!m) return;
  await batchReadMail([m.id], false);
  m.readStatus = false;
  message.success('已标记为未读');
  await loadList();
}

/** 列表/详情里清洗预览：去掉残留标签与 HTML 实体（MAIL-04） */
const stripTags = stripHtmlTags;
const cleanPreview = cleanMailPreview;

/** 转发：打开写信并引用原文（MAIL-02） */
async function forwardMail() {
  const m = current.value;
  if (!m) return;
  await openCompose();
  templateId.value = undefined;
  compose.html = '';
  compose.subject = m.subject ? `转发：${m.subject}` : '转发邮件';
  const body = (m.textBody || stripTags(m.htmlBody) || '').trim();
  compose.text = `\n\n---------- 转发邮件 ----------\n发件人：${m.fromName || m.fromAddress || ''}\n时间：${
    m.sentTime ? fmtDateTime(m.sentTime) : ''
  }\n主题：${m.subject || ''}\n\n${body}`;
}

// ===== 附件（回复与写邮件共用） =====
const MAX_ATTACHMENT = 25 * 1024 * 1024;
/** 上传中的附件数量：用计数而不是布尔，两个附件任务重叠时不会提前变成“已完成” */
const uploadingCount = ref(0);
const uploading = computed(() => uploadingCount.value > 0);
async function pickFiles(target: ChannelMailApi.Attachment[]) {
  const input = document.createElement('input');
  input.type = 'file';
  input.multiple = true;
  input.onchange = async () => {
    const files = [...(input.files ?? [])];
    const tooBig = files.filter((f) => f.size > MAX_ATTACHMENT);
    if (tooBig.length > 0)
      message.warning(
        `单个附件不能超过 25MB：${tooBig.map((f) => f.name).join('、')}`,
      );
    uploadingCount.value++;
    try {
      for (const f of files.filter((x) => x.size <= MAX_ATTACHMENT))
        target.push(await uploadMailAttachment(f));
    } finally {
      uploadingCount.value--;
    }
  };
  input.click();
}
function removeFile(target: ChannelMailApi.Attachment[], id: number) {
  const i = target.findIndex((a) => a.id === id);
  if (i !== -1) target.splice(i, 1);
}

// ===== AI 起草、商务帮写与改稿自学习 =====
const { aiHealth } = useTenantAiStatus();
const MAIL_POLISH_OPTIONS: { desc: string; label: string; scene: AiPolishScene }[] = [
  { scene: 'polish', label: '🌐 中译地道商务邮件', desc: '将草稿润色为地道专业的海外买手商务邮件' },
  { scene: 'hold_price', label: '🛡️ 委婉护价给阶梯方案', desc: '守住底价并给出试单/阶梯报价折中方案' },
  { scene: 'chase_sample', label: '📦 寄样后催测款反馈', desc: '礼貌跟进样品签收与实测意见' },
  { scene: 'follow_quote', label: '💬 报价后破冰追单', desc: '不催促施压，确认条款并给排期切入点' },
];
const aiDraft = ref<ChannelAiApi.Draft>();
/** 当前卡片是否由本次手动点击「AI 起草」产生（手动草稿只在点击当次展示） */
const aiDraftManual = ref(false);
const aiLoading = ref(false);
const replyAiMenuOpen = ref(false);
const composeAiMenuOpen = ref(false);
const composeAiLoading = ref(false);
const usedDraftId = ref<number>();
const originalReplyAiDraft = ref('');
const mailLearnCandidate = ref<{
  customerQuestion: string;
  editedSent: string;
  originalDraft: string;
}>();
const mailLearningFaq = ref(false);

/**
 * 展示打开邮件/切回页面时取回的待处理草稿：只自动展示 AI 自动生成的草稿；
 * 手动点击「AI 起草」产生的 manual 草稿只在点击当次展示，旧的手动待处理草稿直接放弃清理，
 * 避免关闭 AI 接待后旧草稿仍反复弹卡片。
 */
function showPendingMailDraft(d?: ChannelAiApi.Draft | null) {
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
  if (d && d.id !== usedDraftId.value) {
    if (!aiDraftManual.value || aiDraft.value?.id !== d.id) {
      aiDraftManual.value = false;
      aiDraft.value = d;
    }
    return;
  }
  if (!aiDraftManual.value) aiDraft.value = undefined;
}

async function aiCompose() {
  if (!current.value) return;
  replyAiMenuOpen.value = false;
  aiLoading.value = true;
  try {
    const d = await draftMail(current.value.id);
    if (d.reason === 'handoff') {
      aiDraft.value = d;
      aiDraftManual.value = true;
      message.warning('AI 判断这封邮件需要人工处理');
      return;
    }
    replyText.value = d.content;
    usedDraftId.value = d.id;
    originalReplyAiDraft.value = (d.content || '').trim();
    aiDraftManual.value = false;
    aiDraft.value = undefined;
  } catch (e) {
    refreshTenantAiHealth(true);
    throw e;
  } finally {
    aiLoading.value = false;
  }
}

async function runReplyPolish(scene: AiPolishScene) {
  if (!current.value) return;
  replyAiMenuOpen.value = false;
  aiLoading.value = true;
  try {
    const res = await assistPolish({
      channel: 'mail',
      mailId: current.value.id,
      customerId: current.value.customerId,
      scene,
      text: replyText.value.trim(),
    });
    if (res?.content) {
      replyText.value = res.content;
      originalReplyAiDraft.value = res.content.trim();
      message.success(res.deep ? '已用深度思考模型生成商务回信' : '已生成地道外贸邮件');
    }
  } catch (e) {
    refreshTenantAiHealth(true);
    throw e;
  } finally {
    aiLoading.value = false;
  }
}

async function runComposePolish(scene: AiPolishScene) {
  composeAiMenuOpen.value = false;
  composeAiLoading.value = true;
  try {
    const rawDraft = compose.html || templateId.value
      ? compose.html.replaceAll(/<[^>]+>/g, ' ').trim()
      : compose.text.trim();
    const res = await assistPolish({
      channel: 'mail',
      scene,
      text: rawDraft || compose.subject.trim(),
    });
    if (res?.content) {
      if (compose.html || templateId.value) {
        compose.html = res.content
          .split(/\r?\n/)
          .map((line) => (line.trim() ? `<p>${line}</p>` : '<p><br/></p>'))
          .join('');
      } else {
        compose.text = res.content;
      }
      message.success('AI 已生成商务邮件正文');
    }
  } catch (e) {
    refreshTenantAiHealth(true);
    throw e;
  } finally {
    composeAiLoading.value = false;
  }
}

async function saveMailEditAsFaq() {
  const cand = mailLearnCandidate.value;
  if (!cand) return;
  mailLearningFaq.value = true;
  try {
    const saved = await assistLearnFaq({
      originalDraft: cand.originalDraft,
      editedSent: cand.editedSent,
      customerQuestion: cand.customerQuestion,
    });
    mailLearnCandidate.value = undefined;
    message.success(`已记住本次修改要点：「${saved.title}」`);
  } finally {
    mailLearningFaq.value = false;
  }
}

function useDraft() {
  if (!aiDraft.value) return;
  replyText.value = aiDraft.value.content;
  usedDraftId.value = aiDraft.value.id;
  originalReplyAiDraft.value = (aiDraft.value.content || '').trim();
  aiDraftManual.value = false;
  aiDraft.value = undefined;
}
async function discardDraft() {
  if (!aiDraft.value) return;
  await closeDraft(aiDraft.value.id, false);
  aiDraftManual.value = false;
  aiDraft.value = undefined;
}

// ===== 回复 =====
const replyText = ref('');
// ===== 输入框双语 / AI 草稿中文译文（设置 → 偏好 → 翻译设置；个人浏览器偏好） =====
const tPrefs = reactive(loadTranslatePrefs());
type ReplyTranslationMode = 'toChinese' | 'toCustomer';
const replyTranslation = ref('');
const replyTranslationMode = ref<ReplyTranslationMode>('toCustomer');
const replyTranslating = ref(false);
const mailDraftTranslation = ref('');
let replyTranslateTimer: ReturnType<typeof setTimeout> | undefined;
let replyTranslateSeq = 0;
let mailDraftTranslateSeq = 0;
const mailCustomerSample = computed(() => {
  const direct = String(current.value?.textBody || '').trim();
  if (direct) {
    return direct.slice(0, 600);
  }
  const inbound = [...thread.value]
    .reverse()
    .find(
      (t) =>
        t.direction === 1 && String(t.textBody || t.snippet || '').trim(),
    );
  return String(inbound?.textBody || inbound?.snippet || '')
    .trim()
    .slice(0, 600);
});
function onReplyInputChange() {
  clearTimeout(replyTranslateTimer);
  if (!tPrefs.input) {
    replyTranslateSeq++;
    replyTranslation.value = '';
    replyTranslating.value = false;
    return;
  }
  const v = replyText.value.trim();
  if (!v || !/\p{L}/u.test(v)) {
    replyTranslateSeq++;
    replyTranslation.value = '';
    replyTranslating.value = false;
    return;
  }
  const toCustomer = looksChinese(v);
  replyTranslationMode.value = toCustomer ? 'toCustomer' : 'toChinese';
  replyTranslation.value = '';
  replyTranslating.value = false;
  const seq = ++replyTranslateSeq;
  replyTranslateTimer = setTimeout(async () => {
    if (seq !== replyTranslateSeq || !tPrefs.input) return;
    replyTranslating.value = true;
    try {
      const [t] = await translateTexts(
        [v],
        toCustomer
          ? mailCustomerSample.value
            ? { sample: mailCustomerSample.value }
            : { target: 'English' }
          : {},
      );
      if (seq !== replyTranslateSeq || replyText.value.trim() !== v) return;
      const result = (t || '').trim();
      replyTranslation.value = result && result !== v ? result : '';
    } catch {
      if (seq === replyTranslateSeq && replyText.value.trim() === v) {
        replyTranslation.value = '';
      }
    } finally {
      if (seq === replyTranslateSeq) {
        replyTranslating.value = false;
      }
    }
  }, 700);
}
function useReplyTranslation() {
  if (!replyTranslation.value || replyTranslationMode.value !== 'toCustomer') {
    return;
  }
  replyText.value = replyTranslation.value;
  replyTranslation.value = '';
}
// 无论手打、AI 起草/润色、话术带入还是切换邮件恢复草稿，都自动刷新译文
watch(replyText, () => onReplyInputChange());

async function refreshMailDraftTranslation() {
  const seq = ++mailDraftTranslateSeq;
  const content = String(aiDraft.value?.content || '').trim();
  mailDraftTranslation.value = '';
  if (!tPrefs.input || !content || !needsChineseTranslation(content)) {
    return;
  }
  try {
    const [t] = await translateTexts([content]);
    if (seq !== mailDraftTranslateSeq) return;
    mailDraftTranslation.value =
      t && t.trim() !== content ? t.trim() : '';
  } catch {
    if (seq === mailDraftTranslateSeq) {
      mailDraftTranslation.value = '';
    }
  }
}
watch(
  () => aiDraft.value?.content,
  () => {
    void refreshMailDraftTranslation();
  },
);

/** 从设置页返回（KeepAlive）时立即同步翻译开关 */
function syncTranslatePrefs() {
  Object.assign(tPrefs, loadTranslatePrefs());
  if (tPrefs.input) {
    onReplyInputChange();
    void refreshMailDraftTranslation();
  } else {
    clearTimeout(replyTranslateTimer);
    replyTranslateSeq++;
    replyTranslation.value = '';
    replyTranslating.value = false;
    mailDraftTranslateSeq++;
    mailDraftTranslation.value = '';
  }
}
watch(
  () => replyText.value,
  (v) => {
    if (v.trim().toLowerCase() === '/ai') {
      replyText.value = '';
      replyAiMenuOpen.value = true;
    }
  },
);
const replySending = ref(false);
const replyFiles = ref<ChannelMailApi.Attachment[]>([]);
/** 每封邮件各自暂存未发送的回复（含该邮件已采用的 AI 草稿） */
// 共享仓库 + sessionStorage：嵌入会话页时切换邮箱/视图组件会重建，未发送回复不能丢
const replyDrafts = useSharedMailDraftStore<ChannelMailApi.Attachment>();
function resetReply() {
  replyText.value = '';
  replyFiles.value = [];
  usedDraftId.value = undefined;
}

/** 返回列表 / 归档 / 批量移除当前邮件前，先暂存未发送的回复，避免静默丢失 */
function leaveMail() {
  if (current.value && hasReplyContent()) {
    stashReply(current.value.id);
  }
  current.value = undefined;
}

/** 有没有还没发出去的回复内容 */
function hasReplyContent() {
  return !!replyText.value.trim() || replyFiles.value.length > 0;
}

/** 把当前回复框的内容存到这封邮件名下 */
function stashReply(mailId?: number) {
  if (!mailId) return;
  replyDrafts.stash(mailId, {
    text: replyText.value,
    files: replyFiles.value,
    usedDraftId: usedDraftId.value,
  });
}

/** 重新打开这封邮件时把之前写的回复放回来（AI 草稿归属也跟着这封邮件走） */
function restoreReply(mailId: number) {
  const d = replyDrafts.take(mailId);
  replyText.value = d.text;
  replyFiles.value = [...d.files];
  usedDraftId.value = d.usedDraftId;
}

/** 真正会丢内容的场景（离开页面、刷新、关标签）才打断用户 */
function confirmLeave() {
  return new Promise<boolean>((resolve) => {
    Modal.confirm({
      title: '这封邮件的回复还没发送',
      content: '离开后未发送的内容会丢失，确定要离开吗？',
      okText: '放弃回复',
      okButtonProps: { danger: true },
      cancelText: '继续编辑',
      onOk: () => resolve(true),
      onCancel: () => resolve(false),
    });
  });
}

function onBeforeUnload(e: BeforeUnloadEvent) {
  if (!hasReplyContent()) return;
  e.preventDefault();
  // 兼容旧浏览器
  e.returnValue = '';
}

let stopMailRealtime: (() => void) | undefined;
let mailRealtimeTimer: ReturnType<typeof setTimeout> | undefined;
onMounted(() => {
  window.addEventListener('beforeunload', onBeforeUnload);
  stopMailRealtime = onChannelRealtime((e) => {
    if (e.channel !== 'mail') return;
    if (mailRealtimeTimer) return;
    mailRealtimeTimer = setTimeout(() => {
      mailRealtimeTimer = undefined;
      void loadList();
    }, 400);
  });
});
onUnmounted(() => {
  // 嵌入「会话」页时切换邮箱/视图会重建组件，先暂存未发送的回复
  if (current.value && hasReplyContent()) stashReply(current.value.id);
  window.removeEventListener('beforeunload', onBeforeUnload);
  if (mailRealtimeTimer) {
    clearTimeout(mailRealtimeTimer);
    mailRealtimeTimer = undefined;
  }
  stopMailRealtime?.();
});

// 只在独立路由下注册：嵌入「会话」页时本组件不是路由组件，注册了也收不到离开事件
if (!props.embedded) {
  onBeforeRouteLeave(async () => {
    if (!hasReplyContent() || !current.value) return true;
    stashReply(current.value.id);
    return await confirmLeave();
  });
}
function quote(m: ChannelMailApi.Message) {
  const body = (m.textBody || '')
    .split('\n')
    .map((l) => `> ${l}`)
    .join('\n');
  return `\n\nOn ${m.sentTime}, ${m.fromName || m.fromAddress} wrote:\n${body}`;
}
async function reply() {
  const m = current.value;
  if (!m || !replyText.value.trim()) return;
  if (uploading.value) {
    message.warning('附件还在上传，请等上传完成再发送');
    return;
  }
  const sentBody = replyText.value.trim();
  const baseDraft = originalReplyAiDraft.value;
  replySending.value = true;
  try {
    const subject = /^re:/i.test(m.subject || '')
      ? m.subject
      : `Re: ${m.subject || ''}`;
    await sendMail({
      accountId: m.accountId,
      to: [m.fromAddress!],
      subject,
      text: replyText.value + quote(m),
      replyToId: m.id,
      attachmentIds: replyFiles.value.map((a) => a.id),
    });
    // 只关闭这封邮件对应的草稿（usedDraftId 随邮件恢复，不会误标别人）
    if (usedDraftId.value) await closeDraft(usedDraftId.value, true);
    if (
      baseDraft &&
      sentBody !== baseDraft &&
      Math.abs(sentBody.length - baseDraft.length) >= 4 &&
      aiHealth.value.configured
    ) {
      mailLearnCandidate.value = {
        originalDraft: baseDraft,
        editedSent: sentBody,
        customerQuestion: m.subject || m.snippet || '',
      };
    }
    originalReplyAiDraft.value = '';
    replyDrafts.clear(m.id);
    resetReply();
    message.success('已发送');
    await Promise.all([open(m), loadList(), loadAccounts()]);
  } finally {
    replySending.value = false;
  }
}

// ===== 写邮件 =====
const composeOpen = ref(false);
const compose = reactive({
  accountId: undefined as number | undefined,
  to: '',
  cc: '',
  subject: '',
  text: '',
  html: '',
});
const composeFiles = ref<ChannelMailApi.Attachment[]>([]);
/** 写邮件是否有未发送内容（AUD-07：关闭前要确认 + 暂存，不能静默丢） */
function composeHasContent(): boolean {
  return Boolean(
    compose.to.trim() ||
      compose.cc.trim() ||
      compose.subject.trim() ||
      compose.text.trim() ||
      compose.html.trim() ||
      composeFiles.value.length,
  );
}

/** 邮件模板（设置 → 邮件模板）；套用后正文改为富文本 */
const templates = ref<MailTemplateApi.Template[]>([]);
const templateId = ref<number>();
async function openCompose() {
  Object.assign(compose, {
    accountId: accountId.value ?? accounts.value[0]?.id,
    to: '',
    cc: '',
    subject: '',
    text: '',
    html: '',
  });
  composeFiles.value = [];
  templateId.value = undefined;
  // 上次没写完的草稿自动恢复（避免切走/刷新后内容丢失）
  const draft = loadComposeDraft();
  if (draft) {
    Object.assign(compose, {
      accountId: draft.accountId ?? compose.accountId,
      to: draft.to || '',
      cc: draft.cc || '',
      subject: draft.subject || '',
      text: draft.text || '',
      html: draft.html || '',
    });
    templateId.value = draft.templateId;
    message.info('已恢复上次未发送的邮件草稿');
  }
  composeOpen.value = true;
  templates.value = await getMailTemplates({ enabled: true }).catch(() => {
    message.warning('邮件模板加载失败，可直接手写正文发送');
    return [];
  });
  if (!draft) {
    const def = templates.value.find(
      (t) => t.defaulted && t.category === 'promo',
    );
    if (def) applyTemplate(def.id!);
  }
}
function applyTemplate(id?: number) {
  const t = templates.value.find((x) => x.id === id);
  templateId.value = t?.id;
  if (!t) {
    compose.html = '';
    return;
  }
  compose.subject = t.subject;
  compose.html = t.html;
}
const split = (s: string) =>
  s
    .split(/[,;\s]+/)
    .map((x) => x.trim())
    .filter(Boolean);
const composeSending = ref(false);
watch(composeOpen, (open) => {
  if (!open) {
    saveComposeDraft({ ...compose, templateId: templateId.value });
  }
});
onUnmounted(() => {
  if (composeOpen.value) {
    saveComposeDraft({ ...compose, templateId: templateId.value });
  }
});
const EMAIL_RE = /^[^\s@]+@[^\s@]+\.[^\s@]+$/;
async function sendCompose() {
  if (composeSending.value) return;
  if (!compose.accountId || !compose.to.trim()) {
    message.warning('请选择发件邮箱并填写收件人');
    return;
  }
  const bad = split(compose.to).concat(split(compose.cc)).find((addr) => !EMAIL_RE.test(addr));
  if (bad) {
    message.warning('邮箱格式不正确：' + bad);
    return;
  }
  if (uploading.value) {
    message.warning('附件还在上传，请等上传完成再发送');
    return;
  }
  composeSending.value = true;
  try {
    await sendMail({
    accountId: compose.accountId,
    to: split(compose.to),
    cc: split(compose.cc),
    subject: compose.subject,
    text: compose.html ? '' : compose.text,
    html: compose.html || undefined,
    attachmentIds: composeFiles.value.map((a) => a.id),
  });
    message.success('已发送');
    // 发送成功后清空草稿与表单，避免下次再弹旧草稿
    Object.assign(compose, {
      to: '',
      cc: '',
      subject: '',
      text: '',
      html: '',
    });
    templateId.value = undefined;
    clearComposeDraft();
    composeOpen.value = false;
    if (view.value === 'sent') await loadList();
  } finally {
    composeSending.value = false;
  }
}

/** 关闭写邮件：有内容先确认并暂存，避免静默丢草稿（AUD-07） */
function requestCloseCompose() {
  if (composeSending.value || uploading.value) {
    message.warning('正在发送 / 上传附件，请稍候');
    return;
  }
  if (!composeHasContent()) {
    composeOpen.value = false;
    return;
  }
  Modal.confirm({
    title: '关闭写邮件？',
    content: '当前内容会先暂存，下次打开「写邮件」可以继续编辑；不会自动发送。',
    okText: '关闭并暂存',
    cancelText: '继续编辑',
    onOk: () => {
      // mail-drafts 的 watch(composeOpen) 会在关闭时自动 saveComposeDraft
      composeOpen.value = false;
      message.success('草稿已暂存，下次写邮件可继续编辑');
    },
  });
}

const iframeDoc = (html: string) =>
  `<!doctype html><html><head><meta charset="utf-8"><base target="_blank"><style>
    html,body{margin:0;padding:0}
    body{font:14px/1.65 -apple-system,BlinkMacSystemFont,'PingFang SC',Segoe UI,Arial,sans-serif;color:#1d1d1f;word-break:break-word}
    img{max-width:100%!important;height:auto!important;border-radius:8px}
    table{max-width:100%!important}
    a{color:#007aff}
    @media (max-width:520px){
      /* 窄屏下邮件里的宽表格不要被压缩成逐字换行，改为内部横向滚动（MAIL-03） */
      body{overflow-x:auto}
      table{min-width:480px}
      img{max-width:100%!important}
    }
  </style></head><body>${html}</body></html>`;

const mailFrame = ref<HTMLIFrameElement>();

/** 邮件正文高度自适应：长邮件不再挤在固定高度的小框里内滚动 */
function fitMailFrame() {
  const el = mailFrame.value;
  const doc = el?.contentDocument;
  if (!el || !doc) return;
  const height = Math.max(
    doc.documentElement?.scrollHeight ?? 0,
    doc.body?.scrollHeight ?? 0,
  );
  if (height > 0) el.style.height = `${Math.min(Math.max(height, 240), 20_000)}px`;
}

function onMailFrameLoad() {
  fitMailFrame();
  const doc = mailFrame.value?.contentDocument;
  doc?.querySelectorAll('img').forEach((img) => {
    if (!img.complete) {
      img.addEventListener('load', fitMailFrame, { once: true });
    }
  });
  window.setTimeout(fitMailFrame, 300);
}

const MAIL_AVATAR_GRADIENTS = [
  'linear-gradient(180deg, #7472E8 0%, #5856D6 100%)',
  'linear-gradient(180deg, #3395FF 0%, #007AFF 100%)',
  'linear-gradient(180deg, #FFAB2E 0%, #FF9500 100%)',
  'linear-gradient(180deg, #4CD964 0%, #28CD41 100%)',
  'linear-gradient(180deg, #C678F0 0%, #AF52DE 100%)',
  'linear-gradient(180deg, #2AD4CB 0%, #00B5AD 100%)',
  'linear-gradient(180deg, #FF6259 0%, #FF3B30 100%)',
];
function mailSenderLabel(m: ChannelMailApi.Message) {
  return m.direction === 2
    ? m.toAddresses || '收件人'
    : m.fromName || m.fromAddress || '发件人';
}
function mailInitial(m: ChannelMailApi.Message) {
  const s = mailSenderLabel(m).trim().replace(/^[<"'\s]+/, '');
  return (s.slice(0, 1) || 'M').toUpperCase();
}
function mailAvatarBg(m: ChannelMailApi.Message) {
  const seed = mailSenderLabel(m);
  let h = 0;
  for (let i = 0; i < seed.length; i++) h = (h * 31 + seed.charCodeAt(i)) >>> 0;
  return MAIL_AVATAR_GRADIENTS[h % MAIL_AVATAR_GRADIENTS.length];
}

/** 冷启动首屏：账号与列表并行加载，15 秒没完成就让用户重试（而不是一直转圈） */
const initTimedOut = ref(false);
const initError = ref('');
let initTimer: ReturnType<typeof setTimeout> | undefined;

async function initMailPage() {
  initTimedOut.value = false;
  initError.value = '';
  if (initTimer) clearTimeout(initTimer);
  initTimer = setTimeout(() => {
    if (accountsLoading.value || listLoading.value) {
      initTimedOut.value = true;
    }
  }, 15_000);
  try {
    await Promise.all([loadAccounts(), loadList()]);
  } catch (error: any) {
    // 网络 / 后端异常：给明确的失败提示和重试，不能显示成「还没有绑定邮箱」
    initError.value = error?.message || '邮箱加载失败，请检查网络后重试';
  } finally {
    if (initTimer) {
      clearTimeout(initTimer);
      initTimer = undefined;
    }
    if (!accountsLoading.value && !listLoading.value) {
      initTimedOut.value = false;
    }
  }
}

onActivated(() => {
  // 路由缓存（KeepAlive）下切回邮件页：静默刷新账号、列表与当前邮件 AI 草稿状态（确保关闭 AI 接待后立即同步隐藏）
  if (!mountedOnce) return;
  syncTranslatePrefs();
  void loadAccounts();
  if (!listLoading.value) void loadList();
  if (current.value?.id && current.value.direction === 1) {
    const cid = current.value.id;
    void getPendingDraft('mail', cid, { showErrorMessage: false })
      .then((d) => {
        if (current.value?.id === cid) {
          // 与 open() 保持一致：输入框里已有内容（含已经采用过的 AI 草稿）时不再重新弹卡片
          if (replyText.value.trim()) {
            aiDraftManual.value = false;
            aiDraft.value = undefined;
          } else {
            showPendingMailDraft(d);
          }
        }
      })
      .catch(() => {});
  }
});

onMounted(async () => {
  await initMailPage();
  mountedOnce = true;
  // 支持从 CRM 追单话术一键带入写新邮件
  try {
    const rawPrefill = sessionStorage.getItem('cgch_ai_mail_prefill');
    if (rawPrefill) {
      sessionStorage.removeItem('cgch_ai_mail_prefill');
      const pf = JSON.parse(rawPrefill);
      if (pf?.to || pf?.body) {
        await openCompose();
        compose.to = pf.to || '';
        if (pf.subject) compose.subject = pf.subject;
        templateId.value = undefined;
        compose.html = '';
        compose.text = pf.body || '';
        return;
      }
    }
  } catch {
    // ignore
  }
  // 从工作报告等页面跳转过来时，直接打开指定邮件：/channel-msg/mail?id=123
  const id = props.openId || Number(route.query.id);
  // 链接里的邮件已删除 / 无权限时静默失败：留在列表页即可，不要整页报错
  if (id) await open({ id } as ChannelMailApi.Message).catch(() => {});
});
</script>

<template>
  <Page auto-content-height :class="{ 'mail-design': embedded }">
    <!-- 账号列表未加载完之前不能判定“没有绑定邮箱”，否则已绑定邮箱的账号会先闪一下空态 -->
    <div
      v-if="initTimedOut"
      class="flex h-full flex-col items-center justify-center gap-3 rounded bg-white"
      role="alert"
    >
      <Empty description="邮箱加载超时，可能是网络较慢或后端繁忙">
        <div class="flex flex-col items-center gap-2">
          <Button type="primary" shape="round" @click="initMailPage">
            重新加载
          </Button>
          <span class="text-xs text-[#86868B]">
            也可以稍后刷新页面；已收到的邮件不会丢失
          </span>
        </div>
      </Empty>
    </div>
    <div
      v-else-if="initError"
      class="flex h-full flex-col items-center justify-center gap-3 rounded bg-white"
      role="alert"
    >
      <Empty :description="`邮箱加载失败：${initError}`">
        <Button type="primary" shape="round" @click="initMailPage">
          重新加载
        </Button>
      </Empty>
    </div>
    <div
      v-else-if="accountsLoading || (listLoading && !accounts.length)"
      class="mail-boot-loading rounded bg-white p-5"
      aria-busy="true"
      aria-live="polite"
    >
      <div class="mb-2 text-[12.5px] text-[#86868B]">
        {{ accountsLoading ? '正在连接邮箱…' : '正在加载邮件列表…' }}
      </div>
      <ApSkeleton variant="list" :rows="8" />
    </div>
    <div
      v-else-if="accounts.length === 0"
      class="flex h-full items-center justify-center rounded bg-white"
    >
      <Empty description="还没有绑定邮箱">
        <Button type="primary" @click="router.push('/v3/channel')"
          >去绑定邮箱</Button
        >
      </Empty>
    </div>

    <div
      v-else
      class="mail-panes flex h-full gap-3"
      :class="{ 'mail-has-current': !!current }"
    >
      <!-- 左：邮箱与文件夹 -->
      <div
        v-if="!embedded"
        class="mail-folders flex w-52 shrink-0 flex-col gap-3 rounded bg-white p-3"
      >
        <Button type="primary" block @click="openCompose()">写邮件</Button>
        <Select
          v-if="!embedded"
          v-model:value="accountId"
          :options="accountOptions"
        />
        <div class="flex flex-col">
          <div
            v-for="v in VIEWS"
            :key="v.key"
            class="flex cursor-pointer items-center justify-between rounded px-3 py-2"
            :class="
              view === v.key
                ? 'bg-blue-50 font-medium text-blue-600'
                : 'hover:bg-gray-50'
            "
            @click="view = v.key"
          >
            <span>{{ v.label }}</span>
            <Badge
              v-if="v.key === 'unreplied' && unrepliedTotal"
              :count="unrepliedTotal"
            />
          </div>
        </div>
        <Button block :loading="syncing" @click="syncAll">立即收信</Button>
      </div>

      <!-- 中：邮件列表 -->
      <div class="mail-list flex w-80 shrink-0 flex-col bg-[#F6F6F9]">
        <div
          class="flex flex-col gap-2.5 border-0 border-b border-solid border-black/[0.05] px-3.5 pt-3.5 pb-2.5"
        >
          <div v-if="embedded" class="flex items-center justify-between gap-2">
            <h2 class="m-0 text-[19px] font-bold tracking-tight text-[#1D1D1F]">
              邮件
            </h2>
            <div class="flex items-center gap-1.5">
              <Tooltip title="同步收取新邮件">
                <button
                  type="button"
                  class="mail-head-btn mail-head-btn--ghost"
                  :disabled="syncing"
                  aria-label="收信"
                  @click="syncAll"
                >
                  <IconifyIcon
                    icon="lucide:refresh-cw"
                    class="size-3.5"
                    :class="{ 'animate-spin': syncing }"
                  />
                </button>
              </Tooltip>
              <Tooltip title="写新邮件">
                <button
                  type="button"
                  class="mail-head-btn mail-head-btn--primary"
                  aria-label="写邮件"
                  @click="openCompose()"
                >
                  <IconifyIcon icon="lucide:square-pen" class="size-3.5" />
                  <span>写邮件</span>
                </button>
              </Tooltip>
            </div>
          </div>

          <!-- iOS 无边框圆角搜索栏 -->
          <div class="mail-search-box">
            <IconifyIcon icon="lucide:search" class="mail-search-box__icon" />
            <input
              v-model="keyword"
              type="search"
              class="mail-search-box__input"
              placeholder="搜索主题、发件人"
              aria-label="搜索邮件"
              @keydown.enter="
                pageNo = 1;
                loadList();
              "
              @search="
                pageNo = 1;
                loadList();
              "
            />
            <button
              v-if="keyword"
              type="button"
              class="mail-search-box__clear"
              aria-label="清空搜索"
              @click="
                keyword = '';
                pageNo = 1;
                loadList();
              "
            >
              <IconifyIcon icon="lucide:x" class="size-3" />
            </button>
          </div>

          <slot name="list-controls"></slot>

          <!-- 嵌入式文件夹切换条（替代突兀的下拉框） -->
          <div
            v-if="embedded"
            class="mail-folder-pills"
            role="tablist"
            aria-label="邮件文件夹"
          >
            <button
              v-for="v in VIEWS"
              :key="v.key"
              type="button"
              role="tab"
              :aria-selected="view === v.key"
              class="mail-folder-pill"
              :class="{ on: view === v.key }"
              @click="view = v.key"
            >
              <span>{{ v.label }}</span>
              <span
                v-if="v.key === 'unreplied' && unrepliedTotal"
                class="mail-folder-pill__count"
                >{{ unrepliedTotal }}</span
              >
            </button>
          </div>

          <div class="mail-filter-row" role="group" aria-label="邮件筛选">
            <button
              type="button"
              class="mail-filter-chip"
              :class="{ on: !onlyCustomer }"
              @click="setOnlyCustomer(false)"
            >
              全部邮件
            </button>
            <button
              type="button"
              class="mail-filter-chip"
              :class="{ on: onlyCustomer }"
              title="只看真实客户的来信，隐藏 LinkedIn / SHEIN / Walmart 等营销与平台通知"
              @click="setOnlyCustomer(true)"
            >
              只看客户邮件
            </button>
            <button
              v-if="list.length"
              type="button"
              class="mail-filter-chip"
              @click="selectAllVisible"
            >
              {{ selectedIds.length ? `已选 ${selectedIds.length} 封` : '批量选择' }}
            </button>
          </div>
        </div>

        <div class="flex-1 overflow-auto py-1.5">
          <div
            v-if="view === 'unreplied' && !onlyCustomer && total > 0"
            class="mail-filter-hint"
            role="status"
          >
            未回复里混有大量营销 / 通知邮件，可切到「只看客户邮件」快速筛出真实客户
            <button type="button" class="mail-filter-hint__btn" @click="setOnlyCustomer(true)">
              只看客户邮件
            </button>
          </div>
          <div v-if="selectedIds.length" class="mail-batch-bar" role="status">
            <span class="mail-batch-bar__count">已选 {{ selectedIds.length }} 封</span>
            <template v-if="view === 'trash'">
              <button type="button" class="mail-batch-btn" :disabled="batchBusy" @click="batchAction('restore')">恢复到收件箱</button>
            </template>
            <template v-else>
              <button type="button" class="mail-batch-btn" :disabled="batchBusy" @click="batchAction('read')">标记已读</button>
              <button type="button" class="mail-batch-btn" :disabled="batchBusy" @click="batchAction('unread')">标记未读</button>
              <button type="button" class="mail-batch-btn" :disabled="batchBusy" @click="batchAction('archive')">归档</button>
              <button type="button" class="mail-batch-btn is-danger" :disabled="batchBusy" @click="batchAction('trash')">删除</button>
            </template>
            <button type="button" class="mail-batch-btn ml-auto" @click="selectedIds = []">取消选择</button>
          </div>
          <Spin :spinning="listLoading">
            <div
              v-if="list.length === 0"
              class="flex flex-col items-center justify-center gap-2 px-6 py-14 text-center"
            >
              <div
                class="grid size-11 place-items-center rounded-2xl bg-black/[0.04] text-[#8E8E93]"
              >
                <IconifyIcon icon="lucide:mail" class="size-5" />
              </div>
              <div class="text-[13px] text-[#86868B]">
                {{
                  listLoading
                    ? '正在加载邮件…'
                    : listError
                      ? mailListErrorText(listError)
                      : keyword.trim()
                        ? `没有找到与“${keyword.trim()}”匹配的邮件`
                        : '这个文件夹里还没有邮件'
                }}
              </div>
              <button
                v-if="!listLoading && listError"
                type="button"
                class="cursor-pointer border-0 bg-transparent text-[12.5px] font-medium text-[#0071E3] underline"
                @click="loadList"
              >
                重试
              </button>
            </div>
            <div
              v-for="item in list"
              :key="item.id"
              class="mail-row flex cursor-pointer items-start gap-2.5"
              :class="{ 'is-selected': current?.id === item.id }"
              role="button"
              tabindex="0"
              @click="open(item)"
              @keydown.enter.prevent="open(item)"
              @keydown.space.prevent="open(item)"
            >
              <input
                type="checkbox"
                class="mail-row-check"
                :checked="selectedIds.includes(item.id)"
                :aria-label="`选择邮件：${item.subject || '无主题'}`"
                @click.stop
                @change="toggleSelect(item.id)"
              />
              <span
                class="mail-avatar"
                :style="{ background: mailAvatarBg(item) }"
                aria-hidden="true"
                >{{ mailInitial(item) }}</span
              >
              <div class="w-full min-w-0 flex-1">
                <div class="flex items-center justify-between gap-2">
                  <span
                    class="flex min-w-0 items-center gap-1.5 truncate text-[13.5px] text-[#1D1D1F]"
                    :class="item.readStatus ? 'font-medium' : 'font-bold'"
                  >
                    <span
                      v-if="!item.readStatus"
                      class="size-2 shrink-0 rounded-full bg-[#007AFF]"
                    ></span>
                    <span class="truncate">{{
                      item.direction === 2
                        ? `发给 ${item.toAddresses}`
                        : item.fromName || item.fromAddress
                    }}</span>
                  </span>
                  <span class="shrink-0 text-[11px] tabular-nums text-[#8E8E93]">{{
                    fmtDateTime(item.sentTime, 'MM-DD HH:mm')
                  }}</span>
                </div>
                <div
                  class="mt-0.5 truncate text-[13px]"
                  :class="
                    item.readStatus
                      ? 'text-[#3A3A3C]'
                      : 'font-semibold text-[#1D1D1F]'
                  "
                >
                  {{ item.subject || '（无主题）' }}
                </div>
                <div class="mt-0.5 truncate text-[12px] text-[#86868B]">
                  {{ cleanPreview(item.snippet) }}
                </div>
                <div
                  v-if="
                    item.customerName ||
                    item.clueName ||
                    (item.direction === 1 && item.replied) ||
                    item.hasAttachments ||
                    item.aiGenerated
                  "
                  class="mt-1.5 flex flex-wrap items-center gap-1"
                >
                  <span
                    v-if="item.customerName"
                    class="rounded-full bg-[#E8F2FF] px-2 py-0.5 text-[10.5px] font-medium text-[#007AFF]"
                    >{{ item.customerName }}</span
                  >
                  <span
                    v-else-if="item.clueName"
                    class="rounded-full bg-[#E6FAF8] px-2 py-0.5 text-[10.5px] font-medium text-[#00827C]"
                    >线索 · {{ item.clueName }}</span
                  >
                  <span
                    v-if="item.direction === 1 && item.replied"
                    class="rounded-full bg-[#EAF9EE] px-2 py-0.5 text-[10.5px] font-medium text-[#248A3D]"
                    >已回复</span
                  >
                  <span
                    v-if="item.hasAttachments"
                    class="inline-flex items-center gap-0.5 rounded-full bg-black/[0.05] px-2 py-0.5 text-[10.5px] text-[#6E6E73]"
                  >
                    <IconifyIcon icon="lucide:paperclip" class="size-2.5" />附件
                  </span>
                  <span
                    v-if="item.aiGenerated"
                    class="rounded-full bg-[#F3EEFF] px-2 py-0.5 text-[10.5px] font-medium text-[#7C3AED]"
                    >AI 回复</span
                  >
                </div>
              </div>
            </div>
          </Spin>
        </div>
        <div
          v-if="total > pageSize"
          class="flex justify-center border-0 border-t border-solid border-black/[0.05] py-2"
        >
          <Pagination
            v-model:current="pageNo"
            :page-size="pageSize"
            :total="total"
            size="small"
            simple
            @change="loadList"
          />
        </div>
      </div>

      <!-- 右：正文与回复 -->
      <div class="mail-reader flex min-w-0 flex-1 flex-col bg-white">
        <div class="px-5 pt-2 empty:hidden">
          <AiHealthBanner />
          <div
            v-if="mailLearnCandidate"
            class="mb-2 flex flex-wrap items-center justify-between gap-2 rounded-xl border border-solid border-[#8B5CF6]/25 bg-[#FAF8FF] px-3 py-1.5 text-[12px] text-[#5B21B6]"
          >
            <span class="min-w-0 truncate">
              💡 要让 AI 记住刚才修改的邮件回复口径并加入问答库吗？
            </span>
            <div class="flex shrink-0 items-center gap-2">
              <button
                type="button"
                class="cursor-pointer rounded-full border-0 bg-[#7C3AED] px-2.5 py-0.5 text-[11.5px] font-medium text-white hover:bg-[#6D28D9]"
                :disabled="mailLearningFaq"
                @click="saveMailEditAsFaq"
              >
                {{ mailLearningFaq ? '提炼中…' : '一键记住' }}
              </button>
              <button
                type="button"
                class="cursor-pointer border-0 bg-transparent p-0 text-[11.5px] text-[#86868B] hover:text-[#1D1D1F]"
                @click="mailLearnCandidate = undefined"
              >
                忽略
              </button>
            </div>
          </div>
        </div>
        <Spin :spinning="detailLoading" class="h-full">
          <div
            v-if="!current"
            class="flex h-full flex-col items-center justify-center gap-3 bg-[#F5F5F8] p-10 text-center"
          >
            <div class="mail-empty-glyph">
              <IconifyIcon icon="lucide:mail-open" class="size-7" />
            </div>
            <div class="text-[16px] font-semibold text-[#1D1D1F]">
              选择一封邮件阅读
            </div>
            <div class="max-w-xs text-[13px] leading-relaxed text-[#86868B]">
              支持客户档案自动识别、历史往来聚合与 AI 智能起草外贸回信。
            </div>
          </div>
          <div v-else class="flex h-full flex-col bg-[#F5F5F8]">
            <div
              class="border-0 border-b border-solid border-black/[0.06] bg-white px-6 py-4"
            >
              <Button
                class="mail-mobile-back mb-2"
                type="text"
                @click="leaveMail()"
                >‹ 返回邮件列表</Button
              >
              <div class="mail-detail-head flex items-start justify-between gap-3">
                <h3 class="m-0 text-[18px] font-bold leading-snug tracking-tight text-[#1D1D1F]">
                  {{ current.subject || '（无主题）' }}
                </h3>
                <div class="mail-detail-actions flex shrink-0 items-center gap-1.5">
                  <button
                    type="button"
                    class="mail-trash-btn"
                    title="转发这封邮件"
                    @click="forwardMail"
                  >
                    <IconifyIcon icon="lucide:forward" class="size-3.5" />
                    <span>转发</span>
                  </button>
                  <button
                    v-if="current.folder === 'TRASH'"
                    type="button"
                    class="mail-trash-btn"
                    title="恢复到收件箱"
                    @click="restoreCurrent"
                  >
                    <IconifyIcon icon="lucide:rotate-ccw" class="size-3.5" />
                    <span>恢复</span>
                  </button>
                  <button
                    v-else-if="current.folder !== 'ARCHIVE'"
                    type="button"
                    class="mail-trash-btn"
                    title="归档（收件箱里不再出现）"
                    @click="archiveCurrent"
                  >
                    <IconifyIcon icon="lucide:archive" class="size-3.5" />
                    <span>归档</span>
                  </button>
                  <button
                    type="button"
                    class="mail-trash-btn"
                    title="标记为未读"
                    @click="markCurrentUnread"
                  >
                    <IconifyIcon icon="lucide:mail" class="size-3.5" />
                    <span>标记未读</span>
                  </button>
                </div>
                <Popconfirm
                  v-if="current.folder !== 'TRASH'"
                  title="移到已删除？"
                  @confirm="trash"
                >
                  <button
                    type="button"
                    class="mail-trash-btn"
                    title="移到已删除"
                  >
                    <IconifyIcon icon="lucide:trash-2" class="size-3.5" />
                    <span>删除</span>
                  </button>
                </Popconfirm>
              </div>
              <div class="mt-3 flex items-center gap-3">
                <span
                  class="mail-avatar mail-avatar--lg"
                  :style="{ background: mailAvatarBg(current) }"
                  aria-hidden="true"
                  >{{ mailInitial(current) }}</span
                >
                <div class="min-w-0 flex-1">
                  <div class="truncate text-[13.5px] font-medium text-[#1D1D1F]">
                    {{ current.fromName || current.fromAddress }}
                    <span class="font-normal text-[#86868B]"
                      >&lt;{{ current.fromAddress }}&gt;</span
                    >
                  </div>
                  <div class="mt-0.5 flex flex-wrap items-center gap-x-2 gap-y-1 text-[12px] text-[#86868B]">
                    <span>收件人：{{ current.toAddresses }}</span>
                    <span v-if="current.ccAddresses"
                      >· 抄送：{{ current.ccAddresses }}</span
                    >
                    <span>· {{ fmtDateTime(current.sentTime) }}</span>
                    <button
                      v-if="current.customerName"
                      type="button"
                      class="mail-crm-chip"
                      @click="
                        router.push({
                          path: '/v3/crm',
                          query: { customerId: String(current.customerId) },
                        })
                      "
                    >
                      客户 · {{ current.customerName }}
                    </button>
                    <button
                      v-else-if="current.clueName"
                      type="button"
                      class="mail-crm-chip"
                      @click="
                        router.push({ path: '/v3/crm', query: { triage: '1' } })
                      "
                    >
                      待甄别 · {{ current.clueName }}
                    </button>
                  </div>
                </div>
              </div>
            </div>

            <div class="flex-1 overflow-auto px-6 py-5">
              <div class="rounded-2xl bg-white p-5 shadow-[0_1px_4px_rgba(0,0,0,0.04),0_0_0_0.5px_rgba(0,0,0,0.05)]">
                <div v-if="current.htmlBody" class="mail-html-body">
                  <iframe
                    ref="mailFrame"
                    :srcdoc="iframeDoc(current.htmlBody)"
                    :title="`邮件正文：${current.subject || '无标题'}`"
                    sandbox="allow-popups allow-popups-to-escape-sandbox"
                    class="w-full border-0"
                    style="height: 420px"
                    @load="onMailFrameLoad"
                  ></iframe>
                </div>
                <pre
                  v-else
                  class="m-0 whitespace-pre-wrap font-sans text-[14px] leading-relaxed text-[#1D1D1F]"
                  >{{ current.textBody }}</pre
                >

                <div
                  v-if="current.attachments?.length"
                  class="mt-4 flex flex-wrap gap-2 border-0 border-t border-solid border-black/[0.06] pt-3.5"
                >
                  <a
                    v-for="a in current.attachments"
                    :key="a.id"
                    :href="a.fileUrl"
                    target="_blank"
                    rel="noopener"
                    class="inline-flex items-center gap-2 rounded-xl bg-[#F5F5F7] px-3 py-2 text-[13px] font-medium text-[#1D1D1F] transition-colors hover:bg-[#EBEBF0]"
                  >
                    <IconifyIcon icon="lucide:paperclip" class="size-3.5 text-[#007AFF]" />
                    <span>{{ a.fileName }}</span>
                    <span class="text-xs font-normal text-[#86868B]">{{
                      formatSize(a.fileSize)
                    }}</span>
                  </a>
                </div>
              </div>

              <div v-if="thread.length > 1" class="mt-5">
                <div class="mb-2.5 px-1 text-[12px] font-semibold text-[#86868B]">
                  往来记录（{{ thread.length }} 封）
                </div>
                <div class="flex flex-col gap-2">
                  <div
                    v-for="t in thread"
                    :key="t.id"
                    class="rounded-xl bg-white px-4 py-3 text-sm shadow-[0_1px_2px_rgba(0,0,0,0.03),0_0_0_0.5px_rgba(0,0,0,0.05)]"
                  >
                    <div class="flex items-center justify-between text-xs text-[#86868B]">
                      <span
                        class="font-semibold"
                        :class="t.direction === 2 ? 'text-[#007AFF]' : 'text-[#1D1D1F]'"
                      >
                        {{
                          t.direction === 2 ? '我方回复' : t.fromName || t.fromAddress
                        }}
                      </span>
                      <span class="tabular-nums">{{ fmtDateTime(t.sentTime) }}</span>
                    </div>
                    <div class="mt-1 truncate text-[13px] text-[#424245]">
                      {{ decodeHtmlEntities(t.snippet) }}
                    </div>
                  </div>
                </div>
              </div>
            </div>

            <div
              v-if="current.direction === 1 && current.folder !== 'TRASH'"
              class="px-5 pb-4 pt-1"
            >
              <!-- AI 草稿悬浮紫边白卡（与 IM 保持完全一致的视觉语言） -->
              <div v-if="aiDraft" class="mail-ai-draft mb-2.5 p-3.5 text-sm">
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
                  <span v-if="aiDraft.reasonDetail" class="font-normal text-[#86868B]"
                    >（{{ aiDraft.reasonDetail }}）</span
                  >
                </div>
                <div
                  v-if="aiDraft.content"
                  class="line-clamp-3 whitespace-pre-wrap text-[13.5px] leading-[21px] text-[#1D1D1F]"
                >
                  {{ aiDraft.content }}
                </div>
                <div
                  v-if="mailDraftTranslation"
                  class="mt-2 rounded-lg bg-[#F5F3FF] px-2.5 py-1.5 text-[12.5px] leading-[19px] text-[#4B3A78]"
                >
                  <div class="mb-0.5 text-[11px] font-medium text-[#8B5CF6]">
                    中文译文（供你核对）
                  </div>
                  <div class="whitespace-pre-wrap break-words">
                    {{ mailDraftTranslation }}
                  </div>
                </div>
                <div class="mt-2.5 flex gap-2">
                  <Button
                    v-if="aiDraft.content"
                    size="small"
                    type="primary"
                    shape="round"
                    @click="useDraft"
                    >填入回复框</Button
                  >
                  <Button size="small" shape="round" @click="discardDraft"
                    >忽略</Button
                  >
                </div>
              </div>

              <div class="mail-reply">
                <Textarea
                  v-model:value="replyText"
                  :auto-size="{ minRows: 3, maxRows: 7 }"
                  placeholder="输入回复内容，原邮件会自动引用在下方…"
                />
                <div v-if="replyFiles.length" class="mt-2 flex flex-wrap gap-1.5">
                  <Tag
                    v-for="a in replyFiles"
                    :key="a.id"
                    closable
                    class="!m-0 !rounded-full"
                    @close="removeFile(replyFiles, a.id)"
                  >
                    <IconifyIcon icon="lucide:paperclip" class="mr-1 inline size-3" />{{
                      a.fileName
                    }}
                    {{ formatSize(a.fileSize) }}
                  </Tag>
                </div>
                <div
                  v-if="
                    tPrefs.input && (replyTranslation || replyTranslating)
                  "
                  class="mt-2 rounded-lg bg-[#F5F5F7] px-3 py-2 text-sm"
                >
                  <div
                    class="mb-1 flex items-center justify-between text-xs text-[#86868B]"
                  >
                    <span>{{
                      replyTranslating
                        ? '正在翻译…'
                        : replyTranslationMode === 'toChinese'
                          ? '中文译文（供你核对，不会替换原文）'
                          : '译文（客户的语言）'
                    }}</span>
                    <a
                      v-if="
                        replyTranslation &&
                        replyTranslationMode === 'toCustomer'
                      "
                      @click="useReplyTranslation"
                      >用译文替换</a
                    >
                  </div>
                  <div class="whitespace-pre-wrap text-[#1D1D1F]">
                    {{ replyTranslation }}
                  </div>
                </div>
                <div class="mt-2 flex items-center justify-between">
                  <div class="flex items-center gap-1.5">
                    <Tooltip title="添加附件">
                      <button
                        type="button"
                        class="mail-tool-btn"
                        :disabled="uploading"
                        @click="pickFiles(replyFiles)"
                      >
                        <IconifyIcon icon="lucide:paperclip" class="size-4" />
                        <span>附件</span>
                      </button>
                    </Tooltip>
                    <Popover
                      v-model:open="replyAiMenuOpen"
                      trigger="click"
                      placement="topLeft"
                    >
                      <template #content>
                        <div class="flex w-64 flex-col gap-0.5 p-0.5">
                          <div class="px-2 py-1 text-[11px] font-semibold text-[#86868B]">
                            ✦ 租户自配 AI 邮件助手（可敲 /ai 唤起）
                          </div>
                          <button
                            type="button"
                            class="flex cursor-pointer flex-col rounded-lg border-0 bg-transparent px-2.5 py-1.5 text-left transition hover:bg-[#F5F3FF]"
                            :disabled="aiLoading"
                            @click="aiCompose"
                          >
                            <span class="text-[12.5px] font-semibold text-[#7C3AED]">✦ 根据来信自动起草回复</span>
                            <span class="text-[11px] text-[#86868B]">结合企业知识库与本厂成交案例起草</span>
                          </button>
                          <button
                            v-for="opt in MAIL_POLISH_OPTIONS"
                            :key="opt.scene"
                            type="button"
                            class="flex cursor-pointer flex-col rounded-lg border-0 bg-transparent px-2.5 py-1.5 text-left transition hover:bg-[#F5F5F7]"
                            :disabled="aiLoading"
                            @click="runReplyPolish(opt.scene)"
                          >
                            <span class="text-[12.5px] font-medium text-[#1D1D1F]">{{ opt.label }}</span>
                            <span class="text-[11px] text-[#86868B]">{{ opt.desc }}</span>
                          </button>
                        </div>
                      </template>
                      <button
                        type="button"
                        class="mail-tool-btn mail-tool-btn--ai"
                        :disabled="aiLoading"
                      >
                        <IconifyIcon icon="lucide:sparkles" class="size-3.5" :class="{ 'animate-pulse': aiLoading }" />
                        <span>{{ aiLoading ? '生成中…' : 'AI 帮写' }}</span>
                      </button>
                    </Popover>
                  </div>
                  <Button
                    type="primary"
                    shape="round"
                    :loading="replySending"
                    :disabled="!replyText.trim() || uploading"
                    @click="reply"
                    >发送回复</Button
                  >
                </div>
              </div>
            </div>
          </div>
        </Spin>
      </div>
    </div>

    <Modal
      :open="composeOpen"
      title="撰写新邮件"
      :width="680"
      ok-text="发送邮件"
      wrap-class-name="ap-modal-sheet"
      :mask-closable="false"
      :keyboard="false"
      :ok-button-props="{ disabled: uploading || composeSending, loading: uploading || composeSending }"
      @ok="sendCompose"
      @cancel="requestCloseCompose"
    >
      <div class="ap-sheet-lead">
        <span class="ap-sheet-icon ap-sheet-icon--purple">
          <IconifyIcon icon="lucide:mail-plus" class="size-5" />
        </span>
        <div class="ap-sheet-subtitle">
          通过已绑定的企业邮箱向外贸客户发送开发信或商务邮件，支持一键套用邮件模板。
        </div>
      </div>
      <div class="ap-sheet-body">
        <div class="grid grid-cols-1 gap-3 sm:grid-cols-2">
          <div class="ap-sheet-field">
            <label class="ap-sheet-label" for="compose-account">发件邮箱</label>
            <Select
              id="compose-account"
              v-model:value="compose.accountId"
              aria-label="发件邮箱"
              :options="accounts.map((a) => ({ label: a.email, value: a.id }))"
              placeholder="选择发件邮箱"
            />
          </div>
          <div class="ap-sheet-field">
            <label class="ap-sheet-label" for="compose-template">
              <span>邮件模板</span>
              <span class="ap-sheet-optional">选填</span>
            </label>
            <Select
              id="compose-template"
              :value="templateId"
              aria-label="邮件模板"
              allow-clear
              placeholder="不套用模板"
              :options="
                templates.map((t) => ({
                  label: `${t.name}${t.defaulted ? '（默认）' : ''}`,
                  value: t.id,
                }))
              "
              @change="(v: any) => applyTemplate(v)"
            />
          </div>
        </div>
        <div class="grid grid-cols-1 gap-3 sm:grid-cols-2">
          <div class="ap-sheet-field">
            <label class="ap-sheet-label">
              <span>收件人</span>
              <span class="ap-sheet-optional">多个用逗号分隔</span>
            </label>
            <Input
              v-model:value="compose.to"
              aria-label="收件人"
              placeholder="customer@company.com"
            />
          </div>
          <div class="ap-sheet-field">
            <label class="ap-sheet-label">
              <span>抄送 CC</span>
              <span class="ap-sheet-optional">选填</span>
            </label>
            <Input
              v-model:value="compose.cc"
              aria-label="抄送"
              placeholder="colleague@company.com"
            />
          </div>
        </div>
        <div class="ap-sheet-field">
          <label class="ap-sheet-label">邮件主题</label>
          <Input
            v-model:value="compose.subject"
            aria-label="邮件主题"
            placeholder="输入清晰专业的邮件主题"
          />
        </div>
        <div class="ap-sheet-field">
          <label class="ap-sheet-label">邮件正文</label>
          <Tinymce
            v-if="compose.html || templateId"
            v-model="compose.html"
            aria-label="邮件正文"
            :height="300"
          />
          <Textarea
            v-else
            v-model:value="compose.text"
            aria-label="邮件正文"
            :rows="8"
            placeholder="输入邮件正文内容…"
          />
        </div>
        <div class="flex flex-wrap items-center gap-2 pt-1">
          <button
            type="button"
            class="mail-tool-btn"
            :disabled="uploading"
            @click="pickFiles(composeFiles)"
          >
            <IconifyIcon icon="lucide:paperclip" class="size-3.5" />
            <span>{{ uploading ? '上传中…' : '添加附件' }}</span>
          </button>
          <Popover
            v-if="aiHealth.configured"
            v-model:open="composeAiMenuOpen"
            trigger="click"
            placement="topLeft"
          >
            <template #content>
              <div class="flex w-64 flex-col gap-0.5 p-0.5">
                <div class="px-2 py-1 text-[11px] font-semibold text-[#86868B]">
                  ✦ AI 开发信 / 跟进邮件帮写
                </div>
                <button
                  v-for="opt in MAIL_POLISH_OPTIONS"
                  :key="opt.scene"
                  type="button"
                  class="flex cursor-pointer flex-col rounded-lg border-0 bg-transparent px-2.5 py-1.5 text-left transition hover:bg-[#F5F5F7]"
                  :disabled="composeAiLoading"
                  @click="runComposePolish(opt.scene)"
                >
                  <span class="text-[12.5px] font-medium text-[#1D1D1F]">{{ opt.label }}</span>
                  <span class="text-[11px] text-[#86868B]">{{ opt.desc }}</span>
                </button>
              </div>
            </template>
            <button
              type="button"
              class="mail-tool-btn mail-tool-btn--ai"
              :disabled="composeAiLoading"
            >
              <IconifyIcon icon="lucide:sparkles" class="size-3.5" :class="{ 'animate-pulse': composeAiLoading }" />
              <span>{{ composeAiLoading ? '生成中…' : 'AI 帮写' }}</span>
            </button>
          </Popover>
          <Tag
            v-for="a in composeFiles"
            :key="a.id"
            closable
            class="!m-0 !rounded-full"
            @close="removeFile(composeFiles, a.id)"
          >
            <IconifyIcon icon="lucide:paperclip" class="mr-1 inline size-3" />{{
              a.fileName
            }}
            {{ formatSize(a.fileSize) }}
          </Tag>
        </div>
      </div>
    </Modal>
  </Page>
</template>

<style scoped>
.mail-head-btn {
  display: inline-flex;
  gap: 5px;
  align-items: center;
  height: 28px;
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
  border: 0;
  border-radius: 999px;
  transition:
    background-color var(--ap-dur-fast),
    transform var(--ap-dur-fast) var(--ap-ease);
}
.mail-head-btn:active {
  transform: scale(0.95);
}
.mail-head-btn--ghost {
  width: 28px;
  justify-content: center;
  padding: 0;
  color: #6e6e73;
  background: rgb(118 118 128 / 10%);
}
.mail-head-btn--ghost:hover:not(:disabled) {
  color: #1d1d1f;
  background: rgb(118 118 128 / 16%);
}
.mail-head-btn--primary {
  padding: 0 11px;
  color: #007aff;
  background: #e8f2ff;
}
.mail-head-btn--primary:hover {
  background: #d8e9ff;
}
.mail-search-box {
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
.mail-search-box:focus-within {
  background: #fff;
  box-shadow:
    0 0 0 2px rgb(0 122 255 / 24%),
    0 1px 4px rgb(0 0 0 / 5%);
}
.mail-search-box__icon {
  flex: none;
  width: 14px;
  height: 14px;
  color: #8e8e93;
}
.mail-search-box__input {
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
.mail-search-box__input::placeholder {
  color: #8e8e93;
}
.mail-search-box__input::-webkit-search-cancel-button {
  display: none;
}
.mail-search-box__clear {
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
.mail-folder-pills {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 2px;
  padding: 2.5px;
  background: rgb(118 118 128 / 10%);
  border-radius: 9px;
}
.mail-folder-pill {
  display: inline-flex;
  gap: 3px;
  align-items: center;
  justify-content: center;
  height: 26px;
  padding: 0 4px;
  font-size: 12px;
  font-weight: 500;
  color: var(--ap-label-2);
  white-space: nowrap;
  cursor: pointer;
  background: transparent;
  border: 0;
  border-radius: 7px;
  transition: all var(--ap-dur-fast) var(--ap-ease);
}
.mail-folder-pill.on {
  font-weight: 600;
  color: #1d1d1f;
  background: #fff;
  box-shadow:
    0 1px 3px rgb(0 0 0 / 8%),
    0 0 0 0.5px rgb(0 0 0 / 4%);
}
.mail-folder-pill__count {
  font-size: 10.5px;
  font-weight: 700;
  color: #007aff;
}
.mail-avatar {
  display: inline-grid;
  flex: none;
  place-items: center;
  width: 36px;
  height: 36px;
  font-size: 14px;
  font-weight: 600;
  color: #fff;
  border-radius: 50%;
  user-select: none;
  box-shadow:
    inset 0 0.5px 0 rgb(255 255 255 / 35%),
    0 1px 3px rgb(0 0 0 / 10%);
}
.mail-avatar--lg {
  width: 40px;
  height: 40px;
  font-size: 16px;
}
.mail-empty-glyph {
  display: grid;
  place-items: center;
  width: 60px;
  height: 60px;
  color: #5856d6;
  background: linear-gradient(180deg, #fff 0%, #f1effe 100%);
  border-radius: 20px;
  box-shadow:
    0 4px 16px rgb(88 86 214 / 12%),
    0 0 0 0.5px rgb(88 86 214 / 14%);
}
.mail-trash-btn {
  display: inline-flex;
  gap: 4px;
  align-items: center;
  height: 28px;
  padding: 0 10px;
  font-size: 12px;
  font-weight: 500;
  color: #6e6e73;
  cursor: pointer;
  background: #f2f2f7;
  border: 0;
  border-radius: 999px;
  transition: all var(--ap-dur-fast);
}
.mail-trash-btn:hover {
  color: #ff3b30;
  background: #ffeceb;
}
.mail-crm-chip {
  display: inline-flex;
  align-items: center;
  height: 20px;
  padding: 0 8px;
  font-size: 11px;
  font-weight: 600;
  color: #007aff;
  cursor: pointer;
  background: rgb(0 122 255 / 10%);
  border: 0;
  border-radius: 999px;
}
.mail-reply :deep(.ant-input) {
  border: 0;
  background: transparent !important;
  box-shadow: none !important;
  padding-inline: 2px;
}
.mail-tool-btn {
  display: inline-flex;
  gap: 5px;
  align-items: center;
  height: 28px;
  padding: 0 10px;
  font-size: 12px;
  font-weight: 500;
  color: #6e6e73;
  cursor: pointer;
  background: #f2f2f7;
  border: 0;
  border-radius: 999px;
  transition: all var(--ap-dur-fast);
}
.mail-tool-btn:hover:not(:disabled) {
  color: #1d1d1f;
  background: #e5e5ea;
}
.mail-tool-btn--ai {
  color: #7c3aed;
  background: #f3eeff;
}
.mail-tool-btn--ai:hover:not(:disabled) {
  background: #ebe2ff;
}

/* ===== 邮件分诊：筛选、批量操作、窄屏正文 ===== */
.mail-filter-row {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  padding: 2px 2px 0;
}

.mail-filter-chip {
  height: 26px;
  padding: 0 10px;
  font-size: 12px;
  font-weight: 500;
  color: #6e6e73;
  cursor: pointer;
  background: rgb(118 118 128 / 9%);
  border: 0;
  border-radius: 999px;
}

.mail-filter-chip.on {
  color: #0071e3;
  background: rgb(0 113 227 / 12%);
  font-weight: 600;
}

.mail-batch-bar {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  align-items: center;
  padding: 7px 10px;
  margin: 0 8px 6px;
  font-size: 12px;
  background: #f0f7ff;
  border-radius: 10px;
}

.mail-batch-bar__count {
  font-weight: 600;
  color: #0071e3;
}

.mail-batch-btn {
  height: 24px;
  padding: 0 9px;
  font-size: 12px;
  color: #1d1d1f;
  cursor: pointer;
  background: #fff;
  border: 0.5px solid rgb(0 113 227 / 25%);
  border-radius: 7px;
}

.mail-batch-btn.is-danger {
  color: #ff3b30;
  border-color: rgb(255 59 48 / 35%);
}

.mail-batch-btn:hover {
  background: rgb(0 113 227 / 6%);
}

.mail-row-check {
  flex: none;
  width: 14px;
  height: 14px;
  margin-top: 3px;
  cursor: pointer;
  accent-color: #0071e3;
}

.mail-html-body {
  overflow-x: auto;
  -webkit-overflow-scrolling: touch;
}

@media (width <= 640px) {
  /* 窄屏：标题和工具栏上下排，标题不再被按钮挤成逐词换行；宽表格仍在 iframe 内部横向滚动 */
  .mail-detail-head {
    flex-direction: column;
    align-items: stretch;
    gap: 8px;
  }

  .mail-detail-head h3 {
    width: 100%;
    font-size: 16px;
    overflow-wrap: anywhere;
  }

  .mail-detail-actions {
    flex-wrap: wrap;
    justify-content: flex-start;
  }
}

.mail-filter-hint {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  align-items: center;
  padding: 7px 10px;
  margin: 0 8px 6px;
  font-size: 12px;
  color: #8a5200;
  background: #fff7e8;
  border-radius: 10px;
}

.mail-filter-hint__btn {
  padding: 2px 8px;
  font-size: 11.5px;
  font-weight: 600;
  color: #8a5200;
  cursor: pointer;
  background: #fff;
  border: 0.5px solid rgb(255 149 0 / 45%);
  border-radius: 999px;
}
</style>
