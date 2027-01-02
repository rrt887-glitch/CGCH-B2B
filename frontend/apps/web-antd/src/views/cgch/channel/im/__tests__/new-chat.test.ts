import { describe, expect, it } from 'vitest';

import {
  dialCodeForCountry,
  fullInternationalPhone,
  isValidNewChatPhone,
  normalizeNewChatPhone,
  pickConversationTitle,
  splitNewChatPhone,
  validateInternationalNewChatPhone,
  validateNewChatPhone,
} from '../new-chat';

/** 与 index.vue 的 COUNTRY_CODES 保持一致 */
const COUNTRY_CODES = [
  '+86', '+852', '+853', '+886', '+1', '+44', '+971', '+966', '+974', '+965',
  '+973', '+968', '+962', '+961', '+972', '+90', '+20', '+27', '+234', '+254',
  '+256', '+255', '+233', '+212', '+213', '+216', '+91', '+92', '+880', '+94',
  '+65', '+60', '+62', '+66', '+84', '+63', '+95', '+855', '+81', '+82', '+61',
  '+64', '+7', '+49', '+33', '+39', '+34', '+31', '+32', '+48', '+55', '+52',
  '+54', '+56', '+57', '+51',
];

describe('发起新对话号码规范化', () => {
  it('区号 + 本地号码拼接成国际号码', () => {
    expect(normalizeNewChatPhone('+86', '18675095407')).toBe('8618675095407');
    expect(normalizeNewChatPhone('+1', '(415) 555-0100')).toBe('14155550100');
  });

  it('用户输入完整国际号码（+ 或 00 开头）时不再重复拼区号', () => {
    expect(normalizeNewChatPhone('+86', '+86 186-7509-5407')).toBe(
      '8618675095407',
    );
    expect(normalizeNewChatPhone('+86', '0086 18675095407')).toBe(
      '8618675095407',
    );
    expect(normalizeNewChatPhone('+1', '+44 20 7946 0958')).toBe('442079460958');
  });

  it('空号码返回空串；长度校验 8~15 位', () => {
    expect(normalizeNewChatPhone('+86', '   ')).toBe('');
    expect(isValidNewChatPhone('8618675095407')).toBe(true);
    expect(isValidNewChatPhone('1234567')).toBe(false);
    expect(isValidNewChatPhone('1234567890123456')).toBe(false);
  });

  it('未关联 CRM 客户时展示完整国际号码（带 +）', () => {
    expect(fullInternationalPhone('8618675095407')).toBe('+8618675095407');
    expect(fullInternationalPhone(undefined)).toBe('');
  });
});

describe('客户资料快捷联系：按客户国家推断区号', () => {
  it('常见国家二字码映射到国际区号，未知/空返回空串', () => {
    expect(dialCodeForCountry('US')).toBe('+1');
    expect(dialCodeForCountry('ca')).toBe('+1');
    expect(dialCodeForCountry('MX')).toBe('+52');
    expect(dialCodeForCountry('GB')).toBe('+44');
    expect(dialCodeForCountry('KZ')).toBe('+7');
    expect(dialCodeForCountry('')).toBe('');
    expect(dialCodeForCountry('ZZ')).toBe('');
    expect(dialCodeForCountry(undefined)).toBe('');
  });

  it('美国客户号码未带 + 时按 +1 拆分，不再沿用上次残留的 +86', () => {
    const parts = splitNewChatPhone(
      '14155550100',
      COUNTRY_CODES,
      dialCodeForCountry('US'),
    );
    expect(parts).toEqual({ country: '+1', phone: '4155550100' });
  });

  it('美国客户本地 10 位号码按 +1 视为本地号', () => {
    const parts = splitNewChatPhone(
      '4155550100',
      COUNTRY_CODES,
      dialCodeForCountry('US'),
    );
    expect(parts).toEqual({ country: '+1', phone: '4155550100' });
  });
});

