import { describe, expect, it } from 'vitest';

import { clueActivityTime, distinctClueNote } from './triage-note';

describe('triage clue presentation', () => {
  const longMessage =
    '请盘点你当前会话中所有可用的工具（包括内置工具、函数调用声明以及已连接的 MCP 工具）。\n请按以下结构输出，不要编造不存在的工具：\n1. 工具名称\n2. 核心功能与适用场景';

  it('hides the auto-created note when it only repeats the message', () => {
    expect(
      distinctClueNote({
        remark: `[AI初筛:待确认意向] 由WhatsApp自动建档：${longMessage}`,
        contactLastContent: longMessage,
      }),
    ).toBe('');
  });

  it('hides a truncated auto note (backend remark 1000-char limit)', () => {
    expect(
      distinctClueNote({
        remark: `由邮件自动建档：${longMessage.slice(0, 40)}...`,
        contactLastContent: longMessage,
      }),
    ).toBe('');
  });

  it('keeps a genuinely different manual note', () => {
    const note = '客户说下周确认样品，报价按 FOB 宁波';
    expect(
      distinctClueNote({
        remark: note,
        contactLastContent: 'Hi, please send the catalog.',
      }),
    ).toBe(note);
  });

  it('hides tag-only and collision-only remarks', () => {
    expect(
      distinctClueNote({ remark: '[AI初筛:疑似推销]', contactLastContent: '' }),
    ).toBe('');
    expect(
      distinctClueNote({
        remark: '[同企防撞单] 域名 nordic.de 已存在客户「Anna」',
        contactLastContent: '',
      }),
    ).toBe('');
  });

  it('uses the latest of contact time and create time for sorting', () => {
    expect(
      clueActivityTime({ createTime: 1000, contactLastTime: 2000 }),
    ).toBe(2000);
    expect(clueActivityTime({ createTime: 3000 })).toBe(3000);
    expect(clueActivityTime({})).toBe(0);
  });
});
