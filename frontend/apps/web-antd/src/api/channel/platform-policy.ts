import { requestClient } from '#/api/request';

export namespace PlatformAiPolicyApi {
  export interface SalesRule {
    enabled?: boolean;
    goal: string;
    group: string;
    guard?: string;
    id: string;
    reference?: null | string;
    scene: string;
    source?: string;
    trigger?: string;
  }

  export interface PolicyVersion {
    baseInstruction?: string;
    enabledRuleCount: number;
    id?: null | number;
    isActive: boolean;
    publishedTime?: string;
    remark?: string;
    roleName: string;
    ruleCount: number;
    rules?: SalesRule[];
    status: 'draft' | 'published' | 'rolled_back' | string;
    updateTime?: string;
    versionNo?: number;
    versionTag: string;
  }

  export interface ConsoleOverview {
    active: PolicyVersion;
    draft: null | PolicyVersion;
    history: PolicyVersion[];
  }

  export interface DraftSaveReq {
    baseInstruction: string;
    remark?: string;
    rules: SalesRule[];
    versionTag?: string;
  }

  export interface PublishReq {
    remark?: string;
    versionTag?: string;
  }

  export interface RollbackReq {
    remark?: string;
    targetVersionId: number;
  }

  export interface DryRunReq {
    channel?: 'mail' | 'whatsapp';
    companyName?: string;
    customerMessage: string;
    customerName?: string;
    demandProduct?: string;
    formSource?: string;
    hasSendableCatalog?: boolean;
    hasUploadedDrawingOrFile?: boolean;
    lastOutboundText?: string;
    latestOrderStatus?: string;
    natureName?: string;
    overrideBaseInstruction?: string;
    overrideRules?: SalesRule[];
    quoteEnabled?: boolean;
    remark?: string;
    simulatedExtraInstructions?: string;
    simulatedKnowledge?: string;
    stage?: number;
    tagNames?: string[];
    target?: 'active' | 'draft';
    useLlm?: boolean;
  }

  export interface DryRunResp {
    blockReason?: string;
    evidenceSummary?: string;
    handoff: boolean;
    intent?: string;
    llmUsed: boolean;
    matchedRules: SalesRule[];
    outboundBlocked: boolean;
    policyVersion: string;
    preAction: 'OPT_OUT' | 'REPLY' | 'SILENT_NO_REPLY' | string;
    primaryRuleCode?: string;
    rawCandidate?: string;
    reply: string;
    suggestedStage?: null | string;
    systemPromptPreview?: string;
    verifiedQuote?: null | string;
  }
}

export const getPlatformPolicyOverview = () =>
  requestClient.get<PlatformAiPolicyApi.ConsoleOverview>(
    '/channel/ai/platform-policy/overview',
  );

export const getPlatformPolicyVersionDetail = (id: number) =>
  requestClient.get<PlatformAiPolicyApi.PolicyVersion>(
    '/channel/ai/platform-policy/version-detail',
    { params: { id } },
  );

export const resetPlatformPolicyDraft = (source: 'active' | 'factory' = 'active') =>
  requestClient.post<PlatformAiPolicyApi.PolicyVersion>(
    `/channel/ai/platform-policy/draft/reset?source=${source}`,
  );

export const savePlatformPolicyDraft = (data: PlatformAiPolicyApi.DraftSaveReq) =>
  requestClient.put<PlatformAiPolicyApi.PolicyVersion>(
    '/channel/ai/platform-policy/draft/save',
    data,
  );

export const publishPlatformPolicyDraft = (data?: PlatformAiPolicyApi.PublishReq) =>
  requestClient.post<PlatformAiPolicyApi.PolicyVersion>(
    '/channel/ai/platform-policy/draft/publish',
    data ?? {},
  );

export const rollbackPlatformPolicy = (data: PlatformAiPolicyApi.RollbackReq) =>
  requestClient.post<PlatformAiPolicyApi.PolicyVersion>(
    '/channel/ai/platform-policy/rollback',
    data,
  );

export const dryRunPlatformPolicy = (data: PlatformAiPolicyApi.DryRunReq) =>
  requestClient.post<PlatformAiPolicyApi.DryRunResp>(
    '/channel/ai/platform-policy/dry-run',
    data,
  );
