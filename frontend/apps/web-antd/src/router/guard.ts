import type { Router } from 'vue-router';

import { LOGIN_PATH } from '@vben/constants';
import { $t } from '@vben/locales';
import { preferences } from '@vben/preferences';
import { useAccessStore, useDictStore, useUserStore } from '@vben/stores';
import { startProgress, stopProgress } from '@vben/utils';

import { message } from 'ant-design-vue';

import { getSimpleDictDataList } from '#/api/system/dict/data';
import { ensureFormCreate, needsFormCreate } from '#/plugins/form-create/lazy';
import { accessRoutes, coreRouteNames } from '#/router/routes';
import { useAuthStore } from '#/store';

import { generateAccess } from './access';

/**
 * 通用守卫配置
 * @param router
 */
function setupCommonGuard(router: Router) {
  // 记录已经加载的页面
  const loadedPaths = new Set<string>();

  router.beforeEach(async (to) => {
    to.meta.loaded = loadedPaths.has(to.path);

    // 页面加载进度条
    if (!to.meta.loaded && preferences.transition.progress) {
      startProgress();
    }
    // 表单设计器按需加载
    if (needsFormCreate(to.path)) {
      await ensureFormCreate();
    }
    return true;
  });

  router.afterEach((to) => {
    // 记录页面是否加载,如果已经加载，后续的页面切换动画等效果不在重复执行

    loadedPaths.add(to.path);

    // 关闭页面加载进度条
    if (preferences.transition.progress) {
      stopProgress();
    }
  });
}

/**
 * 权限访问守卫配置
 * @param router
 */
function setupAccessGuard(router: Router) {
  router.beforeEach(async (to, from) => {
    const accessStore = useAccessStore();
    const userStore = useUserStore();
    const authStore = useAuthStore();
    const dictStore = useDictStore();

    // 基本路由，这些路由不需要进入权限拦截
    if (coreRouteNames.includes(to.name as string)) {
      if (to.path === LOGIN_PATH && accessStore.accessToken) {
        return decodeURIComponent(
          (to.query?.redirect as string) ||
            userStore.userInfo?.homePath ||
            preferences.app.defaultHomePath,
        );
      }
      return true;
    }

    // accessToken 检查
    if (!accessStore.accessToken) {
      // 明确声明忽略权限访问权限，则可以访问
      if (to.meta.ignoreAccess) {
        return true;
      }

      // 没有访问权限，跳转登录页面
      if (to.fullPath !== LOGIN_PATH) {
        return {
          path: LOGIN_PATH,
          // 如不需要，直接删除 query
          query:
            to.fullPath === preferences.app.defaultHomePath
              ? {}
              : { redirect: encodeURIComponent(to.fullPath) },
          // 携带当前跳转的页面，登录后重新跳转该页面
          replace: true,
        };
      }
      return to;
    }

    // 是否已经生成过动态路由
    if (accessStore.isAccessChecked) {
      return true;
    }

    // 加载字典数据（不阻塞加载）：字典缓存已持久化在 localStorage，
    // 只有「没有缓存」或「缓存超过 24 小时」时才重新全量拉取，避免每次刷新都拉 1700+ 条 / 177KB
    const DICT_CACHE_TTL = 24 * 60 * 60 * 1000;
    const DICT_CACHE_KEY = 'cgch-dict-cached-at';
    const dictCachedAt = Number(localStorage.getItem(DICT_CACHE_KEY) || 0);
    const dictCacheEmpty = Object.keys(dictStore.dictCache || {}).length === 0;
    if (dictCacheEmpty || Date.now() - dictCachedAt > DICT_CACHE_TTL) {
      localStorage.setItem(DICT_CACHE_KEY, String(Date.now()));
      dictStore.setDictCacheByApi(getSimpleDictDataList);
    }

    // 生成路由表
    // 当前登录用户拥有的角色标识列表
    let userInfo = userStore.userInfo;
    if (!userInfo) {
      // add by 芋艿：由于 yudao 是 fetchUserInfo 统一加载用户 + 权限信息，所以将 fetchMenuListAsync
      const loading = message.loading({
        content: `${$t('common.loadingMenu')}...`,
      });
      try {
        const authPermissionInfo = await authStore.fetchUserInfo();
        if (authPermissionInfo) {
          userInfo = authPermissionInfo.user;
        }
      } finally {
        loading();
      }
    }
    const userRoles = userStore.userRoles ?? [];

    // 生成菜单和路由
    const { accessibleMenus, accessibleRoutes } = await generateAccess({
      roles: userRoles,
      router,
      // 则会在菜单中显示，但是访问会被重定向到403
      routes: accessRoutes,
    });

    // 保存菜单信息和路由信息
    accessStore.setAccessMenus(accessibleMenus);
    accessStore.setAccessRoutes(accessibleRoutes);
    accessStore.setIsAccessChecked(true);
    userStore.setUserRoles(userRoles);

    // 首屏挂载后利用浏览器空闲时间静默预加载核心 5 大板块的 JS 分包，消除首次点击等待
    scheduleCoreRoutesPrefetch(router);

    const redirectPath = (from.query.redirect ??
      (to.path === preferences.app.defaultHomePath
        ? userInfo?.homePath || preferences.app.defaultHomePath
        : to.fullPath)) as string;

    return {
      ...router.resolve(decodeURIComponent(redirectPath)),
      replace: true,
    };
  });
}

let coreRoutesPrefetched = false;
const CORE_PREFETCH_PATHS = [
  '/v3/conversation',
  '/v3/crm',
  '/v3/agent',
  '/v3/dashboard',
  '/v3/settings',
];

function scheduleCoreRoutesPrefetch(router: Router) {
  if (coreRoutesPrefetched || typeof window === 'undefined') return;
  coreRoutesPrefetched = true;
  const run = () => {
    let idx = 0;
    const loadNext = () => {
      if (idx >= CORE_PREFETCH_PATHS.length) return;
      const path = CORE_PREFETCH_PATHS[idx++]!;
      const resolved = router.resolve(path);
      for (const record of resolved.matched) {
        const comp = record.components?.default;
        if (typeof comp === 'function') {
          try {
            void Promise.resolve((comp as () => unknown)()).catch(() => {});
          } catch {
            // 预加载失败不影响正常点击加载
          }
        }
      }
      setTimeout(loadNext, 260);
    };
    loadNext();
  };
  const ric = (window as any).requestIdleCallback as
    | ((cb: () => void, opts?: { timeout: number }) => void)
    | undefined;
  setTimeout(() => {
    if (ric) ric(run, { timeout: 2500 });
    else run();
  }, 1200);
}

/**
 * 项目守卫配置
 * @param router
 */
function createRouterGuard(router: Router) {
  /** 通用 */
  setupCommonGuard(router);
  /** 权限访问 */
  setupAccessGuard(router);
}

export { createRouterGuard };
