import { describe, expect, it } from 'vitest';

import {
  fullInternationalPhone,
  isValidNewChatPhone,
  normalizeNewChatPhone,
  pickConversationTitle,
} from '../new-chat';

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
