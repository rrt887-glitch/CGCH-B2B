import { describe, expect, it } from 'vitest';

import { COMMANDS, searchCommands } from '#/components/apple/command-items';

import {
  DRY_RUN_ACCEPTANCE_PRESETS,
  filterSalesRules,
  nextSalesRuleId,
  parseImportedRulesJson,
} from '../ai-policy-helpers';

describe('平台超管 · AI 出厂话术配置（V2.0 外贸工厂业务员）', () => {
  it('全局快捷指令（⌘K）中「AI 出厂话术配置」严格标记为 platformOnly，租户侧不可见', () => {
    const hit = searchCommands('出厂话术').find(
      (c) => c.path === '/v3/platform/ai-policy',
    );
    expect(hit).toBeTruthy();
    expect(hit?.platformOnly).toBe(true);

    const tenantVisible = COMMANDS.filter((c) => !c.platformOnly);
    expect(
      tenantVisible.some((c) => c.path === '/v3/platform/ai-policy'),
    ).toBe(false);
  });

  it('新增规则自动生成不冲突的递增 R 编号', () => {
    const existing = [
      { id: 'R01', group: '开场与需求', scene: '首轮', goal: '接住话题' },
      { id: 'R02', group: '开场与需求', scene: '目录', goal: '发资料' },
      { id: 'R04', group: '报价与异议', scene: '报价', goal: '核价' },
    ];
    expect(nextSalesRuleId(existing)).toBe('R05');
  });

  it('支持按分组与关键词组合筛选销售话术规则', () => {
    const rules = [
      {
        id: 'R12',
        group: '价值与方案',
        scene: '客户正在忙或开车',
        trigger: '客户表示开车、开会',
        goal: '简短收尾不追问',
      },
      {
        id: 'R13',
        group: '报价与异议',
        scene: '常规产品报价',
        trigger: '型号和数量已明确',
        goal: '给出授权单价、总价并注明运费另计',
      },
      {
        id: 'R24',
        group: '样品、成交与退出',
        scene: '明确无需求或停止联系',
        trigger: '客户要求不再联系',
        goal: '礼貌停止推进并拉黑',
      },
    ];
    expect(filterSalesRules(rules, '报价与异议', '')).toHaveLength(1);
    expect(filterSalesRules(rules, 'ALL', '开车')[0]?.id).toBe('R12');
    expect(filterSalesRules(rules, 'ALL', '运费另计')[0]?.id).toBe('R13');
  });

  it('JSON 导入兼容完整交付包结构与纯数组，并拦截重复编号或缺失必填项', () => {
    const fullPkg = JSON.stringify({
      version: '2.0',
      role: '外贸工厂业务员',
      rules: [
        {
          id: 'r01',
          group: '开场与需求',
          scene: '首轮寒暄',
          trigger: '只发你好',
          goal: '简短回应并引导说出需求',
          reference: '',
          guard: '不连珠炮提问',
        },
      ],
    });
    const parsed = parseImportedRulesJson(fullPkg);
    expect(parsed).toHaveLength(1);
    expect(parsed[0]?.id).toBe('R01');
    expect(parsed[0]?.enabled).toBe(true);
    expect(parsed[0]?.reference).toBeNull();

    expect(() =>
      parseImportedRulesJson(
        JSON.stringify([
          { id: 'R01', scene: 'A', goal: 'G1' },
          { id: 'r01', scene: 'B', goal: 'G2' },
        ]),
      ),
    ).toThrow(/重复/);

    expect(() =>
      parseImportedRulesJson(JSON.stringify([{ id: 'R01', scene: 'A', goal: '' }])),
    ).toThrow(/缺少/);
  });

  it('内置验收试跑预设完整覆盖防重复提问、开车忙线、好/OK承接、报价计算、过期拦截、拒联与样品阶段保护', () => {
    const keys = DRY_RUN_ACCEPTANCE_PRESETS.map((p) => p.key);
    expect(keys).toEqual(
      expect.arrayContaining([
        'ac03',
        'ac04',
        'ac05_yes',
        'ac05_silent',
        'ac06',
        'ac07',
        'ac10',
        'ac12',
      ]),
    );
  });
});
