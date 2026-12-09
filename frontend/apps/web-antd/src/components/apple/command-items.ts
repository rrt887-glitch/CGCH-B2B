/**
 * 全局快捷跳转（⌘K）的条目表。
 *
 * 注意：`/v3/crm` 现在渲染的是 CRM 工作台（workbench），它只识别
 * tab = pipeline（客户跟进）/ pool（客户公海）/ order（成交订单）/ settings / agenda / salesmind。
 * 旧版页面（/v3/crm-legacy）的 customer / lead / business / customer-pool / dedup 等 key
 * 工作台不认，写了会「回车后还停在客户跟进看板」，所以这里必须用工作台的真实 key。
 * 「查重」不是独立页签，而是公海面板里的一个子视图：用 pool + view=dedup 深链。
 */
export interface CommandItem {
  group: string;
  icon: string;
  keywords: string;
  label: string;
  path: string;
  platformOnly?: boolean;
  query?: Record<string, string>;
}

export const COMMANDS: CommandItem[] = [
  { group: '工作', label: '今天 · 数据分析', icon: 'lucide:activity', path: '/v3/dashboard', keywords: 'dashboard today kanban 看板 首页 数据' },
  { group: '工作', label: '今天 · 经营分析', icon: 'lucide:bar-chart-3', path: '/v3/dashboard', query: { tab: 'business' }, keywords: 'business 经营 报表 业务员' },
  { group: '工作', label: '今天 · 客户概览', icon: 'lucide:users', path: '/v3/dashboard', query: { tab: 'customers' }, keywords: 'customer overview 客户 概览' },
  { group: '工作', label: '会话', icon: 'lucide:message-circle-more', path: '/v3/conversation', keywords: 'chat im whatsapp messenger instagram 聊天 消息' },
  { group: '工作', label: '邮件', icon: 'lucide:mail', path: '/v3/conversation', query: { channel: 'mail' }, keywords: 'email mail 邮箱 收件箱' },

  { group: '客户 CRM', label: '客户列表', icon: 'lucide:users', path: '/v3/crm', query: { tab: 'pipeline' }, keywords: 'crm customer 客户 客户列表 客户跟进 跟进 跟进看板 看板 追踪 pipeline' },
  { group: '客户 CRM', label: '线索列表', icon: 'lucide:user-plus', path: '/v3/crm', query: { tab: 'lead' }, keywords: 'lead 线索 线索列表' },
  { group: '客户 CRM', label: 'CRM 智枢', icon: 'lucide:sparkles', path: '/v3/crm', query: { tab: 'salesmind' }, keywords: 'claw 背调 唤醒 research wake' },
  { group: '客户 CRM', label: '跟进日程', icon: 'lucide:calendar', path: '/v3/crm', query: { tab: 'agenda' }, keywords: 'agenda schedule 日程 跟进提醒' },
  { group: '客户 CRM', label: '商机', icon: 'lucide:briefcase', path: '/v3/crm', query: { tab: 'business' }, keywords: 'deal pipeline 商机 看板' },
  { group: '客户 CRM', label: '订单管理', icon: 'lucide:file-text', path: '/v3/crm', query: { tab: 'order' }, keywords: 'order 订单 订单管理 成交 成交订单 订单记录' },
  { group: '客户 CRM', label: '邮件群发', icon: 'lucide:send', path: '/v3/crm', query: { tab: 'mail-batch' }, keywords: 'batch mail 群发 营销' },
  { group: '客户 CRM', label: '公海客户', icon: 'lucide:globe', path: '/v3/crm', query: { tab: 'pool' }, keywords: 'pool 公海 公海客户 客户公海 认领 回收' },
  { group: '客户 CRM', label: '客户查重', icon: 'lucide:search', path: '/v3/crm', query: { tab: 'pool', view: 'dedup' }, keywords: 'dedup 查重 去重 防撞单 撞单 碰单 客户查重' },
  { group: '客户 CRM', label: 'CRM 设置', icon: 'lucide:sliders-horizontal', path: '/v3/crm', query: { tab: 'settings' }, keywords: 'tag group 标签 分组 公海规则' },

  { group: 'AI 助手', label: '知识库', icon: 'lucide:book-open', path: '/v3/agent', query: { tab: 'knowledge' }, keywords: 'knowledge 知识库 资料 文档' },
  { group: 'AI 助手', label: '角色人设', icon: 'lucide:sparkles', path: '/v3/agent', query: { tab: 'persona' }, keywords: 'persona 人设 数字员工' },
  { group: 'AI 助手', label: '配技能', icon: 'lucide:zap', path: '/v3/agent', query: { tab: 'skills' }, keywords: 'skills 技能 报价 跟进' },
  { group: 'AI 助手', label: '教话术', icon: 'lucide:message-square', path: '/v3/agent', query: { tab: 'scripts' }, keywords: 'scripts faq 话术 开场白' },
  { group: 'AI 助手', label: '转人工', icon: 'lucide:user-round', path: '/v3/agent', query: { tab: 'handoff' }, keywords: 'handoff 转人工 黑名单 工作时间' },

  { group: '管理与设置', label: '渠道管理', icon: 'lucide:link', path: '/v3/channel', keywords: 'channel inbox whatsapp mail linkedin facebook 渠道 收件箱' },
  { group: '管理与设置', label: 'AI 接待设置', icon: 'lucide:settings', path: '/v3/settings', keywords: 'settings ai 大模型 回复模式' },
  { group: '管理与设置', label: '成员管理', icon: 'lucide:users', path: '/v3/settings', query: { tab: 'members' }, keywords: 'members team 成员 业务员' },
  { group: '管理与设置', label: '云盘文件', icon: 'lucide:folder', path: '/v3/settings', query: { tab: 'cloud' }, keywords: 'cloud files 云盘 文件' },
  { group: '管理与设置', label: '邮件模板', icon: 'lucide:mail', path: '/v3/settings', query: { tab: 'emailTemplates' }, keywords: 'template 邮件模板' },
  { group: '管理与设置', label: '话术库', icon: 'lucide:book-marked', path: '/v3/settings', query: { tab: 'quickReplies' }, keywords: 'script library quick reply 话术库 常用话术 快捷回复' },
  { group: '管理与设置', label: '消息分流设置', icon: 'lucide:git-branch', path: '/v3/settings', query: { tab: 'routing' }, keywords: 'routing 分流 分配规则' },
  { group: '管理与设置', label: '通知设置', icon: 'lucide:bell', path: '/v3/settings', query: { tab: 'notifications' }, keywords: 'notify 通知 提醒' },
  // 翻译是独立的设置页（设置 → 偏好 → 翻译设置），不能并到通知里，否则搜「翻译」点进去只有通知规则
  { group: '管理与设置', label: '翻译设置', icon: 'lucide:languages', path: '/v3/settings', query: { tab: 'translate' }, keywords: 'translate i18n 翻译 双语 中英' },
  { group: '管理与设置', label: '客户管理（平台）', icon: 'lucide:building-2', path: '/v3/platform/tenants', keywords: 'tenant platform 租户 开户', platformOnly: true },
  { group: '账户', label: '个人中心', icon: 'lucide:user-round', path: '/profile', keywords: 'profile password 个人中心 密码' },
];

/** 按关键词过滤（label / group / keywords 都不区分大小写） */
export function searchCommands(query: string, list: CommandItem[] = COMMANDS): CommandItem[] {
  const q = query.trim().toLowerCase();
  if (!q) return list;
  return list.filter((c) => `${c.label} ${c.group} ${c.keywords}`.toLowerCase().includes(q));
}
