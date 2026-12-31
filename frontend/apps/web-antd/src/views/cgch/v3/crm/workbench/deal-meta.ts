/**
 * 外贸 B2B 客户管道核心元数据引擎：
 * 1. 七步标准销售管道（新询盘 → 明确需求 → 已报价 → 寄样测款 → 升单跟进 → 已成交 → 复购维护）+ 暂缓/流失归档态
 * 2. 外贸多币种金额格式化与美金折算汇总（默认 USD $）
 * 3. 买家国家国旗与实时当地时区日夜状态（☀️ 上班中 / 🌆 傍晚 / 🌙 深夜）
 * 4. 4 格「📌 商务黑板」结构化编码与解析（持久化于服务端客户 remark 字段，零迁移成本且天然供 AI 读取）
 * 5. 阶段停滞老化（Stage Aging）、首响 SLA 预警与下一步建议引擎
 */
import dayjs from 'dayjs';

export type CurrencyCode = 'CNY' | 'EUR' | 'GBP' | 'USD';

export interface PipelineStageMeta {
  agingDays: number;
  bg: string;
  color: string;
  defaultAction: string;
  icon: string;
  label: string;
  short: string;
  value: number;
}

export const PIPELINE_STAGES: PipelineStageMeta[] = [
  {
    value: 1,
    label: '新询盘',
    short: '新询盘',
    color: '#007AFF',
    bg: '#E8F2FF',
    icon: 'lucide:sparkles',
    agingDays: 2,
    defaultAction: '首轮回复与发目录',
  },
  {
    value: 7,
    label: '明确需求',
    short: '明确需求',
    color: '#0EA5E9',
    bg: '#E6F6FE',
    icon: 'lucide:clipboard-list',
    agingDays: 3,
    defaultAction: '确认品名、数量与交付要求',
  },
  {
    value: 2,
    label: '已报价',
    short: '已报价',
    color: '#FF9500',
    bg: '#FFF4E0',
    icon: 'lucide:file-spreadsheet',
    agingDays: 7,
    defaultAction: '跟进报价反馈',
  },
  {
    value: 3,
    label: '寄样测款',
    short: '寄样',
    color: '#AF52DE',
    bg: '#F5EBFC',
    icon: 'lucide:package-check',
    agingDays: 10,
    defaultAction: '跟进样品签收测款',
  },
  {
    value: 4,
    label: '升单跟进',
    short: '升单',
    color: '#5856D6',
    bg: '#EDEDFC',
    icon: 'lucide:handshake',
    agingDays: 7,
    defaultAction: '敲定大货条款与定金',
  },
  {
    value: 5,
    label: '已成交',
    short: '成交',
    color: '#248A3D',
    bg: '#EAF9EE',
    icon: 'lucide:circle-check-big',
    agingDays: 30,
    defaultAction: '同步交期与收尾款',
  },
  {
    value: 6,
    label: '复购维护',
    short: '复购',
    color: '#0D9488',
    bg: '#E6F9F6',
    icon: 'lucide:repeat',
    agingDays: 45,
    defaultAction: '新品推介与返单关怀',
  },
];

/** 获取阶段在漏斗中的先后序号（0..6），用于进度条与下一阶段推进，避免 stage=7 数值比较错乱 */
export function getStageOrder(stage?: number | null): number {
  const idx = PIPELINE_STAGES.findIndex((s) => s.value === stage);
  return idx >= 0 ? idx : 0;
}

/** 获取当前阶段的下一阶段元数据（已是最后一个阶段返回 null） */
export function getNextStageMeta(stage?: number | null, dealStatus?: boolean): PipelineStageMeta | null {
  const cur = getStageMeta(stage, dealStatus).value;
  const idx = PIPELINE_STAGES.findIndex((s) => s.value === cur);
  if (idx < 0 || idx + 1 >= PIPELINE_STAGES.length) return null;
  return PIPELINE_STAGES[idx + 1] ?? null;
}

export const LOST_REASONS = [
  '目标价差距较大',
  'MOQ 起订量不匹配',
  '交期或认证暂不满足',
  '买家采购计划推迟',
  '已选其他供应商',
  '多次跟进暂无回音',
];

export const CURRENCIES: {
  code: CurrencyCode;
  label: string;
  rateToUsd: number;
  symbol: string;
}[] = [
  { code: 'USD', symbol: '$', label: 'USD ($)', rateToUsd: 1 },
  { code: 'EUR', symbol: '€', label: 'EUR (€)', rateToUsd: 1.08 },
  { code: 'GBP', symbol: '£', label: 'GBP (£)', rateToUsd: 1.27 },
  { code: 'CNY', symbol: '¥', label: 'RMB (¥)', rateToUsd: 0.14 },
];

export function getStageMeta(stage?: number | null, dealStatus?: boolean): PipelineStageMeta {
  const normalized = stage || (dealStatus ? 5 : 1);
  return PIPELINE_STAGES.find((s) => s.value === normalized) ?? PIPELINE_STAGES[0]!;
}

export function currencySymbol(code?: CurrencyCode | string): string {
  return CURRENCIES.find((c) => c.code === code)?.symbol ?? '$';
}

