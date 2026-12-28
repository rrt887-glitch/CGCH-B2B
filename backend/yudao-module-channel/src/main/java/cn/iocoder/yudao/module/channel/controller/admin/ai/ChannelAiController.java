package cn.iocoder.yudao.module.channel.controller.admin.ai;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.common.pojo.PageParam;
import cn.iocoder.yudao.framework.common.pojo.PageResult;
import cn.iocoder.yudao.framework.common.util.object.BeanUtils;
import cn.iocoder.yudao.module.channel.controller.admin.ai.vo.ChannelAiConfigVO;
import cn.iocoder.yudao.module.channel.controller.admin.ai.vo.ChannelAiDraftRespVO;
import cn.iocoder.yudao.module.channel.dal.dataobject.ai.ChannelAiConfigDO;
import cn.iocoder.yudao.module.channel.dal.dataobject.ai.ChannelAiForbiddenWordDO;
import cn.iocoder.yudao.module.channel.dal.dataobject.ai.ChannelAiKnowledgeDO;
import cn.iocoder.yudao.module.channel.service.ai.ChannelAgentSettings;
import cn.iocoder.yudao.module.channel.service.ai.ChannelAgentSettingsService;
import cn.iocoder.yudao.module.channel.service.ai.ChannelAiAssistService;
import cn.iocoder.yudao.module.channel.service.ai.ChannelAiHealthTracker;
import cn.iocoder.yudao.module.channel.service.ai.ChannelAiService;
import cn.iocoder.yudao.module.channel.service.ai.ChannelKnowledgeFileService;
import cn.iocoder.yudao.module.channel.service.lead.ChannelLeadService;
import cn.iocoder.yudao.module.channel.dal.dataobject.ai.ChannelAiKnowledgeFileDO;
import org.springframework.web.multipart.MultipartFile;
import cn.hutool.core.util.StrUtil;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;
import static cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils.getLoginUserId;

@Tag(name = "管理后台 - AI 数字员工")
@RestController
@RequestMapping("/channel/ai")
@Validated
public class ChannelAiController {

    @Resource
    private ChannelAiService aiService;
    @Resource
    private ChannelAgentSettingsService agentSettingsService;
    @Resource
    private ChannelKnowledgeFileService knowledgeFileService;
    @Resource
    private ChannelAiAssistService aiAssistService;
    @Resource
    private ChannelLeadService channelLeadService;

    // ===== 智能体：配技能、转人工、固定开场白、学习真人销售 =====

    @GetMapping("/agent-settings")
    @Operation(summary = "获取智能体配置")
    @PreAuthorize("@ss.hasPermission('channel:ai:config') or @ss.hasAnyRoles('tenant_admin', 'super_admin')")
    public CommonResult<Map<String, Object>> getAgentSettings() {
        return success(agentSettingsService.get());
    }

    @PutMapping("/agent-settings")
    @Operation(summary = "保存智能体配置，只更新请求里带的部分（skills、handoff、opening、learn、salesStyle、humanPauseHours）")
    @PreAuthorize("@ss.hasPermission('channel:ai:config') or @ss.hasAnyRoles('tenant_admin', 'super_admin')")
    public CommonResult<Boolean> saveAgentSettings(@RequestBody Map<String, Object> req) {
        agentSettingsService.save(req);
        return success(true);
    }

    @GetMapping("/agent-settings/learn-scope")
    @Operation(summary = "学习范围可选的账号（成员）与渠道")
    @PreAuthorize("@ss.hasPermission('channel:ai:config')")
    public CommonResult<List<Map<String, Object>>> learnScope() {
        return success(agentSettingsService.learnScopeOptions());
    }

    @GetMapping("/agent-settings/learn-conversations")
    @Operation(summary = "所选渠道最近 N 天有人工回复的会话")
    @PreAuthorize("@ss.hasPermission('channel:ai:config')")
    public CommonResult<List<Map<String, Object>>> learnConversations(@RequestParam(value = "wa", required = false) List<Long> wa,
                                                                      @RequestParam(value = "mail", required = false) List<Long> mail,
                                                                      @RequestParam(value = "days", defaultValue = "30") Integer days) {
        return success(agentSettingsService.learnConversations(wa, mail, days));
    }

