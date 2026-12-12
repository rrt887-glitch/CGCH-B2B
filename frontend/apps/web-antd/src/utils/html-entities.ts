/**
 * HTML 实体解码（前端展示兜底）。
 *
 * 邮件摘要由后端在入库时清洗；但历史数据里可能残留 &nbsp; / &gt; 等实体，
 * 这类旧数据不会自动重算，所以在列表展示时再解码一次（新数据解码后无副作用）。
 */
const NAMED: Record<string, string> = {
  amp: '&',
  apos: "'",
  gt: '>',
  lt: '<',
  nbsp: ' ',
  quot: '"',
  rsquo: '’',
  lsquo: '‘',
  rdquo: '”',
  ldquo: '“',
  mdash: '—',
  ndash: '–',
  hellip: '…',
  zwj: '\u200D',
  zwnj: '\u200C',
  thinsp: ' ',
  ensp: ' ',
  emsp: ' ',
  eacute: 'é',
  egrave: 'è',
  uuml: 'ü',
  ouml: 'ö',
  auml: 'ä',
  szlig: 'ß',
};

export function decodeHtmlEntities(input?: null | string): string {
  const s = input ?? '';
  if (!s.includes('&')) return s;
  return s
    .replace(/&#x([0-9a-f]+);/gi, (_, hex: string) => {
      const cp = Number.parseInt(hex, 16);
      return Number.isFinite(cp) && cp > 0 && cp <= 0x10ffff
        ? String.fromCodePoint(cp)
        : _;
    })
    .replace(/&#(\d+);/g, (_, dec: string) => {
      const cp = Number.parseInt(dec, 10);
      return Number.isFinite(cp) && cp > 0 && cp <= 0x10ffff
        ? String.fromCodePoint(cp)
        : _;
    })
    .replace(/&([a-z][a-z\d]+);/gi, (whole, name: string) => {
      const v = NAMED[name.toLowerCase()];
      return v === undefined ? whole : v;
    });
}
