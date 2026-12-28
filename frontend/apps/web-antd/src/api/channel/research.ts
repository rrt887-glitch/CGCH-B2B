import type { PageParam, PageResult } from '@vben/request';

import { requestClient } from '#/api/request';

export namespace ChannelResearchApi {
  export interface Report {
    companyName?: string;
    countryCode?: string;
    summary?: string;
    businessType?: string;
    mainProducts?: string[];
    markets?: string[];
    scale?: string;
    certifications?: string[];
    companyContacts?: string[];
    purchasingSignals?: string[];
    talkingPoints?: string[];
    risks?: string[];
    /** 贸易商还是终端工厂 */
    buyerKind?: { kind?: 'end_user' | 'trader' | 'unknown'; reason?: string };
    /** 最近在哪采购、买什么、买多少 */
    purchasing?: { basis?: string; products?: string[]; suppliers?: string[]; volume?: string };
    creditSignals?: string[];
    painPoints?: string[];
    recommendedProducts?: { name: string; reason?: string }[];
    quoteAdvice?: string;
    paymentAdvice?: string;
    /** 大模型自身了解的公开信息（需核实） */
    modelKnowledge?: string[];
    confidence?: 'high' | 'low' | 'medium';
  }

  export interface Research {
    id: number;
    companyName?: string;
    website?: string;
    facebookUrl?: string;
    linkedinUrl?: string;
    customerId?: number;
    clueId?: number;
    status: 'done' | 'failed' | 'running';
    reasonDetail?: string;
    userId?: number;
    createTime: string;
    report?: Report;
    sources?: { snippet: string; title: string; type?: 'search' | 'website'; url: string }[];
  }

  export interface CreateReq {
    website?: string;
    companyName?: string;
    facebookUrl?: string;
    linkedinUrl?: string;
    email?: string;
    phone?: string;
    rawQuery?: string;
    customerId?: number;
    clueId?: number;
    force?: boolean;
  }
}

export const createResearch = (data: ChannelResearchApi.CreateReq) => requestClient.post<number>('/channel/research/create', data);
export const getResearchPage = (params: PageParam & { clueId?: number; customerId?: number; onlyCustomer?: boolean }) =>
  requestClient.get<PageResult<ChannelResearchApi.Research>>('/channel/research/page', { params });
export const getResearch = (id: number) => requestClient.get<ChannelResearchApi.Research>(`/channel/research/get?id=${id}`);
export const applyResearch = (id: number) => requestClient.post<string[]>(`/channel/research/apply?id=${id}`);
export const deleteResearch = (id: number) => requestClient.delete(`/channel/research/delete?id=${id}`);

export interface LatestResearch {
  id: number;
  customerId: number;
  status: 'done' | 'failed' | 'running';
  summary?: string;
  confidence?: string;
}

/** 每个客户最近一次背调（客户列表「背调结果」列） */
export const getLatestResearch = (customerIds: number[]) =>
  requestClient.get<LatestResearch[]>('/channel/research/latest-by-customers', {
    params: { customerIds: customerIds.join(',') },
  });
