import { requestClient } from '#/api/request';

export namespace QuickReplyApi {
  export interface Attachment {
    name: string;
    url: string;
    size?: number;
    mimeType?: string;
  }

  export interface Category {
    id?: number;
    name: string;
    description?: string;
    sort?: number;
    count?: number;
    creator?: string;
  }

  export interface CategorySummary {
    categories: Category[];
    totalCount: number;
    uncategorizedCount: number;
  }

  export interface Item {
    id?: number;
    /** 所属分类编号；为空表示「未分类」 */
    categoryId?: null | number;
    /** enterprise 全员可用（管理员维护）、personal 仅自己 */
    scope: 'enterprise' | 'personal';
    ownerUserId?: number;
    title: string;
    /** 可含 {name}：发送时替换成客户称呼 */
    content: string;
    /** 配套附件（选填，可多个） */
    attachments?: Attachment[];
    sort?: number;
    useCount?: number;
  }

  export interface ListQuery {
    categoryId?: number;
    uncategorized?: boolean;
    keyword?: string;
  }
}

export const getQuickReplyCategories = () =>
  requestClient.get<QuickReplyApi.CategorySummary>(
    '/channel/quick-reply/category/list',
  );

export const saveQuickReplyCategory = (data: QuickReplyApi.Category) =>
  requestClient.post<number>('/channel/quick-reply/category/save', data);

export const deleteQuickReplyCategory = (id: number) =>
  requestClient.delete('/channel/quick-reply/category/delete', {
    params: { id },
  });

export const moveQuickReplyCategory = (
  ids: number[],
  categoryId?: null | number,
) =>
  requestClient.put<boolean>('/channel/quick-reply/move-category', {
    ids,
    categoryId: categoryId ?? null,
  });

export const uploadQuickReplyAttachment = (file: File) =>
  requestClient.upload<QuickReplyApi.Attachment>(
    '/channel/quick-reply/upload-attachment',
    { file },
  );

export const getQuickReplies = (
  query?: QuickReplyApi.ListQuery | string,
) => {
  const params: QuickReplyApi.ListQuery =
    typeof query === 'string' ? { keyword: query } : (query ?? {});
  return requestClient.get<QuickReplyApi.Item[]>('/channel/quick-reply/list', {
    params,
  });
};

export const saveQuickReply = (data: QuickReplyApi.Item) =>
  requestClient.post<number>('/channel/quick-reply/save', data);

export const deleteQuickReply = (id: number) =>
  requestClient.delete(`/channel/quick-reply/delete?id=${id}`);

export const markQuickReplyUsed = (id: number) =>
  requestClient.post(`/channel/quick-reply/used?id=${id}`);

export interface AiExtractQuickReplyResult {
  categoryId?: null | number;
  replacedContent: string;
  title: string;
  variables: Array<{ label: string; original: string; placeholder: string }>;
}

export const aiExtractQuickReply = (data: {
  companyName?: string;
  context?: string;
  customerName?: string;
  productName?: string;
  text: string;
}) =>
  requestClient.post<AiExtractQuickReplyResult>(
    '/channel/quick-reply/ai-extract',
    data,
  );