export function formatDealMoney(
  amount?: number | null,
  currency: CurrencyCode | string = 'USD',
): string {
  if (amount === undefined || amount === null || Number.isNaN(Number(amount))) {
    return '';
  }
  const n = Number(amount);
  const sym = currencySymbol(currency);
  return `${sym}${n.toLocaleString('en-US', {
    minimumFractionDigits: 0,
    maximumFractionDigits: n % 1 === 0 ? 0 : 2,
  })}`;
}

export function toUsdAmount(
  amount?: number | null,
  currency: CurrencyCode | string = 'USD',
): number {
  if (!amount || Number.isNaN(Number(amount))) return 0;
  const rate = CURRENCIES.find((c) => c.code === currency)?.rateToUsd ?? 1;
  return Math.round(Number(amount) * rate);
}

/**
 * 把后端按币种分组的金额（如 { USD: 123, CNY: 100 }）统一折算为 USD 汇总。
 * 工作台阶段栏 / 预估总金额使用，与单卡片 toUsdAmount 同口径。
 */
export function sumAmountsToUsd(
  amounts?: null | Record<string, number>,
): number {
  if (!amounts) return 0;
  let total = 0;
  for (const [currency, amount] of Object.entries(amounts)) {
    total += toUsdAmount(Number(amount) || 0, currency);
  }
  return total;
}

/** AI 初筛报告（结论 + 分类 + 判断依据 + 跟进建议） */
export interface ScreeningReport {
  category?: string;
  reason?: string;
  suggestion?: string;
  verdict: 'inquiry' | 'spam' | 'uncertain';
}

/** 核心交易备忘 + 归档/防撞单结构 */
export interface DealBoard {
  amount?: number;
  archived?: boolean;
  clearedNextTime?: string;
  collisionHint?: string;
  currency: CurrencyCode;
  lostReason?: string;
  note: string;
  productQty: string;
  quoteTerms: string;
  sampleInfo: string;
  screeningReport?: ScreeningReport;
  screeningTag?: 'inquiry' | 'spam' | 'uncertain';
}

const BOARD_PREFIX = '[商务黑板]';
const SCREENING_REPORT_PREFIX = '[AI初筛报告]';

/**
 * 从客户/线索 remark 中无损解析出「4 格商务黑板」与普通备注。
 * 同时兼容后端自动建档生成的「需求：xxx，数量 yyy」及「[同企防撞单]」标记。
 */
export function parseDealBoard(rawRemark?: null | string): DealBoard {
  const board: DealBoard = {
    currency: 'USD',
    amount: undefined,
    productQty: '',
    quoteTerms: '',
    sampleInfo: '',
    archived: false,
    lostReason: '',
    note: '',
  };
  if (!rawRemark) return board;

  const lines = rawRemark.split(/\r?\n/);
  const keptLines: string[] = [];

  for (const rawLine of lines) {
    const line = rawLine.trim();
    if (line.startsWith(BOARD_PREFIX)) {
      const body = line.slice(BOARD_PREFIX.length).trim();
      for (const seg of body.split('|')) {
        const idx = seg.indexOf(':');
        if (idx <= 0) continue;
        const k = seg.slice(0, idx).trim();
        const v = seg.slice(idx + 1).trim();
        if (!v) continue;
        if (k === '预估' || k === '金额') {
          const m = v.match(/^(USD|EUR|GBP|CNY)?\s*([\d.]+)$/i);
          if (m) {
            if (m[1]) board.currency = m[1].toUpperCase() as CurrencyCode;
            board.amount = Number(m[2]);
          }
        } else if (k === '币种' && ['CNY', 'EUR', 'GBP', 'USD'].includes(v.toUpperCase())) {
          board.currency = v.toUpperCase() as CurrencyCode;
        } else if (k === '产品') {
          board.productQty = v;
        } else if (k === '报价') {
          board.quoteTerms = v;
        } else if (k === '样品') {
          board.sampleInfo = v;
        } else if (k === '归档') {
          board.archived = v === '1' || v === 'true' || v.startsWith('暂缓');
          const rm = v.match(/暂缓\((.+)\)/);
          if (rm?.[1]) board.lostReason = rm[1];
        } else if (k === '原因') {
          board.lostReason = v;
        } else if (k === '免提醒') {
          board.clearedNextTime = v;
        }
      }
      continue;
    }

    if (line.startsWith(SCREENING_REPORT_PREFIX)) {
      const body = line.slice(SCREENING_REPORT_PREFIX.length).trim();
      const report: ScreeningReport = { verdict: 'uncertain' };
      for (const seg of body.split('|')) {
        const idx = seg.indexOf(':');
        if (idx <= 0) continue;
        const k = seg.slice(0, idx).trim();
        const v = seg.slice(idx + 1).trim();
        if (!v) continue;
        if (k === '结论') {
          if (v.includes('询盘') || v.includes('明确')) {
            report.verdict = 'inquiry';
          } else if (v.includes('推销') || v.includes('营销') || v.includes('垃圾')) {
            report.verdict = 'spam';
          } else {
            report.verdict = 'uncertain';
          }
        } else if (k === '分类') {
          report.category = v;
        } else if (k === '依据') {
          report.reason = v;
        } else if (k === '建议') {
          report.suggestion = v;
        }
      }
      board.screeningReport = report;
      board.screeningTag = report.verdict;
      continue;
    }

    if (line.includes('[AI初筛:疑似推销]')) {
      board.screeningTag = 'spam';
    } else if (line.includes('[AI初筛:待确认意向]')) {
      board.screeningTag = 'uncertain';
    }

    if (line.startsWith('[同企防撞单]')) {
      board.collisionHint = line.replace('[同企防撞单]', '').trim();
      continue;
    }

    // 兼容历史自动建档行：「需求：吹风机，数量 500 pcs」
    if (!board.productQty && line.startsWith('需求：')) {
      board.productQty = line
        .replace(/^需求：/, '')
        .replace(/，数量\s*/, ' · ')
        .trim();
    }

    keptLines.push(rawLine);
  }

  board.note = keptLines
    .join('\n')
    .replace(/\[AI初筛:[^\]]+\]\s*/g, '')
    .trim();

  return board;
}

