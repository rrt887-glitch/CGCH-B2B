/**
 * CRM 工作台统一业务动作封装：
 * 1. 安全构建 CrmCustomerSaveReqVO（自动规避国内 @Mobile/@Telephone/@Email 格式校验陷阱）
 * 2. 4 格「📌 商务黑板」无损读写持久化
 * 3. 星标关注、AI 托管开关、5 秒极速写跟进统一调用
 */
import { DICT_TYPE } from '@vben/constants';
import { getDictOptions } from '@vben/hooks';
import { useUserStore } from '@vben/stores';

import dayjs from 'dayjs';

import { updateCustomer } from '#/api/crm/customer';
import { createFollowUpRecord } from '#/api/crm/followup';
import { BizTypeEnum } from '#/api/crm/permission';
import { requestClient } from '#/api/request';

import type { DealBoard } from './deal-meta';
import { parseDealBoard, serializeDealBoard } from './deal-meta';

const CN_MOBILE_RE = /^1[3-9]\d{9}$/;
const CN_TEL_RE = /^(\d{3,4}-?)?\d{7,8}$|^1[3-9]\d{9}$/;
const SAFE_PHONE_RE = /^\+?[\d\s().-]{6,32}$/;
const SAFE_EMAIL_RE = /^[^\s@]+@[^\s@]+\.[^\s@]+$/;

/** 清洗 Facebook Lead Ads / 外贸表格常见号码前缀（如 p:+526561865788、tel:、零宽字符） */
export function cleanPhoneText(raw: unknown): string {
  return String(raw ?? '')
    .replace(/[\u200B-\u200F\u202A-\u202E\u2060-\u206F\uFEFF]/g, '')
    .trim()
    .replace(/^(?:p|tel|phone|mobile|wa|whatsapp)\s*[:：]\s*/i, '')
    .trim();
}

/**
 * 组装后端 CrmCustomerSaveReqVO 安全载荷：
 * - 自动清洗 p:+52... 等常见导出前缀；历史脏号码在非编辑号码的局部保存时自动跳过，避免卡死提醒/需求产品等编辑
 * - 始终保留 ownerUserId、tagIds、groupId、aiHosted 等已有字段，防止局部编辑冲掉数据
 */
export function buildSafeCustomerPayload(
  base: Record<string, any>,
  patch: Record<string, any> = {},
  fallbackOwnerId?: number,
): Record<string, any> {
  const userStore = useUserStore();
  const merged = { ...base, ...patch };
  const ownerUserId =
    merged.ownerUserId ?? fallbackOwnerId ?? userStore.userInfo?.id ?? 1;

  const editingMobile = Object.prototype.hasOwnProperty.call(patch, 'mobile');
  const editingTel = Object.prototype.hasOwnProperty.call(patch, 'telephone');
  const editingEmail = Object.prototype.hasOwnProperty.call(patch, 'email');

  const rawMobile = cleanPhoneText(merged.mobile);
  const rawTel = cleanPhoneText(merged.telephone);
  const rawWhatsapp = cleanPhoneText(merged.whatsapp);
  const rawEmail = String(merged.email ?? '').trim();

  // 后端已放宽支持国际号码；若只填了电话未填 whatsapp 且是非国内号，自动同步一份到 whatsapp 方便联系
  let whatsapp = rawWhatsapp;
  if (!whatsapp && rawMobile && !CN_MOBILE_RE.test(rawMobile)) whatsapp = rawMobile;
  if (!whatsapp && rawTel && !CN_TEL_RE.test(rawTel)) whatsapp = rawTel;

  // 若本次不是编辑手机号/电话，且历史库里残留了不合规范的脏格式，则不原样透传给 @Pattern 校验，避免卡死其他字段保存
  const mobile = editingMobile
    ? rawMobile
    : rawMobile && SAFE_PHONE_RE.test(rawMobile)
      ? rawMobile
      : undefined;
  const telephone = editingTel
    ? rawTel
    : rawTel && SAFE_PHONE_RE.test(rawTel)
      ? rawTel
      : undefined;

  let contactNextTime = merged.contactNextTime;
  if (contactNextTime) {
    const d = dayjs(contactNextTime);
    contactNextTime = d.isValid() ? d.valueOf() : undefined;
  } else {
    contactNextTime = undefined;
  }

  let createTime: number | undefined;
  if (patch.createTime) {
    const cd = dayjs(patch.createTime);
    createTime = cd.isValid() ? cd.valueOf() : undefined;
  }

  return {
    id: merged.id,
    name: String(merged.name || merged.companyName || '未命名客户').trim(),
    ownerUserId,
    companyName:
      merged.companyName !== undefined
        ? String(merged.companyName ?? '').trim()
        : undefined,
    countryCode:
      merged.countryCode !== undefined
        ? String(merged.countryCode ?? '').trim().toUpperCase()
        : undefined,
    email: editingEmail
      ? rawEmail
      : rawEmail && SAFE_EMAIL_RE.test(rawEmail)
        ? rawEmail
        : undefined,
    whatsapp:
      whatsapp || (Object.prototype.hasOwnProperty.call(patch, 'whatsapp') ? '' : undefined),
    mobile,
    telephone,
    website:
      merged.website !== undefined ? String(merged.website ?? '').trim() : undefined,
    detailAddress:
      merged.detailAddress !== undefined
        ? String(merged.detailAddress ?? '').trim()
        : undefined,
    areaId: merged.areaId ?? undefined,
    industryId: merged.industryId ?? undefined,
    level: merged.level ?? undefined,
    source: merged.source ?? undefined,
    demandProduct:
      merged.demandProduct !== undefined
        ? String(merged.demandProduct ?? '').trim()
        : undefined,
    demandProductIds: Array.isArray(merged.demandProductIds)
      ? merged.demandProductIds
      : undefined,
    formSource:
      merged.formSource !== undefined
        ? String(merged.formSource ?? '').trim()
        : undefined,
    groupId: merged.groupId ?? undefined,
    // 只有本次明确编辑标签/性质时才回传：未传时交给后端保持数据库现值（updateById 忽略 null），
    // 避免用打开页面时的旧 tagIds/natureId 快照写回已删除编号或覆盖并发修改。
    tagIds:
      Object.prototype.hasOwnProperty.call(patch, 'tagIds') &&
      Array.isArray(patch.tagIds)
        ? [...patch.tagIds]
        : undefined,
    // 显式清空客户性质时传 0 告知后端置空；未传 natureId 的局部/历史表单不发送该字段
    natureId: Object.prototype.hasOwnProperty.call(patch, 'natureId')
      ? (patch.natureId ?? 0)
      : undefined,
    aiHosted: merged.aiHosted ?? undefined,
    contactNextTime,
    ...(createTime ? { createTime } : {}),
    remark: merged.remark ?? '',
  };
}

