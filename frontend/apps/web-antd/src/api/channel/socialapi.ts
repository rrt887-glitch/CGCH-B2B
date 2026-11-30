import { requestClient } from '#/api/request';

/** SocialAPI.ai：官方 Meta 托管连接器（Facebook Page 私信，零安装） */
export interface SocialApiConnectResult {
  authUrl: string;
}

/** 发起 Facebook Page 连接，返回 Facebook 官方授权地址 */
export function connectSocialApi() {
  return requestClient.post<SocialApiConnectResult>('/channel/socialapi/connect');
}
