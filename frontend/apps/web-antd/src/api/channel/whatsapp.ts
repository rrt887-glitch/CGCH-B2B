import type { PageParam, PageResult, RequestClientConfig } from '@vben/request';

import { requestClient } from '#/api/request';

export namespace ChannelWaApi {
  export interface Account {
    id?: number;
    userId?: number;
    userName?: string;
    name?: string;
    /** whatsapp（默认）、messenger（Facebook 主页私信）、instagram */
    platform?:
      | 'instagram'
      | 'linkedin'
      | 'messenger'
      | 'telegram'
      | 'tiktok'
      | 'web'
      | 'whatsapp'
      | 'youtube';
    /** 接待成员：逗号分隔的用户编号，新客户轮流分给他们；为空时由号码所属的业务员接待 */
    assignUserIds?: string;
    /** 扫码接入：最近一次同步聊天记录的时间、Evolution 里保存的记录数、新导入数、隐藏号码无法导入数、失败原因 */
    historySyncTime?: number | string;
    historyFetched?: number;
    historyImported?: number;
    historyNoNumber?: number;
    historySyncError?: string;
    /** manual 手动填写令牌、oauth Facebook 登录授权 */
    authType?: string;
    /** 扫码接入的连接状态：open 已连接、connecting 连接中、close 已断开 */
    connState?: string;
    phoneNumberId: string;
    wabaId?: string;
    displayPhone?: string;
    accessToken?: string;
    appSecret?: string;
    verifyToken?: string;
    apiBase?: string;
    apiVersion?: string;
    enabled?: boolean;
    lastWebhookTime?: string;
    webhookPath?: string;
    hasAccessToken?: boolean;
    hasAppSecret?: boolean;
  }

  export interface Conversation {
    id: number;
    platform?:
      | 'instagram'
      | 'linkedin'
      | 'messenger'
      | 'telegram'
      | 'tiktok'
      | 'web'
      | 'whatsapp'
      | 'youtube';
    accountId: number;
    waId: string;
    profileName?: string;
    /** 客户头像（存在本系统的地址） */
    avatarUrl?: string;
    customerId?: number;
    customerName?: string;
    clueId?: number;
    clueName?: string;
    /** 是否已在发送策略黑名单（拉黑后 AI 不自动回复、手动外发会被拦截） */
    suppressed?: boolean;
    lastMessageTime?: number | string;
    lastInboundTime?: number | string;
    lastMessagePreview?: string;
    unreadCount?: number;
    windowOpen?: boolean;
    windowExpireTime?: number | string;
    archived?: boolean;
    starred?: boolean;
    /** 转交后的处理人；为空表示号码所属业务员 */
    ownerUserId?: number;
    remarkName?: string;
    /** WhatsApp 群聊 */
    group?: boolean;
    /** WhatsApp 会话是否允许 AI 自动接待（群聊默认关闭，私聊默认允许） */
    aiEnabled?: boolean;
    /** 已公开给团队：本公司全部成员可在「团队会话」里查看 */
    teamPublic?: boolean;
    /** 当前账号能否处理（回复、改状态、转交）；false 表示只是查看同事公开给团队的会话 */
    canHandle?: boolean;
    /** 客户等级：1 A 类 … 4 D 类 */
    customerLevel?: number;
    /** 客户所在国家/地区 ISO 3166-1 二字码（来自关联客户/线索或号码区号推断） */
    countryCode?: string;
    /** 当前处理人及姓名（团队会话里显示） */
    handlerUserId?: number;
    handlerName?: string;
    /** 会话状态：open 进行中（为空也算）、pending 待处理、resolved 已解决 */
    status?: ConversationStatus;
    /** 优先级：0 无、1 低、2 中、3 高、4 紧急 */
    priority?: number;
  }

  export type ConversationStatus = 'open' | 'pending' | 'resolved';

  /** 会话里只给团队看的记录：内部备注、会话动态 */
  export interface ConversationEvent {
    id: number;
    conversationId: number;
    kind: 'activity' | 'note';
    content: string;
    userId?: number;
    userName?: string;
    createTime: number | string;
  }

  export interface InboxCounts {
    open: number;
    pending: number;
    resolved: number;
    /** 团队进行中：管理员是全公司同事的会话 + 公开给团队的会话；成员只有公开给团队的会话 */
    teamOpen?: number;
    unreadByAccount: Record<string, number>;
  }

