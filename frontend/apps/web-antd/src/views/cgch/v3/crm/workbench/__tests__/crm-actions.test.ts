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

  it('preserves natureId on unrelated updates and sends explicit 0 sentinel when cleared', () => {
    const base = { id: 103, name: 'Buyer Co', ownerUserId: 7, natureId: 12 };
    expect(buildSafeCustomerPayload(base, { remark: 'note' }).natureId).toBe(12);
    expect(buildSafeCustomerPayload(base, { natureId: null }).natureId).toBe(0);
    expect(buildSafeCustomerPayload(base, { natureId: 18 }).natureId).toBe(18);
  });
});
