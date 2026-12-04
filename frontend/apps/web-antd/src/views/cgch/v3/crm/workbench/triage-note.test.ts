import { describe, expect, it } from 'vitest';

import { parseDealBoard } from './deal-meta';
import {
  cleanTriagePreview,
  clueActivityTime,
  distinctClueNote,
} from './triage-note';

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

  it('parses structured AI screening report and hides it from raw note', () => {
    const remark = [
      '[商务黑板] 产品:LED美容仪 · 500 pcs',
      '[AI初筛报告] 结论:明确采购询盘 | 分类:明确采购询盘 | 依据:来自企业邮箱，明确询问500台OEM报价与交期 | 建议:建议尽快回复FOB报价单与产品目录',
      '由邮件自动建档：RFQ for 500 pcs LED beauty device',
    ].join('\n');
    const board = parseDealBoard(remark);
    expect(board.screeningTag).toBe('inquiry');
    expect(board.screeningReport).toEqual({
      verdict: 'inquiry',
      category: '明确采购询盘',
      reason: '来自企业邮箱，明确询问500台OEM报价与交期',
      suggestion: '建议尽快回复FOB报价单与产品目录',
    });
    expect(
      distinctClueNote({
        remark,
        contactLastContent: 'RFQ for 500 pcs LED beauty device',
      }),
    ).toBe('');
  });

  it('cleans numeric HTML entities and leaked CSS blocks from legacy previews', () => {
    expect(
      cleanTriagePreview('&#x5C0A;&#x656C;的用户 &amp; 伙伴'),
    ).toBe('尊敬的用户 & 伙伴');
    expect(
      cleanTriagePreview(
        '[AD]福利源源不断 | sup, sub{font-size:100% !important;} table, td{border-collapse:collapse; mso-table-lspace:0;} 立即领取',
      ),
    ).toBe('[AD]福利源源不断 | 立即领取');
  });

  it('uses the latest of contact time and create time for sorting', () => {
    expect(
      clueActivityTime({ createTime: 1000, contactLastTime: 2000 }),
    ).toBe(2000);
    expect(clueActivityTime({ createTime: 3000 })).toBe(3000);
    expect(clueActivityTime({})).toBe(0);
  });
});
