import type { PageParam, PageResult } from '@vben/request';

import { requestClient } from '#/api/request';

export interface TenantVisitEnterResult {
  tenantId: number;
  tenantName: string;
  expireTime: number | string;
}

/** 平台客户管理列表里的一行 */
export interface TenantConsoleRow {
  id: number;
  name: string;
  contactName?: string;
  contactMobile?: string;
  status: number;
  packageId: number;
  packageName?: string;
  expireTime: number | string;
  accountCount: number;
  usedAccountCount?: number;
  adminUsername?: string;
  adminNickname?: string;
  platform?: boolean;
  createTime?: number | string;
}

// 这些接口都在平台自己的公司下调用，不带「进入客户后台」的请求头
const PLATFORM = { headers: { isVisitTenant: false } };

/** 客户管理列表 */
export const getTenantConsolePage = (params: PageParam & { expiringDays?: number; name?: string; status?: number }) =>
  requestClient.get<PageResult<TenantConsoleRow>>('/system/tenant/console-page', { params, ...PLATFORM });

/** 开户：创建客户和它的管理员账号 */
export const createTenant = (data: any) => requestClient.post<number>('/system/tenant/create', data, PLATFORM);

/** 修改客户：账号数、到期时间、套餐、启用 / 停用 */
export const updateTenant = (data: any) => requestClient.put('/system/tenant/update', data, PLATFORM);

/** 重置客户管理员密码（平台售后使用） */
export const resetTenantAdminPassword = (id: number, password: string) =>
  requestClient.put('/system/tenant/reset-admin-password', { id, password }, PLATFORM);

export interface TenantChannelReleaseResult {
  evolutionInstances: number;
  socialAccounts: number;
  socialBrandDeleted: boolean;
}

/** 手动释放指定租户的 SocialAPI（账号/品牌）与 Evolution WhatsApp 实例资源 */
export const releaseTenantChannels = (tenantId: number) =>
  requestClient.post<TenantChannelReleaseResult>(
    '/channel/socialapi/release-tenant',
    null,
    { params: { tenantId }, ...PLATFORM },
  );

/** 删除客户（软删除：客户从此不能登录、不再出现在列表；业务数据仍保留在库里） */
export const deleteTenant = (id: number) => requestClient.delete(`/system/tenant/delete?id=${id}`, PLATFORM);

/** 套餐列表 */
export const getTenantPackageSimpleList = () =>
  requestClient.get<{ id: number; name: string }[]>('/system/tenant-package/get-simple-list', PLATFORM);

/** 进入客户后台：只返回有效期，不填原因、不留记录 */
export const enterTenant = (tenantId: number) =>
  requestClient.post<TenantVisitEnterResult>('/system/tenant-visit/enter', { tenantId }, PLATFORM);

/** 退出客户后台 */
export const exitTenant = (tenantId: number) =>
  requestClient.post(`/system/tenant-visit/exit?tenantId=${tenantId}`, {}, PLATFORM);



/** WhatsApp 扫码接入的出口代理（平台按客户配置） */
export interface EvolutionProxy {
  tenantId?: number;
  enabled: boolean;
  host?: string;
  port?: number;
  protocol?: string;
  username?: string;
  hasPassword?: boolean;
  lastAppliedTime?: number | string;
  lastError?: string;
}

export const getEvolutionProxy = (tenantId: number) =>
  requestClient.get<EvolutionProxy>('/channel/evolution/proxy', { params: { tenantId }, ...PLATFORM });

/** 保存出口代理；applyNow 为 true 时同时设置到这家客户已有的号码上。返回设置失败的号码说明 */
export const saveEvolutionProxy = (data: EvolutionProxy & { applyNow?: boolean; password?: string; clearPassword?: boolean }) =>
  requestClient.put<string[]>('/channel/evolution/proxy', data, PLATFORM);

/** 把已保存的代理重新应用到某家客户的全部号码 */
export const applyEvolutionProxy = (tenantId: number) =>
  requestClient.post<string[]>('/channel/evolution/proxy/apply', null, { params: { tenantId }, ...PLATFORM });

export interface EvolutionProxyTestResult {
  ok: boolean;
  latencyMs: number;
  exitIp?: string;
  message: string;
}

/** 测试出口代理连通性：返回是否连通、耗时(ms)与真实出口 IP */
export const testEvolutionProxy = (
  data: EvolutionProxy & { password?: string; clearPassword?: boolean },
) =>
  requestClient.post<EvolutionProxyTestResult>(
    '/channel/evolution/proxy/test',
    data,
    PLATFORM,
  );