  export interface Message {
    id: number;
    conversationId: number;
    direction: 1 | 2;
    waMessageId?: string;
    type: string;
    textBody?: string;
    mediaId?: string;
    mimeType?: string;
    fileName?: string;
    /** 群聊里发这条消息的成员（号码或隐藏编号@lid） */
    senderWaId?: string;
    /** 群聊里发这条消息的成员昵称 */
    senderName?: string;
    fileUrl?: string;
    fileSize?: number;
    templateName?: string;
    status?: 'delivered' | 'failed' | 'read' | 'received' | 'sent';
    errorMessage?: string;
    messageTime?: number | string;
    aiGenerated?: boolean;
  }

  export interface Template {
    name: string;
    language: string;
    status: string;
    category?: string;
    components?: { format?: string; text?: string; type: string }[];
  }

  export interface ConversationPageReq extends PageParam {
    accountId?: number;
    keyword?: string;
    unreadOnly?: boolean;
    archived?: boolean;
    starred?: boolean;
    unreplied?: boolean;
    level?: number;
    /** Comma-separated customer levels; evaluated on the server before pagination. */
    levels?: string;
    group?: boolean;
    highPriority?: boolean;
    /** 团队会话：数据权限范围内其他同事负责的会话 */
    team?: boolean;
    /** 只看关联了这个 CRM 客户的会话 */
    customerId?: number;
    /** 会话状态；不填表示全部 */
    status?: ConversationStatus;
  }

  export interface SendReq {
    conversationId?: number;
    accountId?: number;
    to?: string;
    text?: string;
    templateName?: string;
    templateLanguage?: string;
    templateParams?: string[];
    templatePreview?: string;
  }

  /**
   * 号码注册状态：registered 已注册、unregistered 未注册、unknown 暂时无法验证、
   * unsupported 官方 Cloud API 不支持发送前预检、existing 已有会话
   */
  export type NumberVerifyStatus =
    | 'existing'
    | 'registered'
    | 'unknown'
    | 'unregistered'
    | 'unsupported';

  export interface NumberVerifyResult {
    status: NumberVerifyStatus;
    /** E.164：+8618675095407 */
    normalizedPhone: string;
    accountId: number;
    existingConversationId: number | null;
    /** SERVICE_DISABLED / ACCOUNT_OFFLINE / PROVIDER_ERROR / CLOUD_NO_PRECHECK；正常状态为 null */
    reason: string | null;
  }
}

// ===== 号码（30 秒内存去重缓存，增删改时自动失效） =====
const WA_ACC_TTL_MS = 30_000;
const waAccCache = new Map<string, { at: number; data: ChannelWaApi.Account[] }>();
const waAccInFlight = new Map<string, Promise<ChannelWaApi.Account[]>>();

export function invalidateWaAccountCache() {
  waAccCache.clear();
}

export const getWaAccountList = (params?: { mineOnly?: boolean }) => {
  const key = params?.mineOnly ? 'mine' : 'all';
  const now = Date.now();
  const hit = waAccCache.get(key);
  if (hit && now - hit.at < WA_ACC_TTL_MS) {
    return Promise.resolve([...hit.data]);
  }
  const pending = waAccInFlight.get(key);
  if (pending) {
    return pending.then((list) => [...list]);
  }
  const req = requestClient
    .get<ChannelWaApi.Account[]>('/channel/wa-account/list', { params })
    .then((res) => {
      const list = Array.isArray(res) ? res : [];
      waAccCache.set(key, { at: Date.now(), data: list });
      return [...list];
    })
    .finally(() => {
      waAccInFlight.delete(key);
    });
  waAccInFlight.set(key, req);
  return req;
};
export const createWaAccount = (data: ChannelWaApi.Account) =>
  requestClient.post<number>('/channel/wa-account/create', data).finally(invalidateWaAccountCache);
export const updateWaAccount = (data: ChannelWaApi.Account) =>
  requestClient.put('/channel/wa-account/update', data).finally(invalidateWaAccountCache);
export const deleteWaAccount = (id: number) =>
  requestClient.delete(`/channel/wa-account/delete?id=${id}`).finally(invalidateWaAccountCache);
/** 同步 Facebook 主页 / Instagram 最近的聊天记录，返回新导入的消息数 */
export const syncWaHistory = (id: number) =>
  requestClient.post<number>(`/channel/wa-account/sync-history?id=${id}`);
export const getWaTemplates = (id: number) =>
  requestClient.get<ChannelWaApi.Template[]>(
    `/channel/wa-account/templates?id=${id}`,
  );

// ===== 会话与消息 =====
export const getWaConversationPage = (
  params: ChannelWaApi.ConversationPageReq,
) =>
  requestClient.get<PageResult<ChannelWaApi.Conversation>>(
    '/channel/wa/conversation/page',
    { params },
  );
