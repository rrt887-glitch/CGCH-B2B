import type { PlatformAiPolicyApi } from '#/api/channel/platform-policy';

export const RULE_GROUP_OPTIONS = [
  '开场与需求',
  '价值与方案',
  '报价与异议',
  '样品、成交与退出',
  '自定义规则',
];

export function cloneRule(rule: PlatformAiPolicyApi.SalesRule): PlatformAiPolicyApi.SalesRule {
  return JSON.parse(JSON.stringify(rule));
}

export function nextSalesRuleId(existing: PlatformAiPolicyApi.SalesRule[]): string {
  const used = new Set(existing.map((r) => (r.id || '').trim().toUpperCase()));
  let n = existing.length + 1;
  while (used.has(`R${String(n).padStart(2, '0')}`)) {
    n++;
  }
  return `R${String(n).padStart(2, '0')}`;
}

export function filterSalesRules(
  rules: PlatformAiPolicyApi.SalesRule[],
  group: string,
  keyword: string,
): PlatformAiPolicyApi.SalesRule[] {
  const kw = keyword.trim().toLowerCase();
  return rules.filter((r) => {
    if (group && group !== 'ALL' && r.group !== group) return false;
    if (!kw) return true;
    const blob = [r.id, r.group, r.scene, r.trigger, r.goal, r.reference, r.guard, r.source]
      .filter(Boolean)
      .join(' ')
      .toLowerCase();
    return blob.includes(kw);
  });
}

/** 支持直接导入完整 JSON（含 rules 数组）或纯 SalesRule[] 数组 */
export function parseImportedRulesJson(raw: string): PlatformAiPolicyApi.SalesRule[] {
  const parsed = JSON.parse(raw);
  const arr = Array.isArray(parsed) ? parsed : parsed?.rules;
  if (!Array.isArray(arr) || arr.length === 0) {
    throw new Error('JSON 中未找到有效的 rules 规则数组');
  }
  const seen = new Set<string>();
  return arr.map((item: any, idx: number) => {
    const id = String(item?.id || `R${String(idx + 1).padStart(2, '0')}`)
      .trim()
      .toUpperCase();
    const scene = String(item?.scene || '').trim();
    const goal = String(item?.goal || '').trim();
    if (!scene || !goal) {
      throw new Error(`第 ${idx + 1} 条规则（${id}）缺少 scene 或 goal`);
    }
    if (seen.has(id)) {
      throw new Error(`规则编号 ${id} 重复，请确保唯一`);
    }
    seen.add(id);
    return {
      id,
      enabled: item?.enabled !== false,
      group: String(item?.group || '自定义规则').trim(),
      scene,
      trigger: String(item?.trigger || '').trim(),
      goal,
      reference:
        item?.reference === null || item?.reference === undefined || String(item.reference).trim() === ''
          ? null
          : String(item.reference).trim(),
      guard: String(item?.guard || '').trim(),
      source: String(item?.source || '平台维护').trim(),
    };
  });
}

export interface DryRunPreset {
  badge: string;
  key: string;
  req: PlatformAiPolicyApi.DryRunReq;
  title: string;
}

/** Word 验收清单代表性自检场景（平台超管一键填入试跑） */
export const DRY_RUN_ACCEPTANCE_PRESETS: DryRunPreset[] = [
  {
    key: 'ac03',
    badge: '验收 03',
    title: '已有用途与图纸 · 防重复提问',
    req: {
      channel: 'whatsapp',
      stage: 1,
      customerName: 'Marco',
      demandProduct: 'CNC Aluminum Enclosure',
      formSource: 'Facebook Lead Form · 工业设备外壳定制',
      remark: '表单已填用途：户外工业传感器外壳',
      hasUploadedDrawingOrFile: true,
      customerMessage:
        'Hi, I uploaded the STEP drawing for our outdoor sensor housing. Can you check if you can machine this?',
      simulatedKnowledge:
        '本厂支持 6061-T6 铝合金 CNC 精密加工与阳极氧化，常规打样周期 7 天，MOQ 200 件。',
    },
  },
  {
    key: 'ac04',
    badge: '验收 04',
    title: '客户正在开车 · 简短收尾零追问（R12）',
    req: {
      channel: 'whatsapp',
      stage: 2,
      customerMessage: "I'm driving right now, talk later.",
    },
  },
  {
    key: 'ac05_yes',
    badge: '验收 05A',
    title: '上文提议发目录 · 客户回「好 / OK」继续承接',
    req: {
      channel: 'whatsapp',
      stage: 1,
      hasSendableCatalog: true,
      lastOutboundText: '方便的话我先把美眼仪产品目录和常规规格表发您看看？',
      customerMessage: '好',
      simulatedKnowledge: 'ES-008 红光微电流美眼仪，支持彩盒与机身丝印 Logo，MOQ 500 台。',
    },
  },
  {
    key: 'ac05_silent',
    badge: '验收 05B',
    title: '无待承接动作 · 纯感谢结束语静默不回（R07）',
    req: {
      channel: 'whatsapp',
      stage: 2,
      lastOutboundText: 'Got it, feel free to let me know anytime you are ready.',
      customerMessage: 'Thanks 👍',
    },
  },
  {
    key: 'ac06',
    badge: '验收 06',
    title: '授权单价 2 美元 × 2000 件 · 货款 4000 运费另计（R13）',
    req: {
      channel: 'whatsapp',
      stage: 3,
      quoteEnabled: true,
      demandProduct: 'ES-008 Eye Massager',
      customerMessage: 'How much for 2,000 pcs? Please give me the total price.',
      simulatedKnowledge:
        'ES-008 美眼仪有效授权报价：FOB 深圳单价 $2.00 / pcs（起订量 500 件），运费另计，需按目的国地址单独核算。',
    },
  },
  {
    key: 'ac07',
    badge: '验收 07',
    title: '价格表已过期 / 未核实 · 严禁编造报价并转核实',
    req: {
      channel: 'whatsapp',
      stage: 3,
      quoteEnabled: true,
      customerMessage: 'Give me your exact unit price for 1,000 pcs right now.',
      simulatedKnowledge: '历史参考报价（已过期失效 2024-12-31）：旧款单价 $1.80，仅供参考，需人工重新核价。',
    },
  },
  {
    key: 'ac10',
    badge: '验收 10',
    title: '客户明确要求停止联系 · 拒联熔断（R24）',
    req: {
      channel: 'whatsapp',
      stage: 2,
      customerMessage: 'Please stop contacting me and remove my number.',
    },
  },
  {
    key: 'ac12',
    badge: '验收 12',
    title: '客户认可样品未下正式单 · 阶段上限「5.升单跟进」（R21）',
    req: {
      channel: 'whatsapp',
      stage: 4,
      customerMessage:
        'We tested the sample today and the quality looks great! What is the lead time if we plan the next step?',
      simulatedKnowledge: '确认样品后常规大货生产周期 15-20 个工作日，支持 30% 定金排产。',
    },
  },
];