const cleanToken = (s?: string) =>
  (s || '').replaceAll('|', '/').replaceAll(/\r?\n/g, ' ').trim();

/** 将 4 格商务黑板与自由备注序列化回可读字符串，存入服务端 remark 字段 */
export function serializeDealBoard(board: Partial<DealBoard>, existingCollision?: string): string {
  const segs: string[] = [];
  const cur = board.currency || 'USD';
  if (board.amount !== undefined && board.amount !== null && !Number.isNaN(Number(board.amount)) && Number(board.amount) > 0) {
    segs.push(`预估:${cur} ${Number(board.amount)}`);
  } else if (cur !== 'USD') {
    segs.push(`币种:${cur}`);
  }
  if (cleanToken(board.productQty)) segs.push(`产品:${cleanToken(board.productQty)}`);
  if (cleanToken(board.quoteTerms)) segs.push(`报价:${cleanToken(board.quoteTerms)}`);
  if (cleanToken(board.sampleInfo)) segs.push(`样品:${cleanToken(board.sampleInfo)}`);
  if (board.archived) {
    const reason = cleanToken(board.lostReason);
    segs.push(`归档:${reason ? `暂缓(${reason})` : '暂缓'}`);
  }
  if (cleanToken(board.clearedNextTime)) {
    segs.push(`免提醒:${cleanToken(board.clearedNextTime)}`);
  }

  const out: string[] = [];
  if (segs.length) {
    out.push(`${BOARD_PREFIX} ${segs.join(' | ')}`);
  }
  const collision = cleanToken(board.collisionHint ?? existingCollision);
  if (collision) {
    out.push(`[同企防撞单] ${collision}`);
  }
  if (board.note?.trim()) {
    out.push(board.note.trim());
  }
  return out.join('\n').slice(0, 980);
}

/** ISO 二字国家码转 Emoji 国旗 */
export function countryFlag(code?: null | string): string {
  if (!code || code.length !== 2) return '🌐';
  const upper = code.toUpperCase();
  if (!/^[A-Z]{2}$/.test(upper)) return '🌐';
  return String.fromCodePoint(
    0x1f1e6 + upper.charCodeAt(0) - 65,
    0x1f1e6 + upper.charCodeAt(1) - 65,
  );
}

/** 主要外贸伙伴国家 → 代表商业时区映射 */
const COUNTRY_TIMEZONES: Record<string, string> = {
  US: 'America/New_York',
  CA: 'America/Toronto',
  MX: 'America/Mexico_City',
  BR: 'America/Sao_Paulo',
  AR: 'America/Argentina/Buenos_Aires',
  CL: 'America/Santiago',
  CO: 'America/Bogota',
  PE: 'America/Lima',
  GB: 'Europe/London',
  IE: 'Europe/Dublin',
  PT: 'Europe/Lisbon',
  DE: 'Europe/Berlin',
  FR: 'Europe/Paris',
  IT: 'Europe/Rome',
  ES: 'Europe/Madrid',
  NL: 'Europe/Amsterdam',
  BE: 'Europe/Brussels',
  CH: 'Europe/Zurich',
  AT: 'Europe/Vienna',
  PL: 'Europe/Warsaw',
  CZ: 'Europe/Prague',
  SE: 'Europe/Stockholm',
  NO: 'Europe/Oslo',
  DK: 'Europe/Copenhagen',
  FI: 'Europe/Helsinki',
  GR: 'Europe/Athens',
  TR: 'Europe/Istanbul',
  RU: 'Europe/Moscow',
  UA: 'Europe/Kyiv',
  RO: 'Europe/Bucharest',
  HU: 'Europe/Budapest',
  AE: 'Asia/Dubai',
  SA: 'Asia/Riyadh',
  QA: 'Asia/Qatar',
  KW: 'Asia/Kuwait',
  IL: 'Asia/Jerusalem',
  EG: 'Africa/Cairo',
  MA: 'Africa/Casablanca',
  ZA: 'Africa/Johannesburg',
  NG: 'Africa/Lagos',
  KE: 'Africa/Nairobi',
  GH: 'Africa/Accra',
  IN: 'Asia/Kolkata',
  PK: 'Asia/Karachi',
  BD: 'Asia/Dhaka',
  LK: 'Asia/Colombo',
  SG: 'Asia/Singapore',
  MY: 'Asia/Kuala_Lumpur',
  TH: 'Asia/Bangkok',
  VN: 'Asia/Ho_Chi_Minh',
  ID: 'Asia/Jakarta',
  PH: 'Asia/Manila',
  JP: 'Asia/Tokyo',
  KR: 'Asia/Seoul',
  CN: 'Asia/Shanghai',
  HK: 'Asia/Hong_Kong',
  TW: 'Asia/Taipei',
  AU: 'Australia/Sydney',
  NZ: 'Pacific/Auckland',
};

