import {
  defineOverridesPreferences,
  definePreferencesExtension,
} from '@vben/preferences';

interface WebAntdPreferencesExtension {
  defaultTableSize: number;
  enableFormFullscreen: boolean;
  reportTitle: string;
  tenantMode: 'multi' | 'single';
}

/**
 * @description 项目配置文件
 * 只需要覆盖项目中的一部分配置，不需要的配置不用覆盖，会自动使用默认配置
 * !!! 更改配置后请清空缓存，否则可能不生效
 */
export const overridesPreferences = defineOverridesPreferences({
  // overrides
  app: {
    /** 后端路由模式 */
    accessMode: 'backend',
    name: import.meta.env.VITE_APP_TITLE,
    enableRefreshToken: true,
    /** 首页：看板 */
    defaultHomePath: '/v3/dashboard',
    /** 不显示偏好设置按钮 */
    enablePreferences: false,
    watermark: false,
  },
  logo: {
    enable: true,
    source: '/brand/logo.png',
  },
  theme: {
    /** 固定浅色：页面按浅色设计，没有切换入口（框架默认是深色，会和页面里的白底混在一起） */
    mode: 'light',
    /** 主色苹果蓝 #0071E3（设计稿「苹果风格 · 规范与动效」） */
    colorPrimary: 'hsl(211 100% 45%)',
    radius: '0.75',
  },
  widget: {
    globalSearch: false,
    languageToggle: false,
    lockScreen: false,
    notification: false,
    refresh: false,
    sidebarToggle: false,
    themeToggle: false,
    fullscreen: false,
    timezone: false,
  },
  tabbar: {
    enable: false,
    /** 关闭多标签栏但保留页面级 KeepAlive 缓存，切换核心板块 0ms 瞬切 */
    keepAlive: true,
  },
  transition: {
    /** 关闭 300ms 整屏滑入动画与顶部进度条闪烁，对齐桌面端秒切手感 */
    enable: false,
    loading: false,
    name: 'fade',
    progress: false,
  },
  breadcrumb: {
    enable: false,
  },
  footer: {
    /** 默认关闭 footer 页脚，因为有一定遮挡 */
    enable: false,
    fixed: false,
  },
  copyright: {
    companyName: import.meta.env.VITE_APP_TITLE,
    companySiteLink: 'https://tkcaogenchuhai.com',
    date: '2026',
    icp: '',
    icpLink: '',
  },
});

export const preferencesExtension =
  definePreferencesExtension<WebAntdPreferencesExtension>({
    tabLabel: 'preferences.antd.tabLabel',
    title: 'preferences.antd.title',
    fields: [
      {
        component: 'switch',
        defaultValue: true,
        key: 'enableFormFullscreen',
        label: 'preferences.antd.fields.enableFormFullscreen.label',
        tip: 'preferences.antd.fields.enableFormFullscreen.tip',
      },
      {
        component: 'select',
        defaultValue: 'single',
        key: 'tenantMode',
        label: 'preferences.antd.fields.tenantMode.label',
        options: [
          {
            label: 'preferences.antd.fields.tenantMode.options.single.label',
            value: 'single',
          },
          {
            label: 'preferences.antd.fields.tenantMode.options.multi.label',
            value: 'multi',
          },
        ],
      },
      {
        component: 'number',
        componentProps: {
          max: 200,
          min: 10,
          step: 10,
        },
        defaultValue: 20,
        key: 'defaultTableSize',
        label: 'preferences.antd.fields.defaultTableSize.label',
      },
      {
        component: 'input',
        defaultValue: '',
        key: 'reportTitle',
        label: 'preferences.antd.fields.reportTitle.label',
        placeholder: 'preferences.antd.fields.reportTitle.placeholder',
      },
    ],
  });