    @PostMapping("/agent-settings/learn")
    @Operation(summary = "立即学习真人销售的对话，生成话术要点")
    @PreAuthorize("@ss.hasPermission('channel:ai:config')")
    public CommonResult<Map<String, Object>> learnNow() {
        return success(agentSettingsService.learnNow(getLoginUserId()));
    }

    @PostMapping("/follow-up/run")
    @Operation(summary = "立即执行一次智能跟进检查（平时每 30 分钟自动执行）")
    @PreAuthorize("@ss.hasPermission('channel:ai:config')")
    public CommonResult<Integer> runFollowUps() {
        return success(aiService.runFollowUps());
    }

    // ===== 知识库资料文件 =====

    @GetMapping("/knowledge-file/list")
    @Operation(summary = "资料文件列表")
    @PreAuthorize("@ss.hasPermission('channel:ai:config')")
    public CommonResult<List<ChannelAiKnowledgeFileDO>> listKnowledgeFiles() {
        return success(knowledgeFileService.list());
    }

    @PostMapping("/knowledge-file/upload")
    @Operation(summary = "上传资料文件并学习")
    @PreAuthorize("@ss.hasPermission('channel:ai:config')")
    public CommonResult<ChannelAiKnowledgeFileDO> uploadKnowledgeFile(@RequestParam("file") MultipartFile file) throws Exception {
        return success(knowledgeFileService.upload(file.getOriginalFilename(), file.getContentType(), file.getBytes()));
    }

    @PostMapping("/knowledge-file/relearn")
    @Operation(summary = "重新学习资料文件")
    @PreAuthorize("@ss.hasPermission('channel:ai:config')")
    public CommonResult<ChannelAiKnowledgeFileDO> relearnKnowledgeFile(@RequestParam("id") Long id) {
        return success(knowledgeFileService.relearn(id));
    }

    @DeleteMapping("/knowledge-file/delete")
    @Operation(summary = "删除资料文件及拆出的知识条目")
    @PreAuthorize("@ss.hasPermission('channel:ai:config')")
    public CommonResult<Boolean> deleteKnowledgeFile(@RequestParam("id") Long id) {
        knowledgeFileService.delete(id);
        return success(true);
    }

    // ===== 配置 =====

    @GetMapping("/config/get")
    @Operation(summary = "获取数字员工配置（不含明文 API Key，含脱敏预览；仅租户管理员可访问）")
    @PreAuthorize("@ss.hasAnyRoles('tenant_admin', 'super_admin')")
    public CommonResult<ChannelAiConfigVO> getConfig() {
        ChannelAiConfigDO c = aiService.getConfig();
        ChannelAiConfigVO vo = BeanUtils.toBean(c, ChannelAiConfigVO.class);
        vo.setHasApiKey(StrUtil.isNotBlank(c.getLlmApiKey()));
        vo.setLlmApiKeyMasked(maskApiKey(c.getLlmApiKey()));
        vo.setHasSearchKey(StrUtil.isNotBlank(c.getSearchApiKey()));
        vo.setSearchApiKeyMasked(maskApiKey(c.getSearchApiKey()));
        vo.setDeepModel(StrUtil.nullToEmpty(ChannelAgentSettings.skills(c).getDeepModel()));
        vo.setLlmApiKey(null);
        vo.setSearchApiKey(null);
        return success(vo);
    }

    @GetMapping("/config/api-key")
    @Operation(summary = "按需查看当前已保存的大模型 API Key（仅租户管理员可访问）")
    @PreAuthorize("@ss.hasAnyRoles('tenant_admin', 'super_admin')")
    public CommonResult<String> getSavedApiKey() {
        ChannelAiConfigDO c = aiService.getConfig();
        return success(StrUtil.nullToEmpty(c.getLlmApiKey()));
    }

    private static String maskApiKey(String key) {
        if (StrUtil.isBlank(key)) {
            return null;
        }
        String k = key.trim();
        if (k.length() <= 8) {
            return k.substring(0, Math.min(2, k.length())) + "••••••";
        }
        int head = (k.startsWith("sk-") || k.startsWith("tvly-")) ? 6 : 4;
        return k.substring(0, head) + "••••••••••••" + k.substring(k.length() - 4);
    }