export interface BuyerLocalClock {
  icon: string;
  label: string;
  period: 'day' | 'eve' | 'night';
  time: string;
}

/** 计算买家所在国当前当地时间及是否处于工作黄金联系窗口 */
export function getBuyerLocalClock(
  countryCode?: null | string,
  now = new Date(),
): BuyerLocalClock | undefined {
  if (!countryCode) return undefined;
  const tz = COUNTRY_TIMEZONES[countryCode.toUpperCase()];
  if (!tz) return undefined;
  try {
    const parts = new Intl.DateTimeFormat('en-GB', {
      timeZone: tz,
      hour: '2-digit',
      minute: '2-digit',
      hour12: false,
    }).formatToParts(now);
    const hh = Number(parts.find((p) => p.type === 'hour')?.value ?? 0);
    const mm = parts.find((p) => p.type === 'minute')?.value ?? '00';
    const time = `${String(hh).padStart(2, '0')}:${mm}`;
    if (hh >= 8 && hh < 18) {
      return { time, period: 'day', icon: '☀️', label: '当地工作时段' };
    }
    if (hh >= 18 && hh < 22) {
      return { time, period: 'eve', icon: '🌆', label: '当地傍晚' };
    }
    return { time, period: 'night', icon: '🌙', label: '当地深夜' };
  } catch {
    return undefined;
  }
}

export interface CustomerHealth {
  awaitingFirstReply: boolean;
  dueToday: boolean;
  idleDays: number;
  nextLabel: string;
  nextTone: 'amber' | 'blue' | 'gray' | 'green' | 'red';
  overdueDays: number;
  stagnant: boolean;
  waitHours: number;
}

/** 综合诊断单个客户的跟进提醒状态（仅输出直观可理解的到期/预约/公海提醒） */
export function analyzeCustomerHealth(
  row: any,
  board?: DealBoard,
): CustomerHealth {
  const now = dayjs();

  if (board?.archived) {
    return {
      overdueDays: 0,
      dueToday: false,
      awaitingFirstReply: false,
      waitHours: 0,
      idleDays: 0,
      stagnant: false,
      nextLabel: board.lostReason ? `已暂缓 · ${board.lostReason}` : '已暂缓归档',
      nextTone: 'gray',
    };
  }

  const rawNext = row?.contactNextTime;
  const isCleared =
    Boolean(board?.clearedNextTime) &&
    Boolean(rawNext) &&
    dayjs(rawNext).isValid() &&
    dayjs(rawNext).format('YYYY-MM-DD') === board?.clearedNextTime;
  const effectiveNext = isCleared ? null : rawNext;

  let overdueDays = 0;
  let dueToday = false;
  if (effectiveNext) {
    const next = dayjs(effectiveNext);
    if (next.isValid()) {
      if (next.isBefore(now, 'day')) {
        overdueDays = Math.max(1, now.startOf('day').diff(next.startOf('day'), 'day'));
      } else if (next.isSame(now, 'day')) {
        dueToday = true;
      }
    }
  }

  const lastTouch = row?.contactLastTime || row?.updateTime || row?.createTime;
  const idleDays = lastTouch && dayjs(lastTouch).isValid()
    ? Math.max(0, now.diff(dayjs(lastTouch), 'day'))
    : 0;

  // 只展示用户能直观理解的真实提醒（已逾期 / 今日待跟进 / 快掉公海 / 已预约下次联系日期），不再输出“待首响”“首轮回复与发目录”等让人困惑的口号
  if (overdueDays > 0) {
    return {
      overdueDays,
      dueToday: false,
      awaitingFirstReply: false,
      waitHours: 0,
      idleDays,
      stagnant: false,
      nextLabel: `逾期 ${overdueDays} 天未跟进`,
      nextTone: 'red',
    };
  }
  if (dueToday) {
    return {
      overdueDays: 0,
      dueToday: true,
      awaitingFirstReply: false,
      waitHours: 0,
      idleDays,
      stagnant: false,
      nextLabel: '今天需跟进',
      nextTone: 'amber',
    };
  }
  if (
    row?.poolDay !== undefined &&
    row?.poolDay !== null &&
    row.poolDay <= 3 &&
    !row?.dealStatus &&
    !row?.lockStatus
  ) {
    return {
      overdueDays: 0,
      dueToday: false,
      awaitingFirstReply: false,
      waitHours: 0,
      idleDays,
      stagnant: false,
      nextLabel: `剩 ${row.poolDay} 天掉公海`,
      nextTone: 'amber',
    };
  }
  if (effectiveNext && dayjs(effectiveNext).isValid()) {
    return {
      overdueDays: 0,
      dueToday: false,
      awaitingFirstReply: false,
      waitHours: 0,
      idleDays,
      stagnant: false,
      nextLabel: `${dayjs(effectiveNext).format('MM-DD')} 跟进`,
      nextTone: 'blue',
    };
  }
  return {
    overdueDays: 0,
    dueToday: false,
    awaitingFirstReply: false,
    waitHours: 0,
    idleDays,
    stagnant: false,
    nextLabel: '',
    nextTone: 'gray',
  };
}

