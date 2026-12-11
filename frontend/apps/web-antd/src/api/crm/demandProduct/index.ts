import { requestClient } from '#/api/request';

export namespace CrmDemandProductApi {
  export interface Item {
    id: number;
    name: string;
    /** 0 启用、1 停用 */
    status: number;
    sort?: number;
    createTime?: number | string;
  }
}

/** 需求产品选项列表（includeDisabled=true 用于设置页管理及历史客户回显） */
export function getDemandProductList(includeDisabled = false) {
  return requestClient.get<CrmDemandProductApi.Item[]>('/crm/demand-product/list', {
    params: { includeDisabled },
  });
}

/** 新增需求产品选项（同名自动复用，已停用同名自动恢复启用） */
export function createDemandProduct(name: string) {
  return requestClient.post<CrmDemandProductApi.Item>('/crm/demand-product/create', { name });
}

/** 重命名需求产品选项（自动联动所有已关联客户与分流规则） */
export function renameDemandProduct(id: number, name: string) {
  return requestClient.put<CrmDemandProductApi.Item>('/crm/demand-product/rename', { id, name });
}

/** 启用（0）或停用（1）需求产品选项 */
export function updateDemandProductStatus(id: number, status: 0 | 1) {
  return requestClient.put<boolean>('/crm/demand-product/status', { id, status });
}
