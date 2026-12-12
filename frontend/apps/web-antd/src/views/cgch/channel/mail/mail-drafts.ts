/**
 * 邮件回复草稿的暂存。
 *
 * 背景（线上问题）：
 * 1. 回复框原来是全局状态，切走邮件 / 回列表后重开同一封，回复被清空，也没有任何提醒；
 * 2. 「已采用的 AI 草稿」也是全局一个 id，在 A 邮件采用草稿后切到 B 手写发送，
 *    会把 A 的草稿误标成已采用。
 *
 * 所以按邮件 id 分开存，AI 草稿 id 跟着那封邮件一起存取。
 */

export interface MailReplyDraft<TFile = unknown> {
  files: TFile[];
  text: string;
  usedDraftId?: number;
}

const SHARED_STORAGE_KEY = 'cgch-mail-reply-drafts';

export interface MailDraftStore<TFile> {
  clear: (mailId: number) => void;
  drafts: Record<number, MailReplyDraft<TFile>>;
  has: (mailId: number) => boolean;
  stash: (mailId: number, draft: MailReplyDraft<TFile>) => void;
  take: (mailId: number) => MailReplyDraft<TFile>;
}

/**
 * 邮件回复草稿暂存。
 *
 * @param persist 是否持久化到 sessionStorage（嵌入「会话」页时组件会随切换重建，
 *                只有持久化才能保证未发送的回复不丢）
 */
export function createMailDraftStore<TFile>(persist = false): MailDraftStore<TFile> {
  let drafts: Record<number, MailReplyDraft<TFile>> = {};
  if (persist) {
    try {
      const raw = sessionStorage.getItem(SHARED_STORAGE_KEY);
      if (raw) {
        drafts = JSON.parse(raw) as Record<number, MailReplyDraft<TFile>>;
      }
    } catch {
      drafts = {};
    }
  }
  function persistNow() {
    if (!persist) return;
    try {
      sessionStorage.setItem(SHARED_STORAGE_KEY, JSON.stringify(drafts));
    } catch {
      // 存储不可用（隐私模式/超限）时退化为内存暂存，不影响功能
    }
  }

  /** 没有正文也没有附件时不要留空记录，否则恢复时会覆盖用户正在写的内容 */
  function stash(mailId: number, draft: MailReplyDraft<TFile>) {
    if (!draft.text.trim() && draft.files.length === 0) {
      delete drafts[mailId];
      persistNow();
      return;
    }
    drafts[mailId] = {
      files: [...draft.files],
      text: draft.text,
      usedDraftId: draft.usedDraftId,
    };
    persistNow();
  }

  /** 返回副本，调用方直接改回复框里的数组不会影响暂存内容 */
  function take(mailId: number): MailReplyDraft<TFile> {
    const d = drafts[mailId];
    if (!d) return { files: [], text: '', usedDraftId: undefined };
    return { files: [...d.files], text: d.text, usedDraftId: d.usedDraftId };
  }

  function has(mailId: number) {
    return !!drafts[mailId];
  }

  function clear(mailId: number) {
    delete drafts[mailId];
    persistNow();
  }

  return { clear, drafts, has, stash, take };
}

// ===== 写新邮件草稿（切换标签/离开页面后回来还能接着写） =====
const COMPOSE_STORAGE_KEY = 'cgch-mail-compose-draft';

export interface MailComposeDraft {
  accountId?: number;
  cc: string;
  html: string;
  subject: string;
  templateId?: number;
  text: string;
  to: string;
}

export function loadComposeDraft(): MailComposeDraft | undefined {
  try {
    const raw = sessionStorage.getItem(COMPOSE_STORAGE_KEY);
    if (!raw) return undefined;
    const d = JSON.parse(raw) as MailComposeDraft;
    return d && typeof d === 'object' ? d : undefined;
  } catch {
    return undefined;
  }
}

export function saveComposeDraft(draft: MailComposeDraft) {
  try {
    const hasContent = [draft.to, draft.cc, draft.subject, draft.text, draft.html]
      .some((v) => (v || '').trim());
    if (!hasContent) {
      sessionStorage.removeItem(COMPOSE_STORAGE_KEY);
    } else {
      sessionStorage.setItem(COMPOSE_STORAGE_KEY, JSON.stringify(draft));
    }
  } catch {
    // 存储不可用时静默：草稿功能失效但不影响写信
  }
}

export function clearComposeDraft() {
  try {
    sessionStorage.removeItem(COMPOSE_STORAGE_KEY);
  } catch {
    // ignore
  }
}

let sharedStore: MailDraftStore<any> | undefined;

/** 全局共享的邮件草稿仓库（跨组件重建仍保留，存入 sessionStorage） */
export function useSharedMailDraftStore<TFile>(): MailDraftStore<TFile> {
  if (!sharedStore) {
    sharedStore = createMailDraftStore<TFile>(true);
  }
  return sharedStore;
}