/** 从近期沟通消息与摘要中智能抓取报价条款、金额、数量与快递单号线索（用于抽屉一键提取） */
export function extractDealHintsFromTexts(texts: string[]): Partial<DealBoard> {
  const joined = texts.filter(Boolean).join('\n');
  if (!joined.trim()) return {};
  const hints: Partial<DealBoard> = {};

  // 提取贸易术语与价格，例如 FOB Shenzhen $18.5 / EXW USD 12.00
  const termMatch = joined.match(
    /\b(FOB|CIF|EXW|DDP|CFR)\s*[A-Za-z\s]{0,16}?(?:USD|\$|EUR|€)?\s*\d+(?:\.\d+)?/i,
  );
  if (termMatch) {
    hints.quoteTerms = termMatch[0].trim();
  }

  // 提取较大金额作为预估单值，或单价×数量
  const moneyMatches = [
    ...joined.matchAll(/(?:\$|USD\s*)(\d{1,3}(?:,\d{3})+|\d{3,7})(?:\.\d{1,2})?/gi),
  ];
  if (moneyMatches.length > 0) {
    const nums = moneyMatches
      .map((m) => Number((m[1] || '').replaceAll(',', '')))
      .filter((n) => n >= 100 && n <= 10_000_000);
    if (nums.length) {
      hints.currency = 'USD';
      hints.amount = Math.max(...nums);
    }
  }

  // 提取采购数量，例如 2000 pcs / 500 units / 1000 sets
  const qtyMatch = joined.match(
    /\b(\d{1,3}(?:,\d{3})*|\d+)\s*(pcs|pieces|units|sets|cartons|boxes|kg|tons)\b/i,
  );
  if (qtyMatch) {
    hints.productQty = qtyMatch[0].trim();
  }

  // 提取国际快递与样品信息
  const expressMatch = joined.match(
    /\b(DHL|FedEx|UPS|TNT|SF Express|顺丰)[\s:#-]*([A-Z0-9]{8,22})?/i,
  );
  if (expressMatch) {
    hints.sampleInfo = expressMatch[0].trim();
  } else if (/\bsample\b|样品|寄样|打样/i.test(joined)) {
    hints.sampleInfo = '沟通中提及寄样/测款需求';
  }

  return hints;
}

/** 提取企业邮箱域名（忽略常见个人免费邮箱），用于前端同企业撞单提示 */
const COMMON_FREE_DOMAINS = new Set([
  'gmail.com',
  'googlemail.com',
  'yahoo.com',
  'hotmail.com',
  'outlook.com',
  'live.com',
  'icloud.com',
  'aol.com',
  'qq.com',
  '163.com',
  '126.com',
  'foxmail.com',
  'proton.me',
  'protonmail.com',
  'mail.ru',
  'yandex.com',
]);

export function corporateDomain(email?: null | string, website?: null | string): string | undefined {
  if (email && email.includes('@')) {
    const d = email.split('@')[1]?.toLowerCase().trim();
    if (d && !COMMON_FREE_DOMAINS.has(d) && !/^(yahoo|hotmail|outlook|live)\./.test(d)) {
      return d;
    }
  }
  if (website) {
    const clean = website
      .toLowerCase()
      .replace(/^https?:\/\//, '')
      .replace(/^www\./, '')
      .split('/')[0]
      ?.trim();
    if (clean && clean.includes('.') && !COMMON_FREE_DOMAINS.has(clean)) {
      return clean;
    }
  }
  return undefined;
}

/** 国际电话区号 → ISO 3166-1 二字国家码（与后端 LeadInference 对齐） */
const CALLING_CODE_TO_COUNTRY: Record<string, string> = {
  '1': 'US',
  '7': 'RU',
  '20': 'EG',
  '27': 'ZA',
  '30': 'GR',
  '31': 'NL',
  '32': 'BE',
  '33': 'FR',
  '34': 'ES',
  '36': 'HU',
  '39': 'IT',
  '40': 'RO',
  '41': 'CH',
  '43': 'AT',
  '44': 'GB',
  '45': 'DK',
  '46': 'SE',
  '47': 'NO',
  '48': 'PL',
  '49': 'DE',
  '51': 'PE',
  '52': 'MX',
  '54': 'AR',
  '55': 'BR',
  '56': 'CL',
  '57': 'CO',
  '60': 'MY',
  '61': 'AU',
  '62': 'ID',
  '63': 'PH',
  '64': 'NZ',
  '65': 'SG',
  '66': 'TH',
  '81': 'JP',
  '82': 'KR',
  '84': 'VN',
  '86': 'CN',
  '90': 'TR',
  '91': 'IN',
  '92': 'PK',
  '94': 'LK',
  '212': 'MA',
  '233': 'GH',
  '234': 'NG',
  '254': 'KE',
  '351': 'PT',
  '353': 'IE',
  '358': 'FI',
  '380': 'UA',
  '420': 'CZ',
  '852': 'HK',
  '880': 'BD',
  '886': 'TW',
  '965': 'KW',
  '966': 'SA',
  '971': 'AE',
  '972': 'IL',
  '974': 'QA',
};

const COUNTRY_NAME_ALIASES: Record<string, string> = {
  usa: 'US',
  'united states': 'US',
  'united states of america': 'US',
  america: 'US',
  美国: 'US',
  canada: 'CA',
  加拿大: 'CA',
  mexico: 'MX',
  墨西哥: 'MX',
  brazil: 'BR',
  巴西: 'BR',
  uk: 'GB',
  'united kingdom': 'GB',
  england: 'GB',
  britain: 'GB',
  英国: 'GB',
  germany: 'DE',
  deutschland: 'DE',
  德国: 'DE',
  france: 'FR',
  法国: 'FR',
  italy: 'IT',
  意大利: 'IT',
  spain: 'ES',
  西班牙: 'ES',
  netherlands: 'NL',
  holland: 'NL',
  荷兰: 'NL',
  poland: 'PL',
  波兰: 'PL',
  russia: 'RU',
  俄罗斯: 'RU',
  turkey: 'TR',
  'türkiye': 'TR',
  土耳其: 'TR',
  uae: 'AE',
  'united arab emirates': 'AE',
  dubai: 'AE',
  阿联酋: 'AE',
  'saudi arabia': 'SA',
  saudi: 'SA',
  沙特: 'SA',
  沙特阿拉伯: 'SA',
  india: 'IN',
  印度: 'IN',
  pakistan: 'PK',
  巴基斯坦: 'PK',
  bangladesh: 'BD',
  孟加拉: 'BD',
  indonesia: 'ID',
  印尼: 'ID',
  印度尼西亚: 'ID',
  vietnam: 'VN',
  'viet nam': 'VN',
  越南: 'VN',
  thailand: 'TH',
  泰国: 'TH',
  malaysia: 'MY',
  马来西亚: 'MY',
  philippines: 'PH',
  菲律宾: 'PH',
  singapore: 'SG',
  新加坡: 'SG',
  japan: 'JP',
  日本: 'JP',
  korea: 'KR',
  'south korea': 'KR',
  韩国: 'KR',
  australia: 'AU',
  澳大利亚: 'AU',
  'new zealand': 'NZ',
  新西兰: 'NZ',
  'south africa': 'ZA',
  南非: 'ZA',
  nigeria: 'NG',
  尼日利亚: 'NG',
  kenya: 'KE',
  肯尼亚: 'KE',
  egypt: 'EG',
  埃及: 'EG',
  chile: 'CL',
  智利: 'CL',
  colombia: 'CO',
  哥伦比亚: 'CO',
  peru: 'PE',
  秘鲁: 'PE',
  argentina: 'AR',
  阿根廷: 'AR',
  israel: 'IL',
  以色列: 'IL',
  ukraine: 'UA',
  乌克兰: 'UA',
};

const EMAIL_TLD_COUNTRY: Record<string, string> = {
  uk: 'GB',
  de: 'DE',
  fr: 'FR',
  it: 'IT',
  es: 'ES',
  nl: 'NL',
  be: 'BE',
  ch: 'CH',
  at: 'AT',
  se: 'SE',
  no: 'NO',
  dk: 'DK',
  fi: 'FI',
  pl: 'PL',
  cz: 'CZ',
  pt: 'PT',
  ru: 'RU',
  ua: 'UA',
  tr: 'TR',
  ae: 'AE',
  sa: 'SA',
  il: 'IL',
  in: 'IN',
  pk: 'PK',
  jp: 'JP',
  kr: 'KR',
  sg: 'SG',
  my: 'MY',
  th: 'TH',
  vn: 'VN',
  id: 'ID',
  ph: 'PH',
  au: 'AU',
  nz: 'NZ',
  br: 'BR',
  mx: 'MX',
  ar: 'AR',
  cl: 'CL',
  co: 'CO',
  za: 'ZA',
  ca: 'CA',
  hk: 'HK',
  tw: 'TW',
};

/** 从含国家码的电话或 WhatsApp 号码推断二字国家码 */
export function countryFromPhoneDigits(raw?: null | string): string | undefined {
  if (!raw) return undefined;
  const digits = raw.replaceAll(/\D/g, '');
  if (digits.length < 7) return undefined;
  for (const len of [3, 2, 1]) {
    if (digits.length > len) {
      const code = CALLING_CODE_TO_COUNTRY[digits.slice(0, len)];
      if (code) return code;
    }
  }
  return undefined;
}

/** 将国家英文名/中文名/二字码统一归一为大写二字码 */
export function normalizeCountryInput(raw?: null | string): string | undefined {
  if (!raw) return undefined;
  const clean = raw.trim().replace(/[()（）].*$/, '').trim();
  if (/^[a-z]{2}$/i.test(clean)) {
    const upper = clean.toUpperCase();
    if (COUNTRY_TIMEZONES[upper]) return upper;
  }
  return COUNTRY_NAME_ALIASES[clean.toLowerCase()];
}

/** 从邮箱后缀推断国家码（如 .de -> DE、.co.uk -> GB） */
export function countryFromEmailTld(email?: null | string): string | undefined {
  if (!email || !email.includes('@')) return undefined;
  const domain = email.split('@')[1]?.toLowerCase().trim();
  if (!domain || !domain.includes('.')) return undefined;
  const tld = domain.slice(domain.lastIndexOf('.') + 1);
  return EMAIL_TLD_COUNTRY[tld];
}

export interface StructuredChatLead {
  company?: string;
  countryCode?: string;
  email?: string;
  name?: string;
  phone?: string;
  product?: string;
  quantity?: string;
  requirements?: string;
}

/** 从买家消息正文中解析结构化留资表单（如 Full Name / Country / Email / WhatsApp Number / Product of Interest / Purchase Quantity） */
export function extractStructuredLeadFromChat(rawText?: null | string): StructuredChatLead {
  if (!rawText?.trim()) return {};
  const pickLine = (pattern: RegExp) => {
    const m = rawText.match(pattern);
    return m?.[1]?.trim() || undefined;
  };
  const name = pickLine(
    /^\s*(?:buyer(?:'s)? name|contact(?: person| name)?|full name|your name|name|全名|联系人|姓名)\s*[:：]\s*(.+?)\s*$/im,
  );
  const company = pickLine(
    /^\s*(?:company(?: name)?|organization|business name|公司(?:名称)?|企业名称)\s*[:：]\s*(.+?)\s*$/im,
  );
  const countryRaw = pickLine(
    /^\s*(?:country(?:\/region)?|region|location|国家(?:\/地区)?|地区)\s*[:：]\s*(.+?)\s*$/im,
  );
  const emailRaw = pickLine(
    /^\s*(?:e-?mail(?: address)?|邮箱|电子邮件)\s*[:：]\s*(.+?)\s*$/im,
  );
  const emailMatch = (emailRaw || rawText).match(
    /[A-Z0-9._%+-]+@[A-Z0-9.-]+\.[A-Z]{2,}/i,
  );
  const email = emailMatch?.[0]?.toLowerCase();
  const phoneRaw = pickLine(
    /^\s*(?:phone(?: number)?|tel(?:ephone)?|mobile(?: number)?|whatsapp(?: number| no\.?|号码)?|whatsapp号码|电话|手机)\s*[:：]\s*(.+?)\s*$/im,
  );
  let phone: string | undefined;
  if (phoneRaw) {
    const d = phoneRaw.replaceAll(/[^0-9+]/g, '');
    if (d.replace('+', '').length >= 7) {
      phone = d.startsWith('+') ? d : `+${d}`;
    }
  }
  const product = pickLine(
    /^\s*(?:product(?: of interest| name| interested)?|interested product|item|subject of inquiry|感兴趣的产品|意向产品|产品(?:名称)?|商品)\s*[:：]\s*(.+?)\s*$/im,
  );
  const quantity = pickLine(
    /^\s*(?:(?:purchase |order |target |estimated )?quantity|qty|采购数量|采购量|订单数量|数量)\s*[:：]\s*(.+?)\s*$/im,
  );
  const requirements = pickLine(
    /^\s*(?:(?:purchase |order |custom )?requirements?|inquiry(?: content)?|采购要求|定制要求|询盘内容|需求)\s*[:：]\s*(.+?)\s*$/im,
  );
  const countryCode =
    normalizeCountryInput(countryRaw) ||
    countryFromPhoneDigits(phone) ||
    countryFromEmailTld(email);

  return {
    name,
    company,
    countryCode,
    email,
    phone,
    product,
    quantity,
    requirements,
  };
}

export interface SuggestedFollowUpDate {
  dateStr: string;
  label: string;
  timestamp: number;
}

const EN_WEEKDAYS: Record<string, { idx: number; zh: string }> = {
  sunday: { idx: 0, zh: '周日' },
  sun: { idx: 0, zh: '周日' },
  monday: { idx: 1, zh: '周一' },
  mon: { idx: 1, zh: '周一' },
  tuesday: { idx: 2, zh: '周二' },
  tue: { idx: 2, zh: '周二' },
  tues: { idx: 2, zh: '周二' },
  wednesday: { idx: 3, zh: '周三' },
  wed: { idx: 3, zh: '周三' },
  thursday: { idx: 4, zh: '周四' },
  thu: { idx: 4, zh: '周四' },
  thur: { idx: 4, zh: '周四' },
  thurs: { idx: 4, zh: '周四' },
  friday: { idx: 5, zh: '周五' },
  fri: { idx: 5, zh: '周五' },
  saturday: { idx: 6, zh: '周六' },
  sat: { idx: 6, zh: '周六' },
};

const ZH_WEEKDAYS: Record<string, number> = {
  一: 1,
  二: 2,
  三: 3,
  四: 4,
  五: 5,
  六: 6,
  日: 0,
  天: 0,
};

const EN_NUM_WORDS: Record<string, number> = {
  one: 1,
  two: 2,
  three: 3,
  four: 4,
  five: 5,
  six: 6,
  seven: 7,
  ten: 10,
};

/**
 * 2.0 零点击时间识别器：从买家来信中识别约定跟进日期（如 next Monday / in 3 days / tomorrow / 下周二），
 * 供气泡下方轻提示一键设为下次跟进提醒。
 */
export function detectSuggestedFollowUpDate(
  rawText?: null | string,
  baseTime?: Date | number | string,
): SuggestedFollowUpDate | undefined {
  if (!rawText?.trim()) return undefined;
  const text = rawText.trim();
  const base = baseTime && dayjs(baseTime).isValid() ? dayjs(baseTime) : dayjs();

  const build = (target: dayjs.Dayjs, desc: string): SuggestedFollowUpDate => {
    const atTen = target.hour(10).minute(0).second(0).millisecond(0);
    return {
      dateStr: atTen.format('YYYY-MM-DD'),
      label: `${desc} (${atTen.format('MM-DD')})`,
      timestamp: atTen.valueOf(),
    };
  };

  // 1. 英文星期：next Monday / this Friday / on Tuesday
  const enWeekMatch = text.match(
    /\b(next|this|on)\s+(monday|mon|tuesday|tues?|wednesday|wed|thursday|thurs?|thu|friday|fri|saturday|sat|sunday|sun)\b/i,
  );
  if (enWeekMatch) {
    const prefix = enWeekMatch[1]!.toLowerCase();
    const wk = EN_WEEKDAYS[enWeekMatch[2]!.toLowerCase()];
    if (wk) {
      let diff = (wk.idx - base.day() + 7) % 7;
      if (diff === 0) diff = 7;
      if (prefix === 'next' && diff < 3) diff += 7;
      return build(base.add(diff, 'day'), prefix === 'next' ? `下${wk.zh}` : wk.zh);
    }
  }

  // 2. 中文星期：下周一 / 这周五 / 本周三
  const zhWeekMatch = text.match(/(下周|本周|这周|周|星期)([一二三四五六日天])/);
  if (zhWeekMatch) {
    const prefix = zhWeekMatch[1]!;
    const idx = ZH_WEEKDAYS[zhWeekMatch[2]!];
    if (idx !== undefined) {
      let diff = (idx - base.day() + 7) % 7;
      if (diff === 0) diff = 7;
      if (prefix === '下周' && diff < 3) diff += 7;
      return build(base.add(diff, 'day'), `${prefix.startsWith('下') ? '下周' : '周'}${zhWeekMatch[2]}`);
    }
  }

  // 3. in X days / weeks 或 X天后 / 周后（注意排除发货交期 within two weeks 等我方/订单交期短语）
  const enRelMatch = text.match(
    /\b(?:in|after)\s+(\d{1,2}|one|two|three|four|five|six|seven|ten)\s+(days?|weeks?)\b/i,
  );
  if (enRelMatch) {
    const rawNum = enRelMatch[1]!.toLowerCase();
    const n = EN_NUM_WORDS[rawNum] ?? Number(rawNum);
    const isWeek = enRelMatch[2]!.toLowerCase().startsWith('week');
    if (n > 0 && n <= 60) {
      const days = isWeek ? n * 7 : n;
      return build(base.add(days, 'day'), isWeek ? `${n} 周后` : `${n} 天后`);
    }
  }

  const zhRelMatch = text.match(/(\d{1,2}|[两三四五七])\s*(天|日|周|星期)(?:之?后|以?后)/);
  if (zhRelMatch) {
    const zhNumMap: Record<string, number> = { 两: 2, 三: 3, 四: 4, 五: 5, 七: 7 };
    const n = zhNumMap[zhRelMatch[1]!] ?? Number(zhRelMatch[1]);
    const isWeek = zhRelMatch[2] === '周' || zhRelMatch[2] === '星期';
    if (n > 0 && n <= 60) {
      const days = isWeek ? n * 7 : n;
      return build(base.add(days, 'day'), isWeek ? `${n} 周后` : `${n} 天后`);
    }
  }

  // 4. next week / 下周
  if (/\bnext\s+week\b/i.test(text) || /下个?星期|下周(?!([一二三四五六日天]))/.test(text)) {
    const daysToMon = ((1 - base.day() + 7) % 7) || 7;
    const add = daysToMon < 3 ? daysToMon + 7 : daysToMon;
    return build(base.add(add, 'day'), '下周一');
  }

  // 5. day after tomorrow / 后天
  if (/\bday\s+after\s+tomorrow\b/i.test(text) || /后天/.test(text)) {
    return build(base.add(2, 'day'), '后天');
  }

  // 6. tomorrow / 明天
  if (/\b(tomorrow|tmrw)\b/i.test(text) || /明天|明日/.test(text)) {
    return build(base.add(1, 'day'), '明天');
  }

  // 7. next month / 下个月
  if (/\bnext\s+month\b/i.test(text) || /下个?月/.test(text)) {
    return build(base.add(30, 'day'), '下月');
  }

  return undefined;
}
