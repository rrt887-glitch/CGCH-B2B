import { requestClient } from '#/api/request';

/** SocialAPI.ai：官方 Meta 托管连接器（Facebook Page 私信，零安装） */
export interface SocialApiConnectResult {
  authUrl: string;
}

/** 发起连接（facebook / instagram），返回官方授权地址 */
export function connectSocialApi(platform: 'facebook' | 'instagram' | 'tiktok' = 'facebook') {
  return requestClient.post<SocialApiConnectResult>('/channel/socialapi/connect', null, {
    params: { platform },
  });
}