    @PutMapping("/config/save")
    @Operation(summary = "保存数字员工配置（仅租户管理员可修改）")
    @PreAuthorize("@ss.hasAnyRoles('tenant_admin', 'super_admin')")
    public CommonResult<Boolean> saveConfig(@Valid @RequestBody ChannelAiConfigVO req) {
        aiService.saveConfig(BeanUtils.toBean(req, ChannelAiConfigDO.class));
        if (req.getDeepModel() != null) {
            aiService.saveDeepModel(req.getDeepModel());
        }
        return success(true);
    }

    @PostMapping("/config/test")
    @Operation(summary = "测试大模型连接，返回模型的回答（仅租户管理员可访问）")
    @PreAuthorize("@ss.hasAnyRoles('tenant_admin', 'super_admin')")
    public CommonResult<String> testConfig(@RequestBody ChannelAiConfigVO req) {
        return success(aiService.testConfig(BeanUtils.toBean(req, ChannelAiConfigDO.class)));
    }

    // ===== 知识库 =====

    @GetMapping("/knowledge/list")
    @Operation(summary = "知识库条目")
    @Parameter(name = "type", description = "company、product、faq，不填为全部")
    @PreAuthorize("@ss.hasPermission('channel:ai:knowledge')")
    public CommonResult<List<ChannelAiKnowledgeDO>> listKnowledge(@RequestParam(value = "type", required = false) String type) {
        return success(aiService.listKnowledge(type));
    }

    @PostMapping("/knowledge/save")
    @Operation(summary = "新增或修改知识条目")
    @PreAuthorize("@ss.hasPermission('channel:ai:knowledge')")
    public CommonResult<Long> saveKnowledge(@RequestBody ChannelAiKnowledgeDO req) {
        return success(aiService.saveKnowledge(req));
    }

    @PostMapping("/knowledge/reindex")
    @Operation(summary = "为知识库建立语义索引（只处理未建或模型已更换的条目），返回处理条数")
    @PreAuthorize("@ss.hasPermission('channel:ai:knowledge')")
    public CommonResult<Integer> reindexKnowledge() {
        return success(aiService.reindexKnowledge(getLoginUserId()));
    }

    @GetMapping("/knowledge/search")
    @Operation(summary = "检索测试：看客户的这句话会命中哪些知识")
    @PreAuthorize("@ss.hasPermission('channel:ai:knowledge')")
    public CommonResult<List<Map<String, Object>>> searchKnowledge(@RequestParam("q") String q) {
        return success(aiService.searchKnowledge(getLoginUserId(), q));
    }

    @DeleteMapping("/knowledge/delete")
    @Operation(summary = "删除知识条目")
    @PreAuthorize("@ss.hasPermission('channel:ai:knowledge')")
    public CommonResult<Boolean> deleteKnowledge(@RequestParam("id") Long id) {
        aiService.deleteKnowledge(id);
        return success(true);
    }

    @PostMapping("/memory/teach")
    @Operation(summary = "写入即演进：对话教 AI 公司级长期记忆（自动去重合并、冲突覆盖、双语召回分类）")
    @PreAuthorize("@ss.hasPermission('channel:ai:knowledge')")
    public CommonResult<Map<String, Object>> teachMemory(@RequestBody Map<String, String> req) {
        return success(aiService.teachMemory(req == null ? null : req.get("instruction"), null));
    }

    @PostMapping("/memory/consolidate")
    @Operation(summary = "一键 AI 梳理合并公司级长期记忆（去重、精简、冲突覆盖）")
    @PreAuthorize("@ss.hasPermission('channel:ai:knowledge')")
    public CommonResult<Map<String, Object>> consolidateMemories() {
        return success(aiService.consolidateMemories(null));
    }

    @PostMapping("/knowledge/bootstrap-website")
    @Operation(summary = "30 秒官网一键建库：抓取企业官网自动提炼 4 份基础资料")
    @PreAuthorize("@ss.hasPermission('channel:ai:knowledge')")
    public CommonResult<Map<String, Object>> bootstrapWebsite(@RequestBody Map<String, String> req) {
        return success(aiService.bootstrapKnowledgeFromWebsite(req == null ? null : req.get("url")));
    }

    // ===== 个人物料：业务员自己维护，AI 只在他负责的会话里引用 =====

