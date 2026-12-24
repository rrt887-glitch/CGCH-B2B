import type { PageParam, PageResult } from '@vben/request';

import type { CrmPermissionApi } from '#/api/crm/permission';

import { requestClient } from '#/api/request';

export namespace CrmCustomerApi {
  /** 客户信息 */
  export interface Customer {
    id: number; // 编号
    name: string; // 客户名称
    followUpStatus: boolean; // 跟进状态
    contactLastTime: Date; // 最后跟进时间
    contactLastContent: string; // 最后跟进内容
    contactNextTime: Date; // 下次联系时间
    ownerUserId: number; // 负责人的用户编号
    ownerUserName?: string; // 负责人的用户名称
    ownerUserDept?: string; // 负责人的部门名称
    ownerUserDeptName?: string; // 负责人的部门名称
    lockStatus?: boolean;
    dealStatus?: boolean;
    mobile: string; // 手机号
    telephone: string; // 电话
    qq: string; // QQ
    wechat: string; // wechat
    email: string; // email
    areaId: number; // 所在地
    areaName?: string; // 所在地名称
    detailAddress: string; // 详细地址
    industryId: number; // 所属行业
    level: number; // 客户等级
    source: number; // 客户来源
    remark: string; // 备注
    creator: string; // 创建人
    creatorName?: string; // 创建人名称
    createTime: Date; // 创建时间
    updateTime: Date; // 更新时间
    poolDay?: number; // 距离进入公海天数
    countryCode?: string; // 国家/地区二字码
    companyName?: string; // 公司名称
    website?: string; // 公司官网
    whatsapp?: string; // WhatsApp 号码
    demandProduct?: string; // 需求产品
    demandProductIds?: number[]; // 需求产品编号列表
    formSource?: string; // 表单来源
    stage?: number; // 客户阶段
    starred?: boolean; // 星标关注
    latestFollowUpContent?: string; // 最新一条跟进小记内容
    latestFollowUpTime?: Date | string; // 最新一条跟进小记时间
    latestFollowUpCreator?: string; // 最新一条跟进小记的跟进人
    latestMessageContent?: string; // 最新一条聊天/来信内容
    latestMessageTime?: Date | string; // 最新一条聊天/来信时间
    latestMessageChannel?: string; // 最新一条聊天/来信渠道
  }

  /** 客户导入请求 */
  export interface CustomerImportReqVO {
    ownerUserId: number;
    file: File;
    updateSupport: boolean;
  }
}

/** 查询客户列表 */
export function getCustomerPage(params: PageParam) {
  return requestClient.get<PageResult<CrmCustomerApi.Customer>>(
    '/crm/customer/page',
    { params },
  );
}

/** 查询客户详情 */
export function getCustomer(id: number) {
  return requestClient.get<CrmCustomerApi.Customer>(
    `/crm/customer/get?id=${id}`,
  );
}

/** 新增客户 */
export function createCustomer(data: CrmCustomerApi.Customer) {
  return requestClient.post('/crm/customer/create', data);
}

/** 修改客户 */
export function updateCustomer(data: CrmCustomerApi.Customer) {
  return requestClient.put('/crm/customer/update', data);
}

/** 删除客户 */
export function deleteCustomer(id: number) {
  return requestClient.delete(`/crm/customer/delete?id=${id}`);
}

/** 导出客户 */
export function exportCustomer(params: any) {
  return requestClient.download('/crm/customer/export-excel', { params });
}

/** 下载客户导入模板 */
export function importCustomerTemplate() {
  return requestClient.download('/crm/customer/get-import-template');
}

/** 客户导入失败明细（导入结果与失败明细 Excel 导出共用） */
export interface CrmCustomerImportFailure {
  rowNo: number;
  name?: string;
  companyName?: string;
  mobile?: string;
  telephone?: string;
  whatsapp?: string;
  email?: string;
  status?: string;
  reason: string;
  duplicate?: boolean;
  /** 重复时命中的已有客户（仅在有查看权限时返回） */
  existingCustomerId?: number;
  existingCustomerName?: string;
  existingOwnerName?: string;
}

export interface CrmCustomerImportRespVO {
  /** 新增成功的客户名称 */
  createCustomerNames: string[];
  /** 更新成功的客户名称（重复客户已改为禁止导入，保留兼容） */
  updateCustomerNames: string[];
  /** 失败客户：名称 → 原因（兼容旧版） */
  failureCustomerNames: Record<string, string>;
  /** 导入失败明细（按原始 Excel 行号顺序） */
  failures?: CrmCustomerImportFailure[];
  totalCount?: number;
  successCount?: number;
  duplicateCount?: number;
  formatErrorCount?: number;
}

/** 导入客户 */
export function importCustomer(data: CrmCustomerApi.CustomerImportReqVO) {
  return requestClient.upload<CrmCustomerImportRespVO>(
    '/crm/customer/import',
    data,
  );
}

/** 导出客户导入失败明细 Excel */
export function exportImportFailureExcel(rows: CrmCustomerImportFailure[]) {
  return requestClient.download('/crm/customer/import-failure-excel', {
    method: 'POST',
    data: rows,
  });
}

