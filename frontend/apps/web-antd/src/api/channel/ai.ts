import type { PageParam, PageResult } from '@vben/request';

import { requestClient } from '#/api/request';

export namespace ChannelAiApi {
  export type Mode = 'auto' | 'draft' | 'off';

  export interface Config {
    agentName?: string;
    personality?: string;
    defaultLanguage?: string;
    llmBaseUrl?: string;
    llmApiKey?: string;
    llmModel?: string;
    deepModel?: string;
    embeddingModel?: string;
    mailMode?: Mode;
    waMode?: Mode;
    mailSignature?: string;
    humanPauseHours?: number;
    extraInstructions?: string;
    leadAutoCreate?: boolean;
    leadAiExtract?: boolean;
    reportAuto?: boolean;
    /** 关闭的通知类型，逗号分隔 */
    notifyMuted?: string;
    hasApiKey?: boolean;
    llmApiKeyMasked?: string;
    searchBaseUrl?: string;
    searchApiKey?: string;
    hasSearchKey?: boolean;
    searchApiKeyMasked?: string;
  }

  export interface Knowledge {
    id?: number;
    type: 'company' | 'faq' | 'product';
    title?: string;
    content: string;
    enabled?: boolean;
    sort?: number;
    /** 生成向量所用模型；与当前向量模型一致才算已建语义索引 */
    embeddingModel?: string;
    /** enterprise 公司物料（默认）、personal 个人物料 */
    scope?: 'enterprise' | 'personal';
    /** 分类，见 MATERIAL_CATEGORIES */
    category?: string;
  }

  export interface SearchHit {
    id: number;
    type: Knowledge['type'];
    title?: string;
    content: string;
    keywordScore: number;
    semanticScore: number;
    score: number;
    semantic: boolean;
    scope?: 'enterprise' | 'personal';
    category?: string;
  }

  export interface ForbiddenWord {
    id?: number;
    word: string;
    remark?: string;
    enabled?: boolean;
  }

  export interface Draft {
    id: number;
    channel: 'mail' | 'whatsapp';
    refId: number;
    content: string;
    status: 'discarded' | 'pending' | 'sent';
    reason?: string;
    reasonDetail?: string;
    ruleCode?: string;
    policyVersion?: string;
    evidenceSummary?: string;
    promptTokens?: number;
    completionTokens?: number;
    model?: string;
    createTime?: string;
  }
}

/** 草稿未自动发出的原因 */
export const DRAFT_REASON: Record<string, string> = {
  draft_mode: '当前为「只起草」模式',
  handoff: 'AI 判断需要人工处理（投诉、退款、合同等）',
  forbidden: '回复中含有违禁词',
  human_active: '业务员近期在人工跟进',
  not_hosted: '该客户未开启 AI 托管',
  window_closed: 'WhatsApp 24 小时窗口已关闭',
  send_failed: '自动发送失败',
  manual: '手动起草',
  work_hours: '工作时间设为由业务员发送',
  off_hours: '非工作时间设为只起草',
  condition: '命中「根据客户条件」转人工',
  follow_up: '智能跟进',
  opt_out: '客户明确要求停止联系（R24）',
};

export const getAiConfig = () => requestClient.get<ChannelAiApi.Config>('/channel/ai/config/get');
export const revealAiApiKey = () => requestClient.get<string>('/channel/ai/config/api-key');
export const saveAiConfig = (data: ChannelAiApi.Config) => requestClient.put('/channel/ai/config/save', data);
export const testAiConfig = (data: ChannelAiApi.Config) => requestClient.post<string>('/channel/ai/config/test', data);

export const getKnowledgeList = (type?: string) =>
  requestClient.get<ChannelAiApi.Knowledge[]>('/channel/ai/knowledge/list', { params: { type } });
export const saveKnowledge = (data: ChannelAiApi.Knowledge) => requestClient.post<number>('/channel/ai/knowledge/save', data);
export const deleteKnowledge = (id: number) => requestClient.delete(`/channel/ai/knowledge/delete?id=${id}`);
export interface TeachMemoryResult {
  action: 'ADD' | 'UPDATE';
  id: number;
  keywords?: string;
  replacedContent?: string;
  reply: string;
  rule: string;
  tier: 'GLOBAL' | 'SCENARIO';
  topic: string;
}