export const getWaConversation = (
  id: number,
  options?: Pick<RequestClientConfig, 'showErrorMessage'>,
) =>
  requestClient.get<ChannelWaApi.Conversation>(
    `/channel/wa/conversation/get?id=${id}`,
    options,
  );
export const captureWaConversationCustomer = (id: number) =>
  requestClient.post<null | number>(
    `/channel/wa/conversation/capture-customer?id=${id}`,
  );
export const archiveWaConversation = (id: number, archived: boolean) =>
  requestClient.put(
    `/channel/wa/conversation/archive?id=${id}&archived=${archived}`,
  );
export const starWaConversation = (id: number, starred: boolean) =>
  requestClient.put(
    `/channel/wa/conversation/star?id=${id}&starred=${starred}`,
  );
/** 群聊的 AI 自动回复开关（群聊默认关闭） */
export const setWaGroupAi = (id: number, enabled: boolean) =>
  requestClient.put(
    `/channel/wa/conversation/group-ai?id=${id}&enabled=${enabled}`,
  );
export const setWaPrivateAi = (id: number, enabled: boolean) =>
  requestClient.put<boolean>('/channel/wa/conversation/private-ai', undefined, {
    params: { id, enabled },
  });
export interface WaBatchAiStatus {
  allEnabled: boolean;
  anyEnabled?: boolean;
  enabled?: boolean;
  enabledCount: number;
  totalCount: number;
  updatedCount?: number;
}
/** 获取当前范围内所有未归档对话的 AI 托管汇总状态 */
export const getWaBatchAiStatus = (accountId?: number) =>
  requestClient.get<WaBatchAiStatus>('/channel/wa/conversation/batch-ai-status', {
    params: accountId ? { accountId } : undefined,
  });
/** 一键开启/关闭当前范围内所有未归档对话的 AI 托管 */
export const setWaBatchAi = (enabled: boolean, accountId?: number) =>
  requestClient.put<WaBatchAiStatus>('/channel/wa/conversation/batch-ai', undefined, {
    params: accountId ? { enabled, accountId } : { enabled },
  });
/** 公开给团队 / 取消公开（负责人或管理员） */
export const setWaTeamPublic = (id: number, enabled: boolean) =>
  requestClient.put(
    `/channel/wa/conversation/team-public?id=${id}&enabled=${enabled}`,
  );
/** 新建 WhatsApp 群聊（扫码接入的号码），返回会话编号 */
export const createWaGroup = (data: {
  accountId: number;
  subject: string;
  participants: string[];
  message?: string;
}) => requestClient.post<number>('/channel/wa/conversation/group', data);

export const remarkWaConversation = (id: number, name: string) =>
  requestClient.put(
    '/channel/wa/conversation/remark',
    { id, name },
    { params: { id, name } },
  );
export const transferWaConversation = (id: number, userId: number) =>
  requestClient.put(
    `/channel/wa/conversation/transfer?id=${id}&userId=${userId}`,
  );
export const setWaConversationStatus = (
  id: number,
  status: ChannelWaApi.ConversationStatus,
) =>
  requestClient.put('/channel/wa/conversation/status', null, {
    params: { id, status },
  });
export const setWaConversationPriority = (id: number, priority: number) =>
  requestClient.put('/channel/wa/conversation/priority', null, {
    params: { id, priority },
  });
export const getWaInboxCounts = () =>
  requestClient.get<ChannelWaApi.InboxCounts>(
    '/channel/wa/conversation/counts',
  );
export const getWaConversationEvents = (conversationId: number) =>
  requestClient.get<ChannelWaApi.ConversationEvent[]>(
    '/channel/wa/conversation/events',
    { params: { conversationId } },
  );
export const addWaConversationNote = (
  conversationId: number,
  content: string,
) =>
  requestClient.post<ChannelWaApi.ConversationEvent>(
    '/channel/wa/conversation/note',
    { conversationId, content },
    { params: { conversationId, content } },
  );
export const deleteWaConversationNote = (id: number) =>
  requestClient.delete('/channel/wa/conversation/note', { params: { id } });
/** 会话状态、优先级的显示 */
export const CONVERSATION_STATUS: {
  label: string;
  value: ChannelWaApi.ConversationStatus;
}[] = [
  { label: '进行中', value: 'open' },
  { label: '待处理', value: 'pending' },
  { label: '已解决', value: 'resolved' },
];
export const PRIORITY_OPTIONS = [
  { label: '无', value: 0, color: '#A1A1A6' },
  { label: '低', value: 1, color: '#86868B' },
  { label: '中', value: 2, color: '#0071E3' },
  { label: '高', value: 3, color: '#C93400' },
  { label: '紧急', value: 4, color: '#D70015' },
];
export const getWaMessages = (
  conversationId: number,
  beforeId?: number,
  options?: Pick<RequestClientConfig, 'showErrorMessage'>,
) =>
  requestClient.get<ChannelWaApi.Message[]>('/channel/wa/message/list', {
    params: { conversationId, beforeId },
    ...options,
  });
