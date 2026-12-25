import { requestClient } from '#/api/request';

export interface OutreachNode {
  id?: number;
  strategyCode?: string;
  stepNo: number;
  name: string;
  offsetHours: number;
  purpose?: string;
  templateContent: string;
  assetHint?: string;
  channelScope?: 'all' | 'whatsapp' | 'mail' | 'social' | string;
  execMode?: 'manual' | 'ai_assist' | 'auto' | string;
  enabled?: boolean;
  sort?: number;
}

export interface OutreachSegment {
  stepNo: number;
  name: string;
  purpose?: string;
  color: 'green' | 'blue' | 'red' | 'gray' | string;
  status: string;
  dueTime?: string | null;
  executedTime?: string | null;
  taskId?: number | null;
}

export interface OutreachProgress {
  planId: number;
  status:
    | 'active'
    | 'paused'
    | 'replied'
    | 'stopped_stage'
    | 'do_not_contact'
    | 'completed_dormant'
    | string;
  label: string;
  tone: 'blue' | 'red' | 'green' | 'orange' | 'gray' | string;
  completedSteps: number;
  totalSteps: number;
  currentStep: number;
  overdue: boolean;
  silenceHours: number;
  anchorTime?: string | null;
  nextDueTime?: string | null;
  lastTouchTime?: string | null;
  segments: OutreachSegment[];
}

export interface OutreachReminder {
  source: 'manual' | 'system' | 'none';
  primaryTime?: string | null;
  overdue: boolean;
  overdueHours: number;
  deferredSystemTime?: string | null;
}

export interface OutreachCustomerProgress {
  progress?: OutreachProgress | null;
  reminder?: OutreachReminder | null;
}

export interface OutreachTask {
  id: number;
  planId: number;
  customerId: number;
  ownerUserId?: number;
  stepNo: number;
  stepName: string;
  purpose?: string;
  dueTime?: string | null;
  executedTime?: string | null;
  execMode?: string;
  channel?: string;
  status:
    | 'pending'
    | 'draft_ready'
    | 'sent'
    | 'skipped'
    | 'cancelled'
    | 'failed'
    | string;
  draftContent?: string;
  sentContent?: string;
  failReason?: string;
  repliedAfter?: boolean;
  repliedTime?: string | null;
}

export interface OutreachCustomerDetail {
  plan?: {
    id: number;
    status: string;
    currentStep: number;
    anchorTime?: string;
    nextDueTime?: string;
    repliedTime?: string;
    stopReason?: string;
    dormant?: boolean;
  } | null;
  progress?: OutreachProgress | null;
  reminder?: OutreachReminder | null;
  tasks: OutreachTask[];
}

export interface OutreachTodayItem {
  taskId: number;
  planId: number;
  customerId: number;
  customerName: string;
  companyName?: string;
  countryCode?: string;
  demandProduct?: string;
  stepNo: number;
  stepName: string;
  purpose?: string;
  dueTime?: string;
  overdue: boolean;
  /** 到期日当天但还没到点（今日工作台提前展示，可提前起草/发送） */
  notDueYet?: boolean;
  status: string;
  channel?: string;
  conversationId?: number | null;
  draftContent?: string;
  failReason?: string;
  hasManualReminder?: boolean;
}

export interface OutreachManualReminderItem {
  customerId: number;
  customerName: string;
  companyName?: string;
  countryCode?: string;
  demandProduct?: string;
  dueTime: string;
  overdue: boolean;
  source: 'manual';
}

export interface OutreachTodayResp {
  summary: {
    manualCount: number;
    dueCount: number;
    overdueCount: number;
    doneCount: number;
    activatedCount: number;
  };
  stepCounts: Record<string, number>;
  manualReminders: OutreachManualReminderItem[];
  dueTasks: OutreachTodayItem[];
}

export interface OutreachAnalyticsStep {
  stepNo: number;
  due: number;
  sent: number;
  overdue: number;
  activated: number;
}

