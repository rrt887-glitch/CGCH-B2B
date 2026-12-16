import { describe, expect, it, vi } from 'vitest';

import { authenticateResponseInterceptor } from '@vben/request';

function createMockClient() {
  return {
    isRefreshing: false,
    refreshTokenQueue: [] as ((token: string) => void)[],
    request: vi.fn(async (_url: string, config: any) => ({
      retried: true,
      authorization: config.headers?.Authorization,
    })),
  };
}

describe('authenticateResponseInterceptor', () => {
  it('evaluates enableRefreshToken dynamically so preferences loaded after module init take effect', async () => {
    let enabled = false;
    let currentToken = 'old-token';
    const client = createMockClient();
    const doReAuthenticate = vi.fn(async () => {});
    const doRefreshToken = vi.fn(async () => {
      currentToken = 'fresh-token';
      return currentToken;
    });

    const interceptor = authenticateResponseInterceptor({
      client: client as any,
      doReAuthenticate,
      doRefreshToken,
      enableRefreshToken: () => enabled,
      formatToken: (t) => (t ? `Bearer ${t}` : null),
      getAccessToken: () => currentToken,
    });

    // Simulate initPreferences() flipping enableRefreshToken to true after interceptor creation
    enabled = true;

    const result = await interceptor.rejected!({
      config: {
        headers: { Authorization: 'Bearer old-token' },
        url: '/crm/customer/page',
      },
      data: { code: 401 },
      response: { status: 200 },
    });

    expect(doRefreshToken).toHaveBeenCalledTimes(1);
    expect(doReAuthenticate).not.toHaveBeenCalled();
    expect(result).toEqual({
      authorization: 'Bearer fresh-token',
      retried: true,
    });
  });

  it('reuses latest token directly when another request or tab already refreshed it', async () => {
    const client = createMockClient();
    const doReAuthenticate = vi.fn(async () => {});
    const doRefreshToken = vi.fn(async () => 'should-not-be-called');

    const interceptor = authenticateResponseInterceptor({
      client: client as any,
      doReAuthenticate,
      doRefreshToken,
      enableRefreshToken: () => true,
      formatToken: (t) => (t ? `Bearer ${t}` : null),
      getAccessToken: () => 'already-refreshed-token',
    });

    const result = await interceptor.rejected!({
      config: {
        headers: { Authorization: 'Bearer stale-token' },
        url: '/channel/wa/conversation/page',
      },
      data: { code: 401 },
      response: { status: 200 },
    });

    expect(doRefreshToken).not.toHaveBeenCalled();
    expect(doReAuthenticate).not.toHaveBeenCalled();
    expect(result).toEqual({
      authorization: 'Bearer already-refreshed-token',
      retried: true,
    });
  });

  it('queues concurrent 401 requests and refreshes only once', async () => {
    let currentToken = 'expired-token';
    const client = createMockClient();
    const doReAuthenticate = vi.fn(async () => {});
    const doRefreshToken = vi.fn(async () => {
      await new Promise((resolve) => setTimeout(resolve, 15));
      currentToken = 'shared-new-token';
      return currentToken;
    });

    const interceptor = authenticateResponseInterceptor({
      client: client as any,
      doReAuthenticate,
      doRefreshToken,
      enableRefreshToken: () => true,
      formatToken: (t) => (t ? `Bearer ${t}` : null),
      getAccessToken: () => currentToken,
    });

    const p1 = interceptor.rejected!({
      config: { headers: { Authorization: 'Bearer expired-token' }, url: '/a' },
      data: { code: 401 },
      response: { status: 200 },
    });
    const p2 = interceptor.rejected!({
      config: { headers: { Authorization: 'Bearer expired-token' }, url: '/b' },
      data: { code: 401 },
      response: { status: 200 },
    });

    const [r1, r2] = await Promise.all([p1, p2]);
    expect(doRefreshToken).toHaveBeenCalledTimes(1);
    expect(doReAuthenticate).not.toHaveBeenCalled();
    expect(r1).toEqual({ authorization: 'Bearer shared-new-token', retried: true });
    expect(r2).toEqual({ authorization: 'Bearer shared-new-token', retried: true });
  });

  it('rejects queued requests without sending empty-token retries when refresh fails', async () => {
    const client = createMockClient();
    const doReAuthenticate = vi.fn(async () => {});
    const doRefreshToken = vi.fn(async () => {
      await new Promise((resolve) => setTimeout(resolve, 15));
      throw new Error('refresh expired');
    });

    const interceptor = authenticateResponseInterceptor({
      client: client as any,
      doReAuthenticate,
      doRefreshToken,
      enableRefreshToken: () => true,
      formatToken: (t) => (t ? `Bearer ${t}` : null),
      getAccessToken: () => 'expired-token',
    });

    const p1 = interceptor.rejected!({
      config: { headers: { Authorization: 'Bearer expired-token' }, url: '/a' },
      data: { code: 401 },
      response: { status: 200 },
    });
    const p2 = interceptor.rejected!({
      config: { headers: { Authorization: 'Bearer expired-token' }, url: '/b' },
      data: { code: 401 },
      response: { status: 200 },
    });

    await expect(p1).rejects.toThrow('refresh expired');
    await expect(p2).rejects.toMatchObject({ data: { code: 401 } });
    expect(client.request).not.toHaveBeenCalled();
    expect(doReAuthenticate).toHaveBeenCalledTimes(1);
  });

  it('does not log out user when refresh fails due to transient network/502 error', async () => {
    const client = createMockClient();
    const doReAuthenticate = vi.fn(async () => {});
    const networkErr = Object.assign(new Error('Network Error'), {
      response: { status: 502 },
    });
    const doRefreshToken = vi.fn(async () => {
      throw networkErr;
    });

    const interceptor = authenticateResponseInterceptor({
      client: client as any,
      doReAuthenticate,
      doRefreshToken,
      enableRefreshToken: () => true,
      formatToken: (t) => (t ? `Bearer ${t}` : null),
      getAccessToken: () => 'expired-token',
      isTransientRefreshError: (err) => err?.response?.status === 502,
    });

    await expect(
      interceptor.rejected!({
        config: { headers: { Authorization: 'Bearer expired-token' }, url: '/a' },
        data: { code: 401 },
        response: { status: 200 },
      }),
    ).rejects.toThrow('Network Error');

    expect(doReAuthenticate).not.toHaveBeenCalled();
  });
});