export const sendWaMessage = (
  data: ChannelWaApi.SendReq,
  options?: Pick<RequestClientConfig, 'showErrorMessage'>,
) =>
  requestClient.post<ChannelWaApi.Message>(
    '/channel/wa/message/send',
    data,
    options,
  );
/** 取媒体地址（首次请求时由后端下载并保存收到的媒体） */
export const getWaMedia = (
  id: number,
  options?: Pick<RequestClientConfig, 'showErrorMessage'> & {
    /** 强制后端重新下载（用于「图片加载失败 → 重试」，历史地址可能已失效） */
    force?: boolean;
  },
) =>
  requestClient.get<ChannelWaApi.Message>('/channel/wa/message/media', {
    showErrorMessage: options?.showErrorMessage,
    params: { id, force: options?.force || undefined },
  });
export const sendWaMedia = (
  conversationId: number,
  file: File,
  caption?: string,
  options?: Pick<RequestClientConfig, 'showErrorMessage'>,
) =>
  requestClient.upload<ChannelWaApi.Message>(
    '/channel/wa/message/send-media',
    {
      conversationId,
      file,
      ...(caption ? { caption } : {}),
    },
    options,
  );

export const sendWaStoredMedia = (
  data: {
    caption?: string;
    conversationId: number;
    fileName: string;
    fileUrl: string;
    mimeType?: string;
  },
  options?: Pick<RequestClientConfig, 'showErrorMessage'>,
) =>
  requestClient.post<ChannelWaApi.Message>(
    '/channel/wa/message/send-stored-media',
    data,
    options,
  );

/** 模板正文里的变量个数：{{1}}、{{2}}… */
export function templateParamCount(t?: ChannelWaApi.Template) {
  const body = t?.components?.find((c) => c.type === 'BODY')?.text ?? '';
  const nums = [...body.matchAll(/\{\{(\d+)\}\}/g)].map((m) => Number(m[1]));
  return nums.length ? Math.max(...nums) : 0;
}

/** 用变量值替换模板正文，作为聊天记录里的预览 */
export function templatePreview(t: ChannelWaApi.Template, params: string[]) {
  const body =
    t.components?.find((c) => c.type === 'BODY')?.text ?? `[模板] ${t.name}`;
  return body.replaceAll(
    /\{\{(\d+)\}\}/g,
    (_, n) => params[Number(n) - 1] || `{{${n}}}`,
  );
}

/** 设置号码的接待成员：这个号码上的新客户在他们之间轮流分配；传空数组恢复为号码所属的业务员接待 */
/** 把号码转交给同事（号码归属人与其名下会话一起换人），返回一起转交的会话数 */
/** 离职检查：成员名下还有多少号码、会话、客户（停用/删除前提示先转交） */
export const getHandoverCheck = (userId: number) =>
  requestClient.get<{ accounts: number; conversations: number; customers: number }>(
    `/channel/wa-account/handover-check?userId=${userId}`,
  );

export const transferWaAccount = (id: number, userId: number) =>
  requestClient.put<number>(`/channel/wa-account/transfer?id=${id}&userId=${userId}`);

export const setWaAssignees = (id: number, userIds: number[]) =>
  requestClient.put<boolean>('/channel/wa-account/assignees', { id, userIds });

/** 发起私聊：只创建会话，不发送消息，返回会话编号 */
export const createWaConversation = (
  accountId: number,
  to: string,
  options?: Pick<RequestClientConfig, 'showErrorMessage'>,
) =>
  requestClient.post<number>('/channel/wa/conversation/create', null, {
    params: { accountId, to },
    ...options,
  });

/**
 * 校验客户号码是否已注册 WhatsApp。
 * 仅扫码接入（Evolution）的号码可预检；官方 Cloud API 返回 unsupported（发送回执兜底）。
 * 调用方自行在页面处理错误时传 { showErrorMessage: false }，避免全局拦截器再弹一次。
 */
export const verifyWaNumber = (
  accountId: number,
  phone: string,
  options?: Pick<RequestClientConfig, 'showErrorMessage'>,
) =>
  requestClient.post<ChannelWaApi.NumberVerifyResult>(
    '/channel/wa/number/verify',
    { accountId, phone },
    options,
  );
