/**
 * 该文件可自行根据业务逻辑进行调整
 */
import type { RequestClientOptions } from '@vben/request';

import { isTenantEnable, useAppConfig } from '@vben/hooks';
import { preferences } from '@vben/preferences';

import {
  isChannelRealtimeConnected,
  reconnectChannelRealtimeNow,
} from '#/utils/channel-realtime';
import {
  isServiceUnavailable,
  showServiceUnavailable,
} from '#/utils/service-fallback';
import {
  authenticateResponseInterceptor,
  defaultResponseInterceptor,
  errorMessageResponseInterceptor,
  RequestClient,
} from '@vben/request';
import { useAccessStore } from '@vben/stores';
import { createApiEncrypt } from '@vben/utils';

import { message } from 'ant-design-vue';

import { useAuthStore } from '#/store';

import { refreshTokenApi } from './core';

const { apiURL } = useAppConfig(import.meta.env, import.meta.env.PROD);
const tenantEnable = isTenantEnable();
const apiEncrypt = createApiEncrypt(import.meta.env);

const authSyncChannel =
  typeof BroadcastChannel === 'undefined'
    ? null
    : new BroadcastChannel('cgch-auth-sync');

if (authSyncChannel) {
  authSyncChannel.addEventListener('message', (event) => {
    const data = event.data as
      | { accessToken?: string; refreshToken?: string; type?: string }
      | undefined;
    if (
      data?.type !== 'token-refreshed' ||
      !data.accessToken ||
      !data.refreshToken
    ) {
      return;
    }
    try {
      const accessStore = useAccessStore();
      if (
        accessStore.refreshToken === data.refreshToken &&
        accessStore.accessToken !== data.accessToken
      ) {
        accessStore.setAccessToken(data.accessToken);
      }
    } catch {
      // Pinia 尚未初始化时忽略
    }
  });
}