/** 客户列表「列设置」个人配置 */
export interface CrmCustomerColumnPrefs {
  order: string[];
  hidden: string[];
  widths: Record<string, number>;
}

export function getCustomerListPref() {
  return requestClient.get<{ config: CrmCustomerColumnPrefs }>(
    '/crm/customer-list-pref/get',
  );
}

export function saveCustomerListPref(config: CrmCustomerColumnPrefs) {
  return requestClient.put<boolean>('/crm/customer-list-pref/save', { config });
}

/** 获取客户精简信息列表 */
export function getCustomerSimpleList() {
  return requestClient.get<CrmCustomerApi.Customer[]>(
    '/crm/customer/simple-list',
  );
}

/** 客户转移 */
export function transferCustomer(data: CrmPermissionApi.BusinessTransferReqVO) {
  return requestClient.put('/crm/customer/transfer', data);
}

/** 锁定/解锁客户 */
export function lockCustomer(id: number, lockStatus: boolean) {
  return requestClient.put('/crm/customer/lock', { id, lockStatus });
}

/** 领取公海客户 */
export function receiveCustomer(ids: number[]) {
  // 后端按网址参数读取 ids（@RequestParam），不能放在请求体里
  return requestClient.put('/crm/customer/receive', undefined, { params: { ids: ids.join(',') } });
}

/** 分配公海给对应负责人 */
export function distributeCustomer(ids: number[], ownerUserId: number) {
  return requestClient.put('/crm/customer/distribute', { ids, ownerUserId });
}

/** 客户放入公海 */
export function putCustomerPool(id: number) {
  return requestClient.put(`/crm/customer/put-pool?id=${id}`);
}

/** 更新客户的成交状态 */
export function updateCustomerDealStatus(id: number, dealStatus: boolean) {
  return requestClient.put(
    `/crm/customer/update-deal-status?id=${id}&dealStatus=${dealStatus}`,
  );
}

/** 修改客户阶段（字典 crm_customer_stage：1 新询盘 7 明确需求 2 报价 3 样品 4 升单跟进 5 成交 6 复购） */
export function updateCustomerStage(id: number, stage: number) {
  return requestClient.put(
    `/crm/customer/update-stage?id=${id}&stage=${stage}`,
  );
}

/** 各阶段的客户数量（客户工作台的流程条用） */
export function getCustomerStageStats(keyword?: string) {
  return requestClient.get<Record<string, number>>('/crm/customer/stage-stats', {
    params: keyword ? { keyword } : undefined,
  });
}

/** 进入公海客户提醒的客户列表 */
export function getPutPoolRemindCustomerPage(params: PageParam) {
  return requestClient.get<PageResult<CrmCustomerApi.Customer>>(
    '/crm/customer/put-pool-remind-page',
    { params },
  );
}

/** 获得待进入公海客户数量 */
export function getPutPoolRemindCustomerCount() {
  return requestClient.get<number>('/crm/customer/put-pool-remind-count');
}

/** 获得今日需联系客户数量 */
export function getTodayContactCustomerCount() {
  return requestClient.get<number>('/crm/customer/today-contact-count');
}

/** 获得分配给我、待跟进的线索数量的客户数量 */
export function getFollowCustomerCount() {
  return requestClient.get<number>('/crm/customer/follow-count');
}

export interface CrmDuplicateCustomerItem {
  id: number;
  name: string;
  companyName?: string;
  email?: string;
  whatsapp?: string;
  mobile?: string;
  telephone?: string;
  demandProduct?: string;
  source?: number;
  stage?: number;
  dealStatus?: boolean;
  ownerUserId?: number;
  ownerUserName?: string;
  remark?: string;
  createTime?: Date | string;
}

export interface CrmDuplicateGroup {
  reasons: string[];
  recommendedMasterId: number;
  customers: CrmDuplicateCustomerItem[];
}

export type CrmDedupScope = 'all' | 'mine';

/** 扫描历史重复客户分组（默认仅自己名下，管理员/全公司权限可传 all） */
export function getDuplicateCustomerGroups(scope: CrmDedupScope = 'mine') {
  return requestClient.get<CrmDuplicateGroup[]>('/crm/dedup/duplicate-groups', {
    params: { scope },
  });
}

/** 当前账号在去重清理里是否可选「全公司客户」范围（管理员或有全公司数据权限） */
export function getDedupScopeOptions() {
  return requestClient.get<{ allAllowed: boolean }>('/crm/dedup/scope-options');
}

/** 安全合并一组重复客户到主客户（scope 与当前扫描范围一致：mine 仅自己名下 / all 全公司） */
export function mergeDuplicateCustomers(
  masterId: number,
  duplicateIds: number[],
  scope: CrmDedupScope = 'mine',
) {
  return requestClient.post<number>(
    '/crm/dedup/merge',
    {
      masterId,
      duplicateIds,
    },
    { params: { scope } },
  );
}

/** 一键按推荐主记录安全合并全部重复客户 */
export function mergeAllDuplicateCustomers(scope: CrmDedupScope = 'mine') {
  return requestClient.post<{
    groupCount: number;
    mergedCount: number;
    skippedNameOnlyGroups?: number;
  }>('/crm/dedup/merge-all', null, {
    params: { scope },
  });
}
