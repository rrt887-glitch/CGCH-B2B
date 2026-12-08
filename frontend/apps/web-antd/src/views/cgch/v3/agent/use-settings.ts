import type { AgentApi } from '#/api/channel/agent';

import { reactive, ref } from 'vue';

import { message } from 'ant-design-vue';

import {
  getAgentSettings,
  getKnowledgeFiles,
  saveAgentSettings,
} from '#/api/channel/agent';
import { getAiConfig, getKnowledgeList } from '#/api/channel/ai';

/** 智能体配置：各步骤共用一份，保存时只提交改动的部分 */
const settings = ref<AgentApi.Settings>();
let loading: Promise<AgentApi.Settings> | undefined;

/** 数字员工对外名称：人设页与右侧实时模拟器共享，改名即时联动 */
export const sharedAgentName = ref('Sales Assistant');

/** 跨步骤共享的「上岗就绪度与运行态」状态（用于 1-2-3 打勾与第 3 步硬门禁） */
export const sharedReadiness = reactive({
  loaded: false,
  hasModel: false,
  modelName: '',
  knowledgeCount: 0,
  waMode: 'off' as 'auto' | 'draft' | 'off',
  mailMode: 'off' as 'auto' | 'draft' | 'off',
  activeRoleTitle: '外贸工厂业务员',
});

/** 任意子页递增该信号，即可唤起 index.vue 的大模型引擎配置抽屉 */
export const openModelConfigSignal = ref(0);

export function triggerOpenModelConfig() {
  openModelConfigSignal.value++;
}

export async function refreshAgentReadiness() {
  const [cfg, files, companyDocs] = await Promise.all([
    getAiConfig().catch(() => null),
    getKnowledgeFiles().catch(() => []),
    getKnowledgeList('company').catch(() => []),
  ]);
  if (cfg) {
    sharedReadiness.hasModel = Boolean(cfg.hasApiKey && cfg.llmModel);
    sharedReadiness.modelName = cfg.llmModel || '';
    sharedReadiness.waMode = (cfg.waMode as any) || 'off';
    sharedReadiness.mailMode = (cfg.mailMode as any) || 'off';
    if (cfg.agentName) sharedAgentName.value = cfg.agentName;
  }
  sharedReadiness.knowledgeCount =
    (Array.isArray(files) ? files.length : 0) +
    (Array.isArray(companyDocs) ? companyDocs.length : 0);
  sharedReadiness.loaded = true;
}

export function useAgentSettings() {
  async function load(force = false) {
    if (settings.value && !force) return settings.value;
    loading ??= getAgentSettings().finally(() => (loading = undefined));
    settings.value = await loading;
    return settings.value;
  }

  async function save(
    part: Parameters<typeof saveAgentSettings>[0],
    tip = '已保存',
  ) {
    await saveAgentSettings(part);
    if (settings.value)
      Object.assign(settings.value, JSON.parse(JSON.stringify(part)));
    if (tip) message.success(tip);
  }

  return { settings, load, save };
}

/** 深拷贝，编辑表单时不直接改共享数据 */
export function clone<T>(v: T): T {
  return JSON.parse(JSON.stringify(v));
}
