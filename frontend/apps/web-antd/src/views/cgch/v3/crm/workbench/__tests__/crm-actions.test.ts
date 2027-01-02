import { describe, expect, it, vi } from 'vitest';

vi.mock('@vben/stores', () => ({
  useUserStore: () => ({ userInfo: { id: 42 } }),
}));
vi.mock('@vben/constants', () => ({ DICT_TYPE: { CRM_FOLLOW_UP_TYPE: 'crm_follow_up_type' } }));
vi.mock('@vben/hooks', () => ({ getDictOptions: () => [] }));
vi.mock('#/api/crm/customer', () => ({ updateCustomer: vi.fn() }));
vi.mock('#/api/crm/followup', () => ({ createFollowUpRecord: vi.fn() }));
vi.mock('#/api/crm/permission', () => ({ BizTypeEnum: { CRM_CUSTOMER: 2 } }));
vi.mock('#/api/request', () => ({ requestClient: { put: vi.fn() } }));

import { buildSafeCustomerPayload, cleanPhoneText } from '../crm-actions';

describe('crm-actions phone sanitization & safe customer payload', () => {
  it('strips Facebook Lead Ads p: / tel: prefixes and invisible chars', () => {
    expect(cleanPhoneText('p:+526561865788')).toBe('+526561865788');
    expect(cleanPhoneText('TEL: +1 (415) 555-0100')).toBe('+1 (415) 555-0100');
    expect(cleanPhoneText('\u200Bphone：+86 13800138000')).toBe('+86 13800138000');
  });

  it('cleans p:+526561865788 when saving follow-up reminder or demand product', () => {
    const base = {
      id: 101,
      name: 'Sandra Aguirre',
      ownerUserId: 7,
      email: 'unabonita325@gmail.com',
      mobile: 'p:+526561865788',
      whatsapp: 'p:+526561865788',
    };
    const payload = buildSafeCustomerPayload(base, {
      demandProduct: 'ES-008美眼仪',
      demandProductIds: [8],
      contactNextTime: new Date('2026-12-24T10:00:00'),
    });
    expect(payload.mobile).toBe('+526561865788');
    expect(payload.whatsapp).toBe('+526561865788');
    expect(payload.demandProduct).toBe('ES-008美眼仪');
    expect(payload.contactNextTime).toBeTypeOf('number');
  });

  it('omits unfixable legacy dirty mobile/email on partial update so reminder/product save never fails', () => {
    const base = {
      id: 102,
      name: 'Legacy Lead',
      ownerUserId: 7,
      mobile: 'N/A 待确认',
      email: 'not-an-email',
    };
    const payload = buildSafeCustomerPayload(base, {
      demandProduct: 'T1生发帽',
    });
    expect(payload.mobile).toBeUndefined();
    expect(payload.email).toBeUndefined();
    expect(payload.whatsapp).toBe('N/A 待确认');
    expect(payload.demandProduct).toBe('T1生发帽');
  });

  it('omits tagIds/natureId on unrelated updates and only sends them when explicitly edited', () => {
    const base = {
      id: 103,
      name: 'Buyer Co',
      ownerUserId: 7,
      tagIds: [7, 8],
      natureId: 12,
    };
    // 未编辑标签/性质：不回传旧快照，后端会保持数据库现值（避免写回已删除编号/覆盖并发修改）
    const unrelated = buildSafeCustomerPayload(base, { remark: 'note' });
    expect(unrelated.tagIds).toBeUndefined();
    expect(unrelated.natureId).toBeUndefined();
    // 显式编辑：正常传递新值；清空性质用 0 哨兵，清空标签用空数组
    expect(buildSafeCustomerPayload(base, { tagIds: [] }).tagIds).toEqual([]);
    expect(buildSafeCustomerPayload(base, { tagIds: [9, 10] }).tagIds).toEqual([
      9, 10,
    ]);
    expect(buildSafeCustomerPayload(base, { natureId: null }).natureId).toBe(0);
    expect(buildSafeCustomerPayload(base, { natureId: 18 }).natureId).toBe(18);
  });
});