    @GetMapping("/material/my/list")
    @Operation(summary = "我的个人物料")
    @PreAuthorize("@ss.hasAnyPermissions('channel:wa-message:send', 'channel:mail-message:send', 'channel:ai:knowledge', 'channel:ai:draft')")
    public CommonResult<List<ChannelAiKnowledgeDO>> listMyMaterials() {
        return success(aiService.listPersonal(getLoginUserId()));
    }

    @PostMapping("/material/my/save")
    @Operation(summary = "新增或修改个人物料")
    @PreAuthorize("@ss.hasAnyPermissions('channel:wa-message:send', 'channel:mail-message:send', 'channel:ai:knowledge', 'channel:ai:draft')")
    public CommonResult<Long> saveMyMaterial(@RequestBody ChannelAiKnowledgeDO req) {
        return success(aiService.savePersonal(getLoginUserId(), req));
    }

    @DeleteMapping("/material/my/delete")
    @Operation(summary = "删除个人物料")
    @PreAuthorize("@ss.hasAnyPermissions('channel:wa-message:send', 'channel:mail-message:send', 'channel:ai:knowledge', 'channel:ai:draft')")
    public CommonResult<Boolean> deleteMyMaterial(@RequestParam("id") Long id) {
        aiService.deletePersonal(getLoginUserId(), id);
        return success(true);
    }

    @PostMapping("/material/my/memory/teach")
    @Operation(summary = "写入即演进：对话教 AI 我的个人长期记忆")
    @PreAuthorize("@ss.hasAnyPermissions('channel:wa-message:send', 'channel:mail-message:send', 'channel:ai:knowledge', 'channel:ai:draft')")
    public CommonResult<Map<String, Object>> teachMyMemory(@RequestBody Map<String, String> req) {
        return success(aiService.teachMemory(req == null ? null : req.get("instruction"), getLoginUserId()));
    }

    @PostMapping("/material/my/memory/consolidate")
    @Operation(summary = "一键 AI 梳理合并我的个人长期记忆")
    @PreAuthorize("@ss.hasAnyPermissions('channel:wa-message:send', 'channel:mail-message:send', 'channel:ai:knowledge', 'channel:ai:draft')")
    public CommonResult<Map<String, Object>> consolidateMyMemories() {
        return success(aiService.consolidateMemories(getLoginUserId()));
    }

    @GetMapping("/material/my/search")
    @Operation(summary = "检索测试：公司物料 + 我的个人物料里哪些会被这句话命中")
    @PreAuthorize("@ss.hasAnyPermissions('channel:wa-message:send', 'channel:mail-message:send', 'channel:ai:knowledge', 'channel:ai:draft')")
    public CommonResult<List<Map<String, Object>>> searchMyMaterials(@RequestParam("q") String q) {
        return success(aiService.searchKnowledge(getLoginUserId(), q));
    }

    // ===== 违禁词 =====

    @GetMapping("/forbidden/list")
    @Operation(summary = "违禁词")
    @PreAuthorize("@ss.hasPermission('channel:ai:forbidden')")
    public CommonResult<List<ChannelAiForbiddenWordDO>> listForbidden() {
        return success(aiService.listForbidden());
    }

    @PostMapping("/forbidden/save")
    @Operation(summary = "新增或修改违禁词")
    @PreAuthorize("@ss.hasPermission('channel:ai:forbidden')")
    public CommonResult<Long> saveForbidden(@RequestBody ChannelAiForbiddenWordDO req) {
        return success(aiService.saveForbidden(req));
    }

    @DeleteMapping("/forbidden/delete")
    @Operation(summary = "删除违禁词")
    @PreAuthorize("@ss.hasPermission('channel:ai:forbidden')")
    public CommonResult<Boolean> deleteForbidden(@RequestParam("id") Long id) {
        aiService.deleteForbidden(id);
        return success(true);
    }

    // ===== 智能体测试对话 =====

    public record TestReq(String channel, List<Map<String, String>> messages) {
    }

