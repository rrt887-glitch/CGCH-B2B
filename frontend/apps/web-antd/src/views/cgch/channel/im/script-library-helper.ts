import type { QuickReplyApi } from '#/api/channel/quick-reply';

export const MAX_SCRIPT_ATTACHMENTS = 5;
export const MAX_UPLOAD_ATTACHMENT_BYTES = 25 * 1024 * 1024;
const WA_IMAGE_MAX_BYTES = 5 * 1024 * 1024;
const WA_FILE_MAX_BYTES = 16 * 1024 * 1024;
const OTHER_CHANNEL_MAX_BYTES = 25 * 1024 * 1024;

const BLOCKED_EXTENSIONS = new Set([
  'bat',
  'cmd',
  'com',
  'exe',
  'jar',
  'js',
  'msi',
  'ps1',
  'scr',
  'sh',
  'vbs',
]);

export interface PendingComposeAttachment {
  uid: string;
  name: string;
  size?: number;
  mimeType?: string;
  /** 来自话术模板时已有服务端 URL；来自本地选择文件时带 File 对象 */
  url?: string;
  file?: File;
}

export interface ChannelAttachmentValidation {
  valid: boolean;
  summaryError?: string;
  invalidByUid: Record<string, string>;
}

export function formatFileSize(bytes?: number): string {
  if (bytes == null || Number.isNaN(bytes) || bytes <= 0) return '';
  if (bytes < 1024) return `${bytes} B`;
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`;
  return `${(bytes / (1024 * 1024)).toFixed(1)} MB`;
}

export function getFileExt(name?: string): string {
  if (!name) return '';
  const idx = name.lastIndexOf('.');
  return idx > -1 ? name.slice(idx + 1).trim().toLowerCase() : '';
}

export function fileBadgeMeta(name?: string, mimeType?: string) {
  const ext = getFileExt(name);
  const mime = (mimeType || '').toLowerCase();
  if (ext === 'pdf' || mime === 'application/pdf') {
    return {
      label: 'PDF',
      icon: 'lucide:file-text',
      bg: '#FEE2E2',
      color: '#DC2626',
    };
  }
  if (['doc', 'docx'].includes(ext) || mime.includes('word')) {
    return {
      label: 'DOC',
      icon: 'lucide:file-type',
      bg: '#DBEAFE',
      color: '#2563EB',
    };
  }
  if (
    ['csv', 'xls', 'xlsx'].includes(ext) ||
    mime.includes('spreadsheet') ||
    mime.includes('excel')
  ) {
    return {
      label: 'XLS',
      icon: 'lucide:file-spreadsheet',
      bg: '#DCFCE7',
      color: '#16A34A',
    };
  }
  if (['ppt', 'pptx'].includes(ext) || mime.includes('presentation')) {
    return {
      label: 'PPT',
      icon: 'lucide:presentation',
      bg: '#FFEDD5',
      color: '#EA580C',
    };
  }
  if (
    ['gif', 'jpeg', 'jpg', 'png', 'webp'].includes(ext) ||
    mime.startsWith('image/')
  ) {
    return {
      label: 'IMG',
      icon: 'lucide:image',
      bg: '#F3E8FF',
      color: '#7C3AED',
    };
  }
  if (['3gp', 'mov', 'mp4'].includes(ext) || mime.startsWith('video/')) {
    return {
      label: 'MP4',
      icon: 'lucide:film',
      bg: '#E0F2FE',
      color: '#0284C7',
    };
  }
  return {
    label: (ext || 'FILE').slice(0, 4).toUpperCase(),
    icon: 'lucide:paperclip',
    bg: '#F2F2F7',
    color: '#6E6E73',
  };
}

/**
 * 替换话术正文中的 {name} 客户称呼。
 * 若当前会话尚无客户姓名（例如纯号码陌生会话），自动消掉 "{name}" 及其紧邻的多余逗号/空格，避免出现 "您好，！"。
 */
export function renderScriptContent(
  content: string,
  customerName?: null | string,
): string {
  const raw = content || '';
  const name = (customerName || '').trim();
  if (!raw.includes('{name}')) return raw.trim();
  if (name) {
    return raw.replaceAll('{name}', name).trim();
  }
  return raw
    .replaceAll(/^\s*\{name\}\s*[，,]\s*/g, '')
    .replaceAll(/[，,]\s*\{name\}/g, '')
    .replaceAll(/\s*\{name\}/g, '')
    .trim();
}

export function toPendingAttachments(
  list?: QuickReplyApi.Attachment[],
): PendingComposeAttachment[] {
  if (!list?.length) return [];
  return list
    .filter((a) => a && a.url)
    .map((a, idx) => ({
      uid: `tpl-${idx}-${a.url}`,
      name: a.name || '附件',
      url: a.url,
      size: a.size,
      mimeType: a.mimeType,
    }));
}

function isWaStandardImage(att: PendingComposeAttachment): boolean {
  const mime = (att.mimeType || att.file?.type || '').toLowerCase();
  const ext = getFileExt(att.name);
  if (mime === 'image/jpeg' || mime === 'image/png') return true;
  if (!mime && (ext === 'jpg' || ext === 'jpeg' || ext === 'png')) return true;
  return false;
}

/**
 * 发送前按当前会话渠道能力做完整性预检。
 * 一旦存在渠道不支持的文件，指出具体文件名与原因，阻止先发出正文而漏发配套资料。
 */
export function validateAttachmentsForChannel(params: {
  attachments: PendingComposeAttachment[];
  authType?: string;
  platform?: string;
  windowOpen?: boolean;
}): ChannelAttachmentValidation {
  const {
    attachments,
    platform = 'whatsapp',
    authType,
    windowOpen = true,
  } = params;
  const invalidByUid: Record<string, string> = {};
  if (!attachments.length) {
    return { valid: true, invalidByUid };
  }

  if (platform !== 'web' && !windowOpen) {
    const reason = '当前会话超过 24 小时回复窗口，暂无法直接发送文件附件';
    for (const a of attachments) invalidByUid[a.uid] = reason;
    return {
      valid: false,
      summaryError: `${reason}（涉及文件：${attachments.map((x) => x.name).join('、')}）`,
      invalidByUid,
    };
  }

  let channelBlockReason = '';
  if (platform === 'instagram') {
    channelBlockReason = 'Instagram 私信渠道暂不支持发送文件附件';
  } else if (platform === 'youtube' || platform === 'tiktok') {
    channelBlockReason = '视频评论渠道仅支持回复文字，不支持发送文件附件';
  } else if (platform === 'messenger' && authType === 'socialapi') {
    channelBlockReason = '当前 Facebook 托管连接暂不支持发送文件附件';
  } else if (platform === 'linkedin' || platform === 'telegram') {
    channelBlockReason = '当前渠道暂不支持直接发送文件附件';
  }

  if (channelBlockReason) {
    for (const a of attachments) invalidByUid[a.uid] = channelBlockReason;
    return {
      valid: false,
      summaryError: `${channelBlockReason}，请先移除附件后再发送：${attachments.map((x) => `「${x.name}」`).join('、')}`,
      invalidByUid,
    };
  }

  const details: string[] = [];
  if (attachments.length > MAX_SCRIPT_ATTACHMENTS) {
    attachments.slice(MAX_SCRIPT_ATTACHMENTS).forEach((a) => {
      invalidByUid[a.uid] = `超出单次最多 ${MAX_SCRIPT_ATTACHMENTS} 个附件上限`;
    });
    details.push(
      `单次最多发送 ${MAX_SCRIPT_ATTACHMENTS} 个附件（当前共 ${attachments.length} 个）`,
    );
  }

  for (const att of attachments) {
    const ext = getFileExt(att.name);
    if (ext && BLOCKED_EXTENSIONS.has(ext)) {
      const r = `不支持发送 .${ext} 可执行或脚本文件`;
      invalidByUid[att.uid] = r;
      details.push(`「${att.name}」：${r}`);
      continue;
    }
    const size = att.size ?? att.file?.size ?? 0;
    if (size <= 0) continue;

    if (platform === 'whatsapp') {
      const isImg = isWaStandardImage(att);
      const limit = isImg ? WA_IMAGE_MAX_BYTES : WA_FILE_MAX_BYTES;
      if (size > limit) {
        const limitText = isImg ? '5MB（WhatsApp 图片上限）' : '16MB（WhatsApp 文件上限）';
        const r = `文件大小 ${formatFileSize(size)} 超过 ${limitText}`;
        invalidByUid[att.uid] = r;
        details.push(`「${att.name}」：${r}`);
      }
    } else if (size > OTHER_CHANNEL_MAX_BYTES) {
      const r = `文件大小 ${formatFileSize(size)} 超过当前渠道 25MB 上限`;
      invalidByUid[att.uid] = r;
      details.push(`「${att.name}」：${r}`);
    }
  }

  if (details.length > 0) {
    return {
      valid: false,
      summaryError: `以下附件暂无法在当前渠道发送，请移除或更换后再发送：${details.join('；')}`,
      invalidByUid,
    };
  }

  return { valid: true, invalidByUid };
}