export const teachMemory = (instruction: string) =>
  requestClient.post<TeachMemoryResult>('/channel/ai/memory/teach', { instruction });
export const consolidateMemories = () =>
  requestClient.post<{ after: number; before: number; merged: boolean }>(
    '/channel/ai/memory/consolidate',
  );
export const bootstrapWebsiteKnowledge = (url: string) =>
  requestClient.post<{ created: number; pages: number; titles: string[] }>(
    '/channel/ai/knowledge/bootstrap-website',
    { url },
  );

export const getForbiddenList = () => requestClient.get<ChannelAiApi.ForbiddenWord[]>('/channel/ai/forbidden/list');
export const saveForbidden = (data: ChannelAiApi.ForbiddenWord) => requestClient.post<number>('/channel/ai/forbidden/save', data);
export const deleteForbidden = (id: number) => requestClient.delete(`/channel/ai/forbidden/delete?id=${id}`);

export const draftMail = (messageId: number) =>
  requestClient.post<ChannelAiApi.Draft>(`/channel/ai/draft/mail?messageId=${messageId}`);
export const draftWhatsApp = (conversationId: number) =>
  requestClient.post<ChannelAiApi.Draft>(`/channel/ai/draft/whatsapp?conversationId=${conversationId}`);
export const getPendingDraft = (
  channel: 'mail' | 'whatsapp',
  refId: number,
  config?: { showErrorMessage?: boolean },
) =>
  requestClient.get<ChannelAiApi.Draft | null>('/channel/ai/draft/pending', {
    params: { channel, refId },
    ...config,
  });
export const getDraftPage = (params: PageParam & { channel?: string; status?: string }) =>
  requestClient.get<PageResult<ChannelAiApi.Draft>>('/channel/ai/draft/page', { params });
export const closeDraft = (
  id: number,
  used: boolean,
  config?: { showErrorMessage?: boolean },
) =>
  requestClient.post(`/channel/ai/draft/close?id=${id}&used=${used}`, undefined, config);
/** 物料分类：AI 回复时会带上分类，帮助它判断资料用途 */
export const MATERIAL_CATEGORIES = [
  { value: 'product', label: '产品' },
  { value: 'certificate', label: '资质认证' },
  { value: 'price', label: '价格政策' },
  { value: 'logistics', label: '物流交期' },
  { value: 'aftersale', label: '售后服务' },
  { value: 'other', label: '其他' },
];
export const categoryLabel = (v?: string) => MATERIAL_CATEGORIES.find((c) => c.value === v)?.label;

/** 个人物料：只在自己负责的会话里被 AI 引用 */
export const getMyMaterials = () => requestClient.get<ChannelAiApi.Knowledge[]>('/channel/ai/material/my/list');
export const saveMyMaterial = (data: ChannelAiApi.Knowledge) => requestClient.post<number>('/channel/ai/material/my/save', data);
export const deleteMyMaterial = (id: number) => requestClient.delete(`/channel/ai/material/my/delete?id=${id}`);
export const teachMyMemory = (instruction: string) =>
  requestClient.post<TeachMemoryResult>('/channel/ai/material/my/memory/teach', {
    instruction,
  });
export const consolidateMyMemories = () =>
  requestClient.post<{ after: number; before: number; merged: boolean }>(
    '/channel/ai/material/my/memory/consolidate',
  );
export const searchMyMaterials = (q: string) =>
  requestClient.get<ChannelAiApi.SearchHit[]>('/channel/ai/material/my/search', { params: { q } });

export const reindexKnowledge = () => requestClient.post<number>('/channel/ai/knowledge/reindex');
export const searchKnowledge = (q: string) =>
  requestClient.get<ChannelAiApi.SearchHit[]>('/channel/ai/knowledge/search', { params: { q } });

export interface TestAgentReplyResp {
  content: string;
  evidenceSummary?: string;
  files?: string[];
  forbidden?: string;
  handoff: boolean;
  knowledgeHits: number;
  policyVersion?: string;
  preAction?: 'OPT_OUT' | 'REPLY' | 'SILENT_NO_REPLY' | string;
  ruleCode?: string;
  suggestedStage?: string;
}