function createRequestClient(baseURL: string, options?: RequestClientOptions) {
  const client = new RequestClient({
    ...options,
    baseURL,
  });

  let isReAuthenticating = false;

  /**
   * 重新认证逻辑
   */
  async function doReAuthenticate() {
    if (isReAuthenticating) {
      return;
    }
    isReAuthenticating = true;
    try {
      console.warn('Access token or refresh token is invalid or expired. ');
      const accessStore = useAccessStore();
      const authStore = useAuthStore();
      accessStore.setAccessToken(null);
      if (
        preferences.app.loginExpiredMode === 'modal' &&
        accessStore.isAccessChecked
      ) {
        accessStore.setLoginExpired(true);
      } else {
        await authStore.logout();
      }
    } finally {
      isReAuthenticating = false;
    }
  }

  /**
   * 刷新token逻辑
   */
  async function doRefreshToken() {
    const accessStore = useAccessStore();
    const refreshToken = accessStore.refreshToken as string;
    if (!refreshToken) {
      throw new Error('Refresh token is null!');
    }
    const resp = await refreshTokenApi(refreshToken);
    const newToken = resp?.data?.data?.accessToken;
    // add by 芋艿：这里一定要抛出 resp.data，从而触发 authenticateResponseInterceptor 中，刷新令牌失败！！！
    if (!newToken) {
      throw resp.data;
    }
    accessStore.setAccessToken(newToken);
    const newRefreshToken = resp?.data?.data?.refreshToken;
    if (newRefreshToken && newRefreshToken !== refreshToken) {
      accessStore.setRefreshToken(newRefreshToken);
    }
    const newTenantId = resp?.data?.data?.tenantId;
    if (newTenantId && !accessStore.tenantId) {
      accessStore.setTenantId(newTenantId);
    }
    authSyncChannel?.postMessage({
      accessToken: newToken,
      refreshToken: newRefreshToken || refreshToken,
      type: 'token-refreshed',
    });
    // 如果实时推送 WebSocket 因旧 token 过期已断线，拿到新 token 后立刻重连，不必等 30 秒退避
    if (!isChannelRealtimeConnected()) {
      reconnectChannelRealtimeNow();
    }
    return newToken;
  }

  function formatToken(token: null | string) {
    return token ? `Bearer ${token}` : null;
  }

  // 请求头处理
  client.addRequestInterceptor({
    fulfilled: async (config) => {
      const accessStore = useAccessStore();
      // 是否需要设置访问租户；该配置仅供前端请求拦截器使用，不作为请求头发送
      const isVisitTenant = config.headers.get('isVisitTenant') !== false;
      config.headers.delete('isVisitTenant');

      config.headers.Authorization = formatToken(accessStore.accessToken);
      config.headers['Accept-Language'] = preferences.app.locale;
      // 添加租户编号
      config.headers['tenant-id'] = tenantEnable
        ? accessStore.tenantId
        : undefined;
      // 只有登录时，才设置 visit-tenant-id 访问租户
      config.headers['visit-tenant-id'] =
        tenantEnable && isVisitTenant ? accessStore.visitTenantId : undefined;

      // 是否 API 加密
      if ((config.headers || {}).isEncrypt) {
        try {
          // 加密请求数据
          if (config.data) {
            config.data = apiEncrypt.encryptRequest(config.data);
            // 设置加密标识头
            config.headers[apiEncrypt.getEncryptHeader()] = 'true';
          }
        } catch (error) {
          console.error('请求数据加密失败:', error);
          throw error;
        }
      }
      return config;
    },
  });

  // API 解密响应拦截器
  client.addResponseInterceptor({
    fulfilled: (response) => {
      // 检查是否需要解密响应数据
      const encryptHeader = apiEncrypt.getEncryptHeader();
      const isEncryptResponse =
        response.headers[encryptHeader] === 'true' ||
        response.headers[encryptHeader.toLowerCase()] === 'true';
      if (isEncryptResponse && typeof response.data === 'string') {
        try {
          // 解密响应数据
          response.data = apiEncrypt.decryptResponse(response.data);
        } catch (error) {
          console.error('响应数据解密失败:', error);
          throw new Error(`响应数据解密失败: ${(error as Error).message}`, {
            cause: error,
          });
        }
      }
      return response;
    },
  });

  // add by 芋艿：对应 https://t.zsxq.com/SHqWw 反馈
  // 处理 Blob 响应中的业务错误（如 401）：后端把「账号未登录」包成 HTTP 200 + body {code: 401, msg: ...}，
  // download 强制 responseType: 'blob' 后被 axios 包成 application/json 的 Blob，defaultResponseInterceptor 走
  // responseReturn === 'body' 分支直接返回，绕过了 authenticateResponseInterceptor 的 401 token 刷新；
  // 这里把这种 Blob 解析回 JSON，再以 axios 风格抛出，让后续拦截器接管
  client.addResponseInterceptor({
    fulfilled: async (response) => {
      const blob = response.data;
      if (!(blob instanceof Blob)) {
        return response;
      }
      // Blob.type 在部分环境可能为空或大小写不一，叠加 response header 一起判断更稳
      const blobType = (blob.type || '').toLowerCase();
      const headerType = String(
        response.headers?.['content-type'] ??
          response.headers?.['Content-Type'] ??
          '',
      ).toLowerCase();
      if (
        !blobType.includes('application/json') &&
        !headerType.includes('application/json')
      ) {
        return response;
      }
      let parsed: any;
      try {
        parsed = JSON.parse(await blob.text());
      } catch {
        return response;
      }
      if (parsed && parsed.code !== undefined && parsed.code !== 0) {
        response.data = parsed;
        throw Object.assign(new Error(parsed.msg ?? 'Request failed'), {
          config: response.config,
          response,
          data: parsed,
          isAxiosError: true,
        });
      }
      return response;
    },
  });

  // 处理返回的响应数据格式
  client.addResponseInterceptor(
    defaultResponseInterceptor({
      codeField: 'code',
      dataField: 'data',
      successCode: 0,
    }),
  );

  // token过期的处理
  client.addResponseInterceptor(
    authenticateResponseInterceptor({
      client,
      doReAuthenticate,
      doRefreshToken,
      // 动态读取 preferences，避免模块在 initPreferences() 之前静态导入时捕获到默认值 false
      enableRefreshToken: () => preferences.app.enableRefreshToken,
      formatToken,
      getAccessToken: () => useAccessStore().accessToken,
      isTransientRefreshError: (error) => {
        // 业务返回了明确错误码（如 400 无效刷新令牌 / 401 已过期 / 租户停用）不算临时网络错误
        if (
          error &&
          typeof error === 'object' &&
          typeof error.code === 'number' &&
          error.code !== 0
        ) {
          return false;
        }
        // 本地本来就没有 refreshToken，必须去登录
        if (
          error instanceof Error &&
          error.message === 'Refresh token is null!'
        ) {
          return false;
        }
        // baseRequestClient 在网关 502/503/504 时会直接抛出 HTML 字符串（剥离了 response.status）
        if (typeof error === 'string') {
          return true;
        }
        return (
          isServiceUnavailable(error) ||
          error?.code === 'ECONNABORTED' ||
          String(error?.message ?? '').includes('timeout')
        );
      },
    }),
  );

  // 通用的错误处理,如果没有进入上面的错误处理逻辑，就会进入这里
  client.addResponseInterceptor(
    errorMessageResponseInterceptor((msg: string, error) => {
      // 这里可以根据业务进行定制,你可以拿到 error 内的信息进行定制化处理，根据不同的 code 做不同的提示，而不是直接使用 message.error 提示 msg
      // 当前mock接口返回的错误字段是 error 或者 message
      // 兼容直接抛出业务响应体（例如 refreshToken 失败时 throw resp.data）
      const responseData = error?.response?.data ?? error?.data ?? error ?? {};
      const errorMessage =
        responseData?.error ?? responseData?.message ?? responseData?.msg ?? '';
      // add by 芋艿：特殊：避免 401 “账号未登录 / 刷新令牌已过期”，重复提示。因为此时会跳转到登录界面
      if (error?.data?.code === 401 || responseData?.code === 401) {
        return;
      }
      // 网关不可用（部署窗口 502 等）：走全屏兜底，别只弹一句「内部服务器错误」
      const status = error?.response?.status;
      if (status === 502 || status === 503 || status === 504) {
        showServiceUnavailable();
        return;
      }
      // 如果没有错误信息，则会根据状态码进行提示
      message.error(errorMessage || msg);
    }),
  );

  return client;
}

export const requestClient = createRequestClient(apiURL, {
  responseReturn: 'data',
});

export const baseRequestClient = new RequestClient({ baseURL: apiURL });
baseRequestClient.addRequestInterceptor({
  fulfilled: (config) => {
    const accessStore = useAccessStore();
    // 添加租户编号
    config.headers['tenant-id'] = tenantEnable
      ? accessStore.tenantId
      : undefined;
    // 只有登录时，才设置 visit-tenant-id 访问租户
    config.headers['visit-tenant-id'] = tenantEnable
      ? accessStore.visitTenantId
      : undefined;
    return config;
  },
});