describe('新建/展示会话的展示名规则', () => {
  it('已关联 CRM 客户：优先展示客户名称（不是 WhatsApp 昵称）', () => {
    expect(
      pickConversationTitle(
        {
          customerName: 'Acme Trading LLC',
          profileName: 'Eric chan',
          waId: '8618675095407',
        },
        'fallback',
      ),
    ).toBe('Acme Trading LLC');
  });

  it('未关联 CRM 客户：默认展示完整国际电话号码', () => {
    expect(
      pickConversationTitle(
        { customerName: '', profileName: 'Eric chan', waId: '8618675095407' },
        'fallback',
      ),
    ).toBe('+8618675095407');
  });

  it('备注名优先于客户名称；群聊展示群名', () => {
    expect(
      pickConversationTitle(
        {
          customerName: 'Acme Trading LLC',
          remarkName: '迪拜灯具大客户',
          waId: '8618675095407',
        },
        'fallback',
      ),
    ).toBe('迪拜灯具大客户');
    expect(
      pickConversationTitle(
        { group: true, profileName: '迪拜灯具客户群', waId: '123@g.us' },
        'fallback',
      ),
    ).toBe('迪拜灯具客户群');
  });

  it('非 WhatsApp 渠道不把平台内部编号当成电话号码', () => {
    expect(
      pickConversationTitle(
        {
          customerName: '',
          platform: 'instagram',
          profileName: '',
          waId: '17841400000000000',
        },
        'Instagram 用户',
      ),
    ).toBe('Instagram 用户');
  });

  it('隐藏号码联系人等无号码场景走兜底', () => {
    expect(
      pickConversationTitle(
        { profileName: 'Eric', waId: '123456789@lid' },
        '隐藏号码联系人 ·6789',
      ),
    ).toBe('隐藏号码联系人 ·6789');
  });
});

describe('发起新对话的号码格式校验', () => {
  it('区号 + 本地号码：规整为纯数字国际号码并返回 E.164', () => {
    const cn = validateNewChatPhone('+86', '18675095407', COUNTRY_CODES);
    expect(cn).toMatchObject({
      ok: true,
      digits: '8618675095407',
      e164: '+8618675095407',
      error: '',
      country: '+86',
    });
    const us = validateNewChatPhone('+1', '(415) 555-0100', COUNTRY_CODES);
    expect(us).toMatchObject({ ok: true, digits: '14155550100', country: '+1' });
  });

  it('直接输入 + / 00 国际号码：按最长匹配识别区号，不受所选区号影响', () => {
    expect(
      validateNewChatPhone('+86', '+852 9123 4567', COUNTRY_CODES),
    ).toMatchObject({ ok: true, digits: '85291234567', country: '+852' });
    expect(
      validateNewChatPhone('+86', '+971 50 123 4567', COUNTRY_CODES),
    ).toMatchObject({ ok: true, digits: '971501234567', country: '+971' });
    expect(
      validateNewChatPhone('+86', '0086 186-7509-5407', COUNTRY_CODES),
    ).toMatchObject({ ok: true, digits: '8618675095407', country: '+86' });
    expect(
      validateNewChatPhone('+1', '+44 20 7946 0958', COUNTRY_CODES),
    ).toMatchObject({ ok: true, digits: '442079460958', country: '+44' });
  });

  it('区号必须来自支持列表；不支持的区号明确报错', () => {
    const selected = validateNewChatPhone('+999', '12345678', COUNTRY_CODES);
    expect(selected.ok).toBe(false);
    expect(selected.error).toContain('区号');
    const typed = validateNewChatPhone(
      '+86',
      '+999 1234 5678',
      COUNTRY_CODES,
    );
    expect(typed.ok).toBe(false);
    expect(typed.error).toContain('暂不支持该国家/地区区号');
  });

  it('号码只允许数字、空格、+、-、()，出现字母等字符直接报错', () => {
    const bad = validateNewChatPhone('+86', '186abc5407', COUNTRY_CODES);
    expect(bad.ok).toBe(false);
    expect(bad.error).toContain('只能包含数字');
  });

  it('含国家码总长须为 8~15 位；已收录国家再校验本地号码位数', () => {
    // 摩洛哥 +212 未收录本地位数表：只校验总长
    expect(validateNewChatPhone('+212', '12345678', COUNTRY_CODES).ok).toBe(true);
    expect(validateNewChatPhone('+212', '123456', COUNTRY_CODES).ok).toBe(true);
    expect(
      validateNewChatPhone('+212', '12345678901234567', COUNTRY_CODES).ok,
    ).toBe(false);
    // 中国手机号 11 位；把已含 +86 的完整号码填成本地号码（13 位）应被拦住
    expect(
      validateNewChatPhone('+86', '186750954071', COUNTRY_CODES).ok,
    ).toBe(false);
    expect(
      validateNewChatPhone('+86', '186750954071', COUNTRY_CODES).error,
    ).toContain('本地号码应为');
    // 中国固话本地 10 位也允许
    expect(validateNewChatPhone('+86', '1087654321', COUNTRY_CODES).ok).toBe(
      true,
    );
    // 空号码
    expect(validateNewChatPhone('+86', '   ', COUNTRY_CODES).error).toContain(
      '请先填写',
    );
  });

  it('模板直发只填完整国际号码：未带 + 时自动补 + 校验', () => {
    expect(
      validateInternationalNewChatPhone('14155550100', COUNTRY_CODES),
    ).toMatchObject({ ok: true, digits: '14155550100', country: '+1' });
    expect(
      validateInternationalNewChatPhone('+14155550100', COUNTRY_CODES).ok,
    ).toBe(true);
    // 本地号码（缺区号）不能通过
    expect(
      validateInternationalNewChatPhone('4155550100', COUNTRY_CODES).ok,
    ).toBe(false);
    expect(
      validateInternationalNewChatPhone('+86 186 7509 5407', COUNTRY_CODES).ok,
    ).toBe(true);
  });
});