/** 智能体测试对话：模拟客户提问，查看数字员工的回复（不保存，按 token 扣点） */
export const testAgentReply = (
  channel: 'mail' | 'whatsapp',
  messages: { content: string; role: 'assistant' | 'user' }[],
) =>
  requestClient.post<TestAgentReplyResp>('/channel/ai/test-reply', {
    channel,
    messages,
  });

// ===== 2.0 租户自配 AI 健康哨兵与全站业务帮写协同 =====

export interface TenantAiHealth {
  configured: boolean;
  deepModel?: string;
  detail?: string;
  errorType?: 'auth_error' | 'quota_error' | string;
  healthy: boolean;
  model?: string;
  time?: string;
  title?: string;
}

export type AiPolishScene =
  | 'chase_sample'
  | 'follow_quote'
  | 'hold_price'
  | 'polish';

export interface AiPolishReq {
  channel?: 'mail' | 'whatsapp';
  conversationId?: number;
  customerId?: number;
  mailId?: number;
  scene?: AiPolishScene;
  targetLang?: string;
  text?: string;
}

export interface AiSummarizeResp {
  blockerLine?: string;
  buyerLine?: string;
  dealLine?: string;
  handoffNote: string;
  productQty?: string;
  quoteTerms?: string;
  sampleInfo?: string;
  suggestedStage?: string;
}

export interface AiFollowupResp {
  deep?: boolean;
  message: string;
  model?: string;
  strategyNote?: string;
  subject?: string;
}

export const getAiHealth = () =>
  requestClient.get<TenantAiHealth>('/channel/ai/health', {
    // 健康探测是后台能力：远端尚未部署该接口时静默降级，不要每次进页面都弹红字
    showErrorMessage: false,
  });

export const dismissAiHealth = () =>
  requestClient.post<boolean>('/channel/ai/health/dismiss', undefined, {
    showErrorMessage: false,
  });

export const assistPolish = (data: AiPolishReq) =>
  requestClient.post<{ content: string; deep?: boolean; model?: string }>(
    '/channel/ai/assist/polish',
    data,
  );

export const assistSummarize = (data: {
  channel?: 'crm' | 'mail' | 'whatsapp';
  customerId?: number;
  refId?: number;
}) => requestClient.post<AiSummarizeResp>('/channel/ai/assist/summarize', data);

export const assistFollowup = (data: {
  angle?: string;
  customerId: number;
  stage?: string;
}) => requestClient.post<AiFollowupResp>('/channel/ai/assist/followup', data);

export const assistLearnFaq = (data: {
  customerQuestion?: string;
  editedSent: string;
  originalDraft: string;
  saveToEnterprise?: boolean;
}) =>
  requestClient.post<{
    category: string;
    content: string;
    id: number;
    scope: string;
    title: string;
  }>('/channel/ai/assist/learn-faq', data);

export const assistAutoWinCase = (customerId: number) =>
  requestClient.post<{ caseId?: number; generated: boolean; reason?: string }>(
    `/channel/ai/assist/auto-win-case?customerId=${customerId}`,
  );

export const assistGenerateTemplate = (data: {
  category?: string;
  content?: string;
  kind: 'mail_batch' | 'mail_template' | 'quick_reply';
  mode?: 'antispam' | 'generate';
  prompt?: string;
  subject?: string;
  targetLang?: string;
}) =>
  requestClient.post<{
    content?: string;
    html?: string;
    name?: string;
    subject?: string;
    title?: string;
  }>('/channel/ai/assist/generate-template', data);

export const assistCloudSummary = (data: {
  fileId?: number;
  fileName?: string;
}) =>
  requestClient.post<{ description: string }>(
    '/channel/ai/assist/cloud-summary',
    data,
  );

export interface RescreenCluesResp {
  aiCalls: number;
  aiConfigured: boolean;
  filteredCount: number;
  filteredSamples: { category: string; name: string; reason: string }[];
  inquiryCount: number;
  remainingCount: number;
  totalScanned: number;
  uncertainCount: number;
  updatedCount: number;
}

export const assistRescreenClues = (useAi = true) =>
  requestClient.post<RescreenCluesResp>(
    `/channel/ai/assist/rescreen-clues?useAi=${useAi}`,
  );