/** 更新客户交易备忘（合并写回 customer.remark，产品同步写回 demandProduct） */
export async function saveCustomerDealBoard(
  customer: Record<string, any>,
  boardPatch: Partial<DealBoard>,
): Promise<string> {
  const current = parseDealBoard(customer.remark);
  const nextBoard: DealBoard = {
    ...current,
    ...boardPatch,
  };
  const nextRemark = serializeDealBoard(nextBoard, current.collisionHint);
  const extraPatch: Record<string, any> = { remark: nextRemark };
  if (boardPatch.productQty !== undefined) {
    extraPatch.demandProduct = boardPatch.productQty.trim() || undefined;
  }
  const payload = buildSafeCustomerPayload(customer, extraPatch);
  await updateCustomer(payload as any);
  customer.remark = nextRemark;
  if (boardPatch.productQty !== undefined) {
    customer.demandProduct = extraPatch.demandProduct;
  }
  return nextRemark;
}

/** 切换星标重点关注 */
export async function toggleCustomerStarred(
  id: number,
  starred: boolean,
): Promise<boolean> {
  return requestClient.put<boolean>(
    `/crm/customer/update-starred?id=${id}&starred=${starred}`,
  );
}

/** 5 秒极速记录客户跟进（自动补齐默认跟进方式字典与下次联系毫秒时间戳） */
export async function quickCreateFollowUp(params: {
  content: string;
  customerId: number;
  nextTime?: Date | number | string;
  type?: number;
}) {
  const dictOpts = getDictOptions(DICT_TYPE.CRM_FOLLOW_UP_TYPE, 'number');
  const defaultType = Number(dictOpts?.[0]?.value ?? 1);
  const nextMoment = params.nextTime
    ? dayjs(params.nextTime)
    : dayjs().add(3, 'day').hour(10).minute(0).second(0);

  return createFollowUpRecord({
    bizType: BizTypeEnum.CRM_CUSTOMER,
    bizId: params.customerId,
    type: params.type ?? defaultType,
    content: params.content.trim(),
    nextTime: (nextMoment.isValid()
      ? nextMoment.valueOf()
      : dayjs().add(3, 'day').valueOf()) as any,
    picUrls: [],
    fileUrls: [],
    businessIds: [],
    contactIds: [],
  } as any);
}