    @PostMapping("/test-reply")
    @Operation(summary = "智能体测试对话：模拟客户提问，查看数字员工的回复（不保存，按 token 扣点）")
    @PreAuthorize("@ss.hasPermission('channel:ai:draft')")
    public CommonResult<Map<String, Object>> testReply(@RequestBody TestReq req) {
        List<cn.iocoder.yudao.module.channel.service.ai.LlmClient.Message> msgs = req.messages() == null ? List.of()
                : req.messages().stream().map(m -> new cn.iocoder.yudao.module.channel.service.ai.LlmClient.Message(
                        StrUtil.nullToEmpty(m.get("role")), StrUtil.nullToEmpty(m.get("content")))).toList();
        return success(aiService.testReply(getLoginUserId(), req.channel(), msgs));
    }

    // ===== 起草与草稿 =====

    @PostMapping("/draft/mail")
    @Operation(summary = "为收到的邮件起草回复")
    @Parameter(name = "messageId", required = true)
    @PreAuthorize("@ss.hasPermission('channel:ai:draft')")
    public CommonResult<ChannelAiDraftRespVO> draftMail(@RequestParam("messageId") Long messageId) {
        return success(BeanUtils.toBean(aiService.draftForMail(getLoginUserId(), messageId), ChannelAiDraftRespVO.class));
    }

    @PostMapping("/draft/whatsapp")
    @Operation(summary = "为 WhatsApp 会话起草回复")
    @Parameter(name = "conversationId", required = true)
    @PreAuthorize("@ss.hasPermission('channel:ai:draft')")
    public CommonResult<ChannelAiDraftRespVO> draftWhatsApp(@RequestParam("conversationId") Long conversationId) {
        return success(BeanUtils.toBean(aiService.draftForWhatsApp(getLoginUserId(), conversationId), ChannelAiDraftRespVO.class));
    }

    @GetMapping("/draft/pending")
    @Operation(summary = "某封邮件或某个会话最新的待处理草稿；没有返回 null")
    @PreAuthorize("@ss.hasPermission('channel:ai:draft')")
    public CommonResult<ChannelAiDraftRespVO> pending(@RequestParam("channel") String channel, @RequestParam("refId") Long refId) {
        return success(BeanUtils.toBean(aiService.getPendingDraft(channel, refId), ChannelAiDraftRespVO.class));
    }

    @GetMapping("/draft/page")
    @Operation(summary = "AI 回复记录（含已自动发出的）")
    @PreAuthorize("@ss.hasPermission('channel:ai:draft')")
    public CommonResult<PageResult<ChannelAiDraftRespVO>> page(@Valid PageParam page,
                                                               @RequestParam(value = "channel", required = false) String channel,
                                                               @RequestParam(value = "status", required = false) String status) {
        return success(BeanUtils.toBean(aiService.getDraftPage(page, channel, status), ChannelAiDraftRespVO.class));
    }

    @PostMapping("/draft/close")
    @Operation(summary = "采用（used=true）或放弃草稿")
    @PreAuthorize("@ss.hasPermission('channel:ai:draft')")
    public CommonResult<Boolean> close(@RequestParam("id") Long id, @RequestParam("used") Boolean used) {
        aiService.closeDraft(id, Boolean.TRUE.equals(used));
        return success(true);
    }

    // ===== 2.0 租户自配 AI 健康哨兵与全站业务帮写协同 =====

    @GetMapping("/health")
    @Operation(summary = "获取租户大模型接入状态与运行期欠费/鉴权异常哨兵（全员可读）")
    @PreAuthorize("@ss.hasAnyPermissions('channel:wa-message:query', 'channel:mail-message:query', 'crm:customer:query', 'channel:dashboard:query', 'channel:ai:config', 'channel:ai:draft')")
    public CommonResult<Map<String, Object>> getHealth() {
        return success(aiAssistService.getHealthStatus());
    }

    @PostMapping("/health/dismiss")
    @Operation(summary = "手动解除当前租户大模型预警提示")
    @PreAuthorize("@ss.hasAnyPermissions('channel:ai:config', 'channel:wa-message:query', 'crm:customer:query')")
    public CommonResult<Boolean> dismissHealthAlert() {
        ChannelAiHealthTracker.clearCurrentTenant();
        return success(true);
    }

