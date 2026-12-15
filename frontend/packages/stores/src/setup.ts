import type { Pinia } from 'pinia';

import type { App } from 'vue';

import { createPinia } from 'pinia';
import SecureLS from 'secure-ls';

let pinia: Pinia;

type SecureLSStorage = {
  get(key: string): any;
  remove?(key: string): void;
  set(key: string, value: unknown): void;
};

/**
 * 旧的本地存储加密密钥（改密钥前的历史值）。
 * 只用于"读旧数据 → 用新密钥重新保存"的一次性无感迁移，不再用于写入。
 */
const LEGACY_STORE_SECURE_KEY = 'please-replace-me-with-your-own-key';

type SecureLSCtor = new (config?: {
  encodingType?: string;
  encryptionSecret?: string;
  isCompression?: boolean;
  metaKey?: string;
}) => SecureLSStorage;

const secureLSModule = SecureLS as unknown as {
  default?: SecureLSCtor;
  SecureLS?: SecureLSCtor;
};

const SecureLSConstructor =
  secureLSModule.default ??
  secureLSModule.SecureLS ??
  (SecureLS as unknown as SecureLSCtor);

export interface InitStoreOptions {
  /**
   * @zh_CN 应用名,由于 @vben/stores 是公用的，后续可能有多个app，为了防止多个app缓存冲突，可在这里配置应用名,应用名将被用于持久化的前缀
   */
  namespace: string;
}

/**
 * @zh_CN 初始化pinia
 */
export async function initStores(app: App, options: InitStoreOptions) {
  const { createPersistedState } = await import('pinia-plugin-persistedstate');
  pinia = createPinia();
  const { namespace } = options;
  const ls = new SecureLSConstructor({
    encodingType: 'aes',
    encryptionSecret: import.meta.env.VITE_APP_STORE_SECURE_KEY,
    isCompression: true,
    metaKey: `${namespace}-secure-meta`,
  });
  // 历史数据兼容：换过加密密钥后，旧浏览器里用旧密钥保存的登录态/偏好读不出来。
  // 这里用旧密钥兜底读一次并迁移到新密钥，避免所有老用户被强制登出；
  // 读不出来（数据损坏/已清理）就当作无数据，由 pinia 使用默认值，绝不抛出异常。
  const legacyLs =
    LEGACY_STORE_SECURE_KEY &&
    LEGACY_STORE_SECURE_KEY !== import.meta.env.VITE_APP_STORE_SECURE_KEY
      ? new SecureLSConstructor({
          encodingType: 'aes',
          encryptionSecret: LEGACY_STORE_SECURE_KEY,
          isCompression: true,
          metaKey: `${namespace}-secure-meta-legacy`,
        })
      : null;
  pinia.use(
    createPersistedState({
      // key $appName-$store.id
      key: (storeKey) => `${namespace}-${storeKey}`,
      storage: import.meta.env.DEV
        ? localStorage
        : {
            getItem(key) {
              try {
                const value = ls.get(key);
                if (value) return value;
              } catch {
                // 新密钥解不开：继续尝试旧密钥迁移
              }
              if (legacyLs) {
                try {
                  const oldValue = legacyLs.get(key);
                  if (oldValue) {
                    try {
                      ls.set(key, oldValue); // 迁移为新密钥
                      legacyLs.remove?.(key);
                    } catch {
                      // 迁移失败不阻塞本次读取
                    }
                    return oldValue;
                  }
                } catch {
                  // 旧密钥也解不开：数据损坏或已清理
                }
              }
              return null;
            },
            setItem(key, value) {
              ls.set(key, value);
            },
          },
    }),
  );
  app.use(pinia);
  return pinia;
}

export function resetAllStores() {
  if (!pinia) {
    console.error('Pinia is not installed');
    return;
  }
  const allStores = (pinia as any)._s;
  for (const [_key, store] of allStores) {
    store.$reset();
  }
}
