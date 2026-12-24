import { requestClient } from '#/api/request';

export namespace ChannelDashboardApi {
  export interface Totals {
    mailIn: number;
    mailReplied: number;
    mailOut: number;
    mailAiOut: number;
    waIn: number;
    waConversations: number;
    waRepliedConversations: number;
    waOut: number;
    waAiOut: number;
    aiDrafts: number;
    aiSent: number;
    aiPending: number;
    aiDiscarded: number;
    aiHandoff: number;
    cluesCreated: number;
    cluesFromMail: number;
    cluesFromWhatsApp: number;
    cluesConverted: number;
    customersCreated: number;
    inquiries: number;
    replyRate: number;
    /** 信号指标分母：有来信的 WA 会话数 + 有来信的邮件线程数（与挖需求/报价同口径） */
    signalInquiries: number;
    demandCaptured: number;
    demandRate: number;
    quotedCount: number;
    quoteRate: number;
    aiShare: number;
  }

  export interface Day {
    date: string;
    mailIn: number;
    waIn: number;
    humanOut: number;
    aiOut: number;
  }

  export interface UserRow {
    userId: number;
    mailIn: number;
    waIn: number;
    out: number;
    aiOut: number;
    inquiries: number;
    replied: number;
    replyRate: number;
    /** 信号指标分母（有来信的会话数 + 有来信的邮件线程数） */
    signalInquiries: number;
    demandCaptured: number;
    demandRate: number;
    quotedCount: number;
    quoteRate: number;
    clues: number;
    customers: number;
    followUps: number;
    orders: number;
    orderAmount: number;
  }

  export interface MetricDetailItem {
    channel: string;
    customerId?: number;
    customerName?: string;
    contact?: string;
    ownerUserId?: number;
    time?: string;
    matchedTag?: string;
    excerpt?: string;
  }

  export interface CountryRow {
    countryCode: string;
    clues: number;
    customers: number;
    deals: number;
  }

  export interface Overview {
    days: number;
    startDate: string;
    current: Totals;
    previous: Totals;
    daily: Day[];
    pendingReasons: Record<string, number>;
    users: UserRow[];
    scope: { all: boolean; userIds: number[]; userId?: number };
    /** 按平台的询盘会话数；mail 为邮件来信数 */
    platforms: Record<string, number>;
    countries: CountryRow[];
    orders: number;
    orderAmount: number;
  }
}

export const getDashboardOverview = (days: number, userId?: number) =>
  requestClient.get<ChannelDashboardApi.Overview>('/channel/dashboard/overview', { params: { days, userId } });

export const getDashboardMetricDetails = (
  days: number,
  metric: 'demand' | 'quote' | 'reply',
  userId?: number,
) =>
  requestClient.get<ChannelDashboardApi.MetricDetailItem[]>('/channel/dashboard/metric-details', {
    params: { days, metric, userId },
  });

export namespace ChannelDashboardV3Api {
  export interface SupportItem {
    draftId: number;
    channel: 'mail' | 'whatsapp';
    refId: number;
    type: 'compliance' | 'handoff' | 'other';
    reason: string;
    detail?: string;
    question?: string;
    time?: string;
    contact?: string;
    subject?: string;
    platform?: string;
  }

  export interface Overview {
    startDate: string;
    endDate: string;
    updateTime: string;
    traffic: {
      counts: Record<'after_sales' | 'business' | 'invalid' | 'sales', number>;
      effective: number;
      effectiveRate: null | number;
      total: number;
      unclassified: number;
    };
    trend: { date: string; effective: number; rate: null | number; total: number }[];
    ai: {
      crmWrites: number;
      customerBack24hRate: null | number;
      multiRoundRate: null | number;
      replies: number;
      replyIn1hRate: null | number;
      tasks: number;
    };
    /** 客户阶段分布（当前快照，不含公海）：stage 0 为未设置 */
    stages?: { count: number; stage: number }[];
    business: {
      businesses: number;
      businessToWinRate: null | number;
      clues: number;
      cluesChange: null | number;
      inquiryToQuoteRate: null | number;
    };
    support: { im: SupportItem[]; mail: SupportItem[] };
  }
}

export const getDashboardV3 = (startDate: string, endDate: string) =>
  requestClient.get<ChannelDashboardV3Api.Overview>('/channel/dashboard/v3', { params: { startDate, endDate } });