export interface OutreachAnalyticsResp {
  days: number;
  dueCustomers: number;
  sentCustomers: number;
  expectedTasks: number;
  sentTasks: number;
  overdueTasks: number;
  execRate: number;
  activatedCustomers: number;
  activationRate: number;
  demandCustomers: number;
  demandRate: number;
  quoteCustomers: number;
  quoteRate: number;
  wonCustomers: number;
  winRate: number;
  dealAmount: number;
  steps: OutreachAnalyticsStep[];
}

export function listOutreachNodes(strategyCode = 'new_inquiry_no_reply') {
  return requestClient.get<OutreachNode[]>('/channel/outreach/nodes', {
    params: { strategyCode },
  });
}

export function saveOutreachNode(data: OutreachNode) {
  return requestClient.post<number>('/channel/outreach/node/save', data);
}

export function toggleOutreachNode(id: number, enabled: boolean) {
  return requestClient.put<boolean>('/channel/outreach/node/toggle', undefined, {
    params: { id, enabled },
  });
}

export function deleteOutreachNode(id: number) {
  return requestClient.delete<boolean>('/channel/outreach/node/delete', {
    params: { id },
  });
}

export function bootstrapOutreachPlans() {
  return requestClient.post<Record<string, number>>(
    '/channel/outreach/plan/bootstrap',
  );
}

/** 为单个客户手动补建 7 轮触达计划（客户抽屉「暂无计划」时用） */
export function ensureOutreachPlan(customerId: number) {
  return requestClient.post<{
    created: boolean;
    planId?: number;
    reason?: string;
  }>('/channel/outreach/plan/ensure', undefined, { params: { customerId } });
}

export function getOutreachByCustomers(customerIds: number[]) {
  if (!customerIds.length) {
    return Promise.resolve({} as Record<string, OutreachCustomerProgress>);
  }
  return requestClient.get<Record<string, OutreachCustomerProgress>>(
    '/channel/outreach/plan/by-customers',
    { params: { customerIds: customerIds.join(',') } },
  );
}

export function getOutreachDetail(customerId: number) {
  return requestClient.get<OutreachCustomerDetail>(
    '/channel/outreach/plan/detail',
    { params: { customerId } },
  );
}

export function pauseOutreachPlan(customerId: number, reason?: string) {
  return requestClient.post<boolean>('/channel/outreach/plan/pause', undefined, {
    params: { customerId, reason },
  });
}

export function resumeOutreachPlan(customerId: number) {
  return requestClient.post<boolean>(
    '/channel/outreach/plan/resume',
    undefined,
    { params: { customerId } },
  );
}

export function markOutreachDoNotContact(customerId: number, reason?: string) {
  return requestClient.post<boolean>(
    '/channel/outreach/plan/do-not-contact',
    undefined,
    { params: { customerId, reason } },
  );
}

export function generateOutreachDraft(taskId: number) {
  return requestClient.post<{
    taskId: number;
    draft: string;
    attachments?: string;
  }>('/channel/outreach/task/draft', undefined, { params: { taskId } });
}

export function batchGenerateOutreachDraft(taskIds: number[]) {
  return requestClient.post<
    Array<{
      taskId: number;
      draft?: string;
      attachments?: string;
      error?: string;
    }>
  >('/channel/outreach/task/batch-draft', { taskIds });
}

export function sendOutreachTask(data: {
  taskId: number;
  content: string;
  channel?: string;
  sendMode?: string;
}) {
  return requestClient.post<{
    taskId: number;
    completedSteps?: number;
    nextDueTime?: string;
    needTemplate?: boolean;
    reason?: string;
  }>('/channel/outreach/task/send', data);
}

export function skipOutreachTask(taskId: number, reason?: string) {
  return requestClient.post<boolean>('/channel/outreach/task/skip', undefined, {
    params: { taskId, reason },
  });
}

export function deferOutreachTask(taskId: number, days = 2) {
  return requestClient.post<boolean>(
    '/channel/outreach/task/defer',
    undefined,
    { params: { taskId, days } },
  );
}

export function getOutreachToday() {
  return requestClient.get<OutreachTodayResp>('/channel/outreach/today');
}

export function getOutreachAnalytics(params?: {
  days?: number;
  userId?: number;
  channel?: string;
  stepNo?: number;
}) {
  return requestClient.get<OutreachAnalyticsResp>(
    '/channel/outreach/analytics',
    { params },
  );
}
