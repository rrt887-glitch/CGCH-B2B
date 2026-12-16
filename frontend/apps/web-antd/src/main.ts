import { initPreferences, preferences, updatePreferences } from '@vben/preferences';
import { unmountGlobalLoading } from '@vben/utils';

import { bootstrap } from './bootstrap';
import { overridesPreferences, preferencesExtension } from './preferences';

/**
 * 应用初始化完成之后再进行页面加载渲染
 */
async function initApplication() {
  // name用于指定项目唯一标识
  // 用于区分不同项目的偏好设置以及存储数据的key前缀以及其他一些需要隔离的数据
  const env = import.meta.env.PROD ? 'prod' : 'dev';
  const appVersion = import.meta.env.VITE_APP_VERSION;
  const namespace = `${import.meta.env.VITE_APP_NAMESPACE}-${appVersion}-${env}`;

  // app偏好设置初始化
  await initPreferences({
    extension: preferencesExtension,
    namespace,
    overrides: overridesPreferences,
  });
  // 浏览器里缓存过旧的深色设置时也改回浅色
  if (preferences.theme.mode !== 'light') {
    updatePreferences({ theme: { mode: 'light' } });
  }

  // 修复历史缓存里的首页地址：
  // 框架加载偏好设置时「缓存优先」，旧版本存过 defaultHomePath=/dashboard/analytics（框架默认示例路径），
  // 会覆盖当前配置，导致用户登录后跳到不存在的页面（404）。这里每次启动强制纠正一次。
  if (preferences.app.defaultHomePath !== '/v3/dashboard') {
    updatePreferences({ app: { defaultHomePath: '/v3/dashboard' } });
  }
  // 强制开启无感刷新令牌，避免旧浏览器 localStorage 缓存把 enableRefreshToken 覆盖成 false
  if (!preferences.app.enableRefreshToken) {
    updatePreferences({ app: { enableRefreshToken: true } });
  }

  // 启动应用并挂载
  // vue应用主要逻辑及视图（静态 import：避免 entry 下载执行后才动态发现 bootstrap，多一个跨境 RTT）
  await bootstrap(namespace);

  // 移除并销毁loading
  unmountGlobalLoading();
}

initApplication().catch(async (error) => {
  console.error('[main] 应用初始化失败', error);
  // 动态导入：避免兜底模块本身受初始化失败影响
  const { showServiceUnavailable } = await import('./utils/service-fallback');
  showServiceUnavailable();
});