    @PostMapping("/assist/polish")
    @Operation(summary = "会话/邮件输入框商务改写与外贸场景帮写")
    @PreAuthorize("@ss.hasAnyPermissions('channel:wa-message:send', 'channel:mail-message:send', 'channel:ai:draft', 'channel:ai:config')")
    public CommonResult<Map<String, Object>> assistPolish(@RequestBody ChannelAiAssistService.PolishReq req) {
        return success(aiAssistService.polish(getLoginUserId(), req));
    }

    @PostMapping("/assist/summarize")
    @Operation(summary = "会话3行交接总结与客户核心交易备忘提炼")
    @PreAuthorize("@ss.hasAnyPermissions('channel:wa-message:query', 'channel:mail-message:query', 'crm:customer:query', 'channel:ai:draft', 'channel:ai:config')")
    public CommonResult<Map<String, Object>> assistSummarize(@RequestBody ChannelAiAssistService.SummarizeReq req) {
        return success(aiAssistService.summarize(getLoginUserId(), req));
    }

    @PostMapping("/assist/followup")
    @Operation(summary = "CRM客户阶段感知追单破冰话术生成")
    @PreAuthorize("@ss.hasAnyPermissions('crm:customer:query', 'channel:wa-message:send', 'channel:mail-message:send', 'channel:ai:draft', 'channel:ai:config')")
    public CommonResult<Map<String, Object>> assistFollowup(@RequestBody ChannelAiAssistService.FollowupReq req) {
        return success(aiAssistService.followupPitch(getLoginUserId(), req));
    }

    @PostMapping("/assist/learn-faq")
    @Operation(summary = "改稿即教学：从修改后的定稿自动提炼可复用问答规则并沉淀入库")
    @PreAuthorize("@ss.hasAnyPermissions('channel:wa-message:send', 'channel:mail-message:send', 'channel:ai:knowledge', 'channel:ai:config')")
    public CommonResult<Map<String, Object>> assistLearnFaq(@RequestBody ChannelAiAssistService.LearnFaqReq req) {
        return success(aiAssistService.learnFaqFromEdit(getLoginUserId(), req));
    }

    @PostMapping("/assist/auto-win-case")
    @Operation(summary = "签单即沉淀：客户登记成交后自动脱敏生成待审核赢单案例")
    @PreAuthorize("@ss.hasAnyPermissions('crm:customer:update', 'crm:contract:create', 'channel:ai:case', 'channel:ai:config')")
    public CommonResult<Map<String, Object>> assistAutoWinCase(@RequestParam("customerId") Long customerId) {
        return success(aiAssistService.autoWinCase(getLoginUserId(), customerId));
    }

    @PostMapping("/assist/generate-template")
    @Operation(summary = "AI 生成快捷回复、邮件模板与邮件群发防垃圾箱改写")
    @PreAuthorize("@ss.hasAnyPermissions('channel:wa-message:send', 'channel:mail-message:send', 'channel:quick-reply:manage', 'channel:mail-template:manage', 'channel:mail-batch:create', 'crm:customer:query', 'channel:ai:config')")
    public CommonResult<Map<String, Object>> assistGenerateTemplate(@RequestBody ChannelAiAssistService.TemplateGenReq req) {
        return success(aiAssistService.generateTemplate(getLoginUserId(), req));
    }

    @PostMapping("/assist/cloud-summary")
    @Operation(summary = "AI 读取云盘文件并生成适用场景摘要描述")
    @PreAuthorize("@ss.hasAnyPermissions('channel:cloud:manage', 'channel:wa-message:send', 'channel:mail-message:send', 'channel:ai:config')")
    public CommonResult<Map<String, Object>> assistCloudSummary(@RequestBody ChannelAiAssistService.CloudSummaryReq req) {
        return success(aiAssistService.summarizeCloudFile(getLoginUserId(), req));
    }

    @PostMapping("/assist/rescreen-clues")
    @Operation(summary = "一键 AI 复筛待甄别来信：自动清理营销/系统通知/垃圾信，并为真实线索生成结构化初筛报告与跟进建议")
    @PreAuthorize("@ss.hasAnyPermissions('crm:clue:delete', 'channel:ai:config')")
    public CommonResult<Map<String, Object>> rescreenClues(
            @RequestParam(value = "useAi", defaultValue = "true") boolean useAi) {
        return success(channelLeadService.rescreenUntransformedClues(getLoginUserId(), useAi));
    }

}