describe('客户资料号码预填拆分（区号 + 本地号码）', () => {
  it('带 + / 00 的号码按最长匹配拆分', () => {
    expect(
      splitNewChatPhone('+86 186 7509 5407', COUNTRY_CODES, '+86'),
    ).toEqual({ country: '+86', phone: '18675095407' });
    expect(
      splitNewChatPhone('+971 50 123 4567', COUNTRY_CODES, '+86'),
    ).toEqual({ country: '+971', phone: '501234567' });
    expect(
      splitNewChatPhone('0044 20 7946 0958', COUNTRY_CODES, '+86'),
    ).toEqual({ country: '+44', phone: '2079460958' });
  });

  it('未带 + 的纯数字：两位及以上区号连写可识别；本地号码保留所选区号', () => {
    expect(
      splitNewChatPhone('8618675095407', COUNTRY_CODES, '+86'),
    ).toEqual({ country: '+86', phone: '18675095407' });
    expect(
      splitNewChatPhone('447900000901', COUNTRY_CODES, '+86'),
    ).toEqual({ country: '+44', phone: '7900000901' });
    // 中国本地手机号 186... 不能被误拆成 +1
    expect(
      splitNewChatPhone('18675095407', COUNTRY_CODES, '+86'),
    ).toEqual({ country: '+86', phone: '18675095407' });
    // 当前选 +1 时，141... 拆成 +1 + 10 位本地号
    expect(
      splitNewChatPhone('14155550100', COUNTRY_CODES, '+1'),
    ).toEqual({ country: '+1', phone: '4155550100' });
  });

  it('解析不出时把整串原始输入交给用户确认；空串原样返回', () => {
    expect(
      splitNewChatPhone('+999 1234 5678', COUNTRY_CODES, '+86'),
    ).toEqual({ country: '', phone: '+999 1234 5678' });
    expect(splitNewChatPhone('', COUNTRY_CODES, '+86')).toEqual({
      country: '',
      phone: '',
    });
  });
});
