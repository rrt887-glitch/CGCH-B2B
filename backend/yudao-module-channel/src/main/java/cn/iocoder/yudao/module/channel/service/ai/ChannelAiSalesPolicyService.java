package cn.iocoder.yudao.module.channel.service.ai;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.module.channel.dal.dataobject.ai.ChannelAiConfigDO;
import cn.iocoder.yudao.module.channel.dal.dataobject.ai.ChannelAiKnowledgeDO;
import cn.iocoder.yudao.module.channel.dal.dataobject.ai.ChannelAiSalesPolicyVersionDO;
import cn.iocoder.yudao.module.channel.dal.mysql.ai.ChannelAiConfigMapper;
import cn.iocoder.yudao.module.channel.dal.mysql.ai.ChannelAiSalesPolicyVersionMapper;
import cn.iocoder.yudao.module.channel.service.ai.ChannelAiSalesPolicyDefaults.SalesRule;
import jakarta.annotation.Resource;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.*;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.channel.enums.ErrorCodeConstants.AI_LLM_FAIL;

/**
 * 平台级 AI 出厂话术配置管理（外贸工厂业务员 V2.0）：
 * - 运行时为所有租户提供已发布的默认指令与 24+ 条结构化销售规则（内存短缓存，零热路径查库负担）；
 * - 支持平台超管在后台新增、编辑、停用规则、模拟试跑、审核发布新版本与一键回滚历史版本；
 * - 平台版本升级或回滚绝不覆盖任何企业的知识库、接待开关与个性化补充要求。
 */
@Service
@Slf4j
public class ChannelAiSalesPolicyService {

    private static final long CACHE_TTL_MS = 10_000L;

    @Resource
    private ChannelAiSalesPolicyVersionMapper policyVersionMapper;
    @Resource
    private ChannelAiConfigMapper channelAiConfigMapper;

    private volatile ActivePolicy cachedActive;
    private volatile long cacheExpireAtMs = 0L;

    public record ActivePolicy(
            Long id,
            String versionTag,
            String roleName,
            String baseInstruction,
            List<SalesRule> rules
    ) {
    }

    @Data
    public static class DraftSaveReq {
        private String versionTag;
        private String baseInstruction;
        private List<SalesRule> rules;
        private String remark;
    }

    @Data
    public static class PublishReq {
        private String versionTag;
        private String remark;
    }

    @Data
    public static class RollbackReq {
        private Long targetVersionId;
        private String remark;
    }

    @Data
    public static class DryRunReq {
        /** active 已发布版本、draft 草稿区；若传了 overrideRules / overrideBaseInstruction 则优先按传入内容试跑 */
        private String target = "draft";
        private String channel = "whatsapp";
        private String customerMessage;
        private String lastOutboundText;
        private String customerName;
        private String companyName;
        private Integer stage = 1;
        private String formSource;
        private String demandProduct;
        private String natureName;
        private List<String> tagNames;
        private String remark;
        private String latestOrderStatus;
        private Boolean hasUploadedDrawingOrFile = false;
        private Boolean quoteEnabled = true;
        private Boolean hasSendableCatalog = false;
        /** 模拟的企业知识库片段（如：授权单价 2 美元，起订量 500 件，运费另计） */
        private String simulatedKnowledge;
        /** 模拟的企业补充要求（选填） */
        private String simulatedExtraInstructions;
        private Boolean useLlm = true;
        private String overrideBaseInstruction;
        private List<SalesRule> overrideRules;
    }

    /** 获取当前全平台生效的已发布销售策略（带 10 秒内存缓存，发布/回滚立即刷新） */
    public ActivePolicy getActivePolicy() {
        long now = System.currentTimeMillis();
        ActivePolicy snap = cachedActive;
        if (snap != null && now < cacheExpireAtMs) {
            return snap;
        }
        ActivePolicy loaded = loadActiveFromDb();
        cachedActive = loaded;
        cacheExpireAtMs = now + CACHE_TTL_MS;
        return loaded;
    }

    public void invalidateCache() {
        cachedActive = null;
        cacheExpireAtMs = 0L;
    }

    private ActivePolicy loadActiveFromDb() {
        try {
            ChannelAiSalesPolicyVersionDO row = TenantUtils.executeIgnore(
                    () -> policyVersionMapper.selectActivePublished());
            if (row != null && StrUtil.isNotBlank(row.getBaseInstruction())) {
                return new ActivePolicy(
                        row.getId(),
                        StrUtil.blankToDefault(row.getVersionTag(), ChannelAiSalesPolicyDefaults.DEFAULT_VERSION_TAG),
                        ChannelAiSalesPolicyDefaults.DEFAULT_ROLE_NAME,
                        row.getBaseInstruction(),
                        ChannelAiSalesPolicyDefaults.parseRules(row.getRulesJson()));
            }
        } catch (Exception e) {
            log.warn("[loadActiveFromDb][读取平台销售策略表失败，降级使用内置 V2.0 出厂配置] {}", e.getMessage());
        }
        return new ActivePolicy(
                null,
                ChannelAiSalesPolicyDefaults.DEFAULT_VERSION_TAG,
                ChannelAiSalesPolicyDefaults.DEFAULT_ROLE_NAME,
                ChannelAiSalesPolicyDefaults.DEFAULT_BASE_INSTRUCTION,
                ChannelAiSalesPolicyDefaults.defaultRules());
    }

    // ==================== 平台超管后台：概览 / 草稿 / 发布 / 回滚 / 试跑 ====================

    public Map<String, Object> getConsoleOverview() {
        return TenantUtils.executeIgnore(() -> {
            ActivePolicy active = loadActiveFromDb();
            ChannelAiSalesPolicyVersionDO draftRow = policyVersionMapper.selectWorkingDraft();
            List<ChannelAiSalesPolicyVersionDO> historyRows = policyVersionMapper.selectVersionHistory();

            Map<String, Object> res = new LinkedHashMap<>();
            res.put("active", toVersionMap(active));
            res.put("draft", draftRow == null ? null : toRowMap(draftRow, true));
            List<Map<String, Object>> history = new ArrayList<>();
            for (ChannelAiSalesPolicyVersionDO h : historyRows) {
                history.add(toRowMap(h, false));
            }
            res.put("history", history);
            return res;
        });
    }

    /** 基于当前生效版本或出厂默认创建/重置工作草稿 */
    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> resetDraft(String source) {
        return TenantUtils.executeIgnore(() -> {
            boolean fromFactory = "factory".equalsIgnoreCase(source);
            ActivePolicy base = fromFactory
                    ? new ActivePolicy(null, ChannelAiSalesPolicyDefaults.DEFAULT_VERSION_TAG,
                            ChannelAiSalesPolicyDefaults.DEFAULT_ROLE_NAME,
                            ChannelAiSalesPolicyDefaults.DEFAULT_BASE_INSTRUCTION,
                            ChannelAiSalesPolicyDefaults.defaultRules())
                    : loadActiveFromDb();
            String nextTag = suggestNextVersionTag(base.versionTag());
            ChannelAiSalesPolicyVersionDO existing = policyVersionMapper.selectWorkingDraft();
            String rulesJson = ChannelAiSalesPolicyDefaults.writeRules(base.rules());
            if (existing == null) {
                existing = ChannelAiSalesPolicyVersionDO.builder()
                        .versionNo(0)
                        .versionTag(nextTag)
                        .status(ChannelAiSalesPolicyVersionDO.STATUS_DRAFT)
                        .isActive(false)
                        .roleName(ChannelAiSalesPolicyDefaults.DEFAULT_ROLE_NAME)
                        .baseInstruction(base.baseInstruction())
                        .rulesJson(rulesJson)
                        .remark(fromFactory ? "基于出厂 V2.0 默认配置重置草稿" : "基于当前生效版本 " + base.versionTag() + " 创建草稿")
                        .build();
                policyVersionMapper.insert(existing);
            } else {
                existing.setVersionTag(nextTag)
                        .setRoleName(ChannelAiSalesPolicyDefaults.DEFAULT_ROLE_NAME)
                        .setBaseInstruction(base.baseInstruction())
                        .setRulesJson(rulesJson)
                        .setRemark(fromFactory ? "基于出厂 V2.0 默认配置重置草稿" : "基于当前生效版本 " + base.versionTag() + " 重置草稿");
                policyVersionMapper.updateById(existing);
            }
            return toRowMap(existing, true);
        });
    }

    /** 保存草稿（不影响线上正在生效的版本） */
    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> saveDraft(DraftSaveReq req) {
        if (req == null || StrUtil.isBlank(req.getBaseInstruction())) {
            throw exception(AI_LLM_FAIL, "平台默认基础指令不能为空");
        }
        List<SalesRule> normalizedRules = normalizeAndValidateRules(req.getRules());
        return TenantUtils.executeIgnore(() -> {
            ActivePolicy active = loadActiveFromDb();
            String tag = StrUtil.blankToDefault(StrUtil.trim(req.getVersionTag()), suggestNextVersionTag(active.versionTag()));
            tag = StrUtil.maxLength(tag, 32);
            String remark = StrUtil.maxLength(StrUtil.trimToEmpty(req.getRemark()), 250);
            String baseInst = req.getBaseInstruction().trim();
            String rulesJson = ChannelAiSalesPolicyDefaults.writeRules(normalizedRules);

            ChannelAiSalesPolicyVersionDO draft = policyVersionMapper.selectWorkingDraft();
            if (draft == null) {
                draft = ChannelAiSalesPolicyVersionDO.builder()
                        .versionNo(0)
                        .versionTag(tag)
                        .status(ChannelAiSalesPolicyVersionDO.STATUS_DRAFT)
                        .isActive(false)
                        .roleName(ChannelAiSalesPolicyDefaults.DEFAULT_ROLE_NAME)
                        .baseInstruction(baseInst)
                        .rulesJson(rulesJson)
                        .remark(remark)
                        .build();
                policyVersionMapper.insert(draft);
            } else {
                draft.setVersionTag(tag)
                        .setRoleName(ChannelAiSalesPolicyDefaults.DEFAULT_ROLE_NAME)
                        .setBaseInstruction(baseInst)
                        .setRulesJson(rulesJson)
                        .setRemark(remark);
                policyVersionMapper.updateById(draft);
            }
            return toRowMap(draft, true);
        });
    }

    /** 审核并发布当前草稿为全平台正式生效版本 */
    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> publishDraft(Long operatorId, PublishReq req) {
        return TenantUtils.executeIgnore(() -> {
            ChannelAiSalesPolicyVersionDO draft = policyVersionMapper.selectWorkingDraft();
            if (draft == null) {
                throw exception(AI_LLM_FAIL, "当前没有待发布的草稿，请先编辑并保存草稿");
            }
            if (StrUtil.isBlank(draft.getBaseInstruction())) {
                throw exception(AI_LLM_FAIL, "基础指令不能为空");
            }
            List<SalesRule> rules = ChannelAiSalesPolicyDefaults.parseRules(draft.getRulesJson());
            if (rules.stream().noneMatch(SalesRule::isRuleEnabled)) {
                throw exception(AI_LLM_FAIL, "请至少保留 1 条启用状态的销售话术规则");
            }
            ActivePolicy prevActive = loadActiveFromDb();
            int nextNo = policyVersionMapper.selectMaxVersionNo() + 1;
            String requestedTag = req == null ? null : StrUtil.trim(req.getVersionTag());
            String finalTag = StrUtil.blankToDefault(requestedTag,
                    StrUtil.blankToDefault(draft.getVersionTag(), suggestNextVersionTag(prevActive.versionTag())));
            finalTag = StrUtil.maxLength(finalTag, 32);
            String remark = req != null && StrUtil.isNotBlank(req.getRemark())
                    ? StrUtil.maxLength(req.getRemark().trim(), 250)
                    : StrUtil.blankToDefault(draft.getRemark(), "审核发布 " + finalTag);

            // 旧生效版本保留为历史已发布状态，取消 isActive
            policyVersionMapper.deactivateAll(null);

            draft.setVersionNo(nextNo)
                    .setVersionTag(finalTag)
                    .setStatus(ChannelAiSalesPolicyVersionDO.STATUS_PUBLISHED)
                    .setIsActive(true)
                    .setRemark(remark)
                    .setPublishedBy(operatorId)
                    .setPublishedTime(LocalDateTime.now());
            policyVersionMapper.updateById(draft);
            invalidateCache();
            log.info("[publishDraft][平台 AI 话术策略已发布 versionTag={} versionNo={} by={}]", finalTag, nextNo, operatorId);
            return toRowMap(draft, true);
        });
    }

    /** 一键回滚至指定历史版本（保留所有企业自定义知识库与配置，后续草稿自动记录回滚后的实际版本号） */
    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> rollbackToVersion(Long operatorId, RollbackReq req) {
        if (req == null || req.getTargetVersionId() == null) {
            throw exception(AI_LLM_FAIL, "请选择要回滚的目标历史版本");
        }
        return TenantUtils.executeIgnore(() -> {
            ChannelAiSalesPolicyVersionDO target = policyVersionMapper.selectById(req.getTargetVersionId());
            if (target == null || ChannelAiSalesPolicyVersionDO.STATUS_DRAFT.equals(target.getStatus())) {
                throw exception(AI_LLM_FAIL, "目标历史版本不存在或尚未发布");
            }
            policyVersionMapper.deactivateAll(ChannelAiSalesPolicyVersionDO.STATUS_ROLLED_BACK);
            String note = StrUtil.isNotBlank(req.getRemark())
                    ? StrUtil.maxLength(req.getRemark().trim(), 250)
                    : target.getRemark();
            target.setStatus(ChannelAiSalesPolicyVersionDO.STATUS_PUBLISHED)
                    .setIsActive(true)
                    .setRemark(note)
                    .setPublishedBy(operatorId)
                    .setPublishedTime(LocalDateTime.now());
            policyVersionMapper.updateById(target);
            invalidateCache();
            log.info("[rollbackToVersion][平台 AI 话术策略已回滚至 id={} versionTag={} by={}]",
                    target.getId(), target.getVersionTag(), operatorId);
            return toRowMap(target, true);
        });
    }

    /** 模拟客户试跑（不触发真实外发、不写入待办草稿表、不污染话术库） */
    public Map<String, Object> simulateDryRun(DryRunReq req) {
        if (req == null || StrUtil.isBlank(req.getCustomerMessage())) {
            throw exception(AI_LLM_FAIL, "请输入模拟客户发送的消息");
        }
        ActivePolicy policy = resolveDryRunPolicy(req);
        String channel = "mail".equalsIgnoreCase(req.getChannel()) ? "mail" : "whatsapp";
        List<LlmClient.Message> history = new ArrayList<>();
        if (StrUtil.isNotBlank(req.getLastOutboundText())) {
            history.add(LlmClient.Message.assistant(req.getLastOutboundText().trim()));
        }
        history.add(LlmClient.Message.user(req.getCustomerMessage().trim()));

        SalesRuleEngine.CustomerContext ctx = SalesRuleEngine.CustomerContext.builder()
                .customerName(req.getCustomerName())
                .companyName(req.getCompanyName())
                .stage(req.getStage() == null ? 1 : req.getStage())
                .formSource(req.getFormSource())
                .demandProduct(req.getDemandProduct())
                .natureName(req.getNatureName())
                .tagNames(req.getTagNames())
                .remark(req.getRemark())
                .latestOrderStatus(req.getLatestOrderStatus())
                .hasUploadedDrawingOrFile(Boolean.TRUE.equals(req.getHasUploadedDrawingOrFile()))
                .lastOutboundText(req.getLastOutboundText())
                .quoteEnabled(!Boolean.FALSE.equals(req.getQuoteEnabled()))
                .hasSendableCatalog(Boolean.TRUE.equals(req.getHasSendableCatalog()))
                .knowledgeText(req.getSimulatedKnowledge())
                .build();

        SalesRuleEngine.Evaluation eval = SalesRuleEngine.evaluate(
                req.getCustomerMessage(), history, ctx, policy.rules());

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("policyVersion", policy.versionTag());
        out.put("preAction", eval.preAction().name());
        out.put("primaryRuleCode", eval.primaryRuleCode());
        out.put("matchedRules", eval.matchedRules());
        out.put("verifiedQuote", eval.verifiedQuote() == null ? null : eval.verifiedQuote().summary());
        out.put("suggestedStage", eval.suggestedNextStage() == null ? null : SalesRuleEngine.stageName(eval.suggestedNextStage()));
        out.put("evidenceSummary", eval.evidenceSummary());

        if (eval.preAction() != SalesRuleEngine.PreAction.REPLY) {
            out.put("llmUsed", false);
            out.put("reply", "");
            out.put("handoff", false);
            out.put("outboundBlocked", false);
            return out;
        }

        // 构造模拟租户配置与模拟知识库条目用于拼装真实 V2 系统提示词
        ChannelAiConfigDO simCfg = ChannelAiConfigDO.builder()
                .agentName("Alex")
                .defaultLanguage("auto")
                .extraInstructions(req.getSimulatedExtraInstructions())
                .build();
        ChannelAgentSettings.Skills skills = new ChannelAgentSettings.Skills();
        skills.setQuote(!Boolean.FALSE.equals(req.getQuoteEnabled()));
        simCfg.setSkillsJson(ChannelAgentSettings.write(skills));

        List<ChannelAiKnowledgeDO> simKnowledge = new ArrayList<>();
        if (StrUtil.isNotBlank(req.getSimulatedKnowledge())) {
            simKnowledge.add(ChannelAiKnowledgeDO.builder()
                    .id(1L)
                    .type(ChannelAiKnowledgeDO.TYPE_COMPANY)
                    .title("模拟企业授权资料")
                    .content(req.getSimulatedKnowledge().trim())
                    .enabled(true)
                    .build());
        }
        String sysPrompt = AiPromptBuilder.systemPrompt(simCfg, simKnowledge, req.getCustomerMessage(), channel, null, policy, eval);
        out.put("systemPromptPreview", sysPrompt);

        // 仅使用平台自身（tenantId=1）配置的大模型做试跑，即使超管正处于「进入客户后台」状态也绝不借用任何租户的 API Key
        ChannelAiConfigDO llmCfg = null;
        try {
            llmCfg = TenantUtils.execute(1L, () -> channelAiConfigMapper.selectCurrent());
        } catch (Exception ignored) {
        }
        boolean canCallLlm = !Boolean.FALSE.equals(req.getUseLlm())
                && llmCfg != null
                && !StrUtil.hasBlank(llmCfg.getLlmBaseUrl(), llmCfg.getLlmApiKey(), llmCfg.getLlmModel());
        if (!canCallLlm) {
            out.put("llmUsed", false);
            out.put("reply", "（当前平台账号未配置大模型 API Key，已完成规则匹配、报价核算与提示词预检；配置模型后可查看实时生成正文）");
            out.put("handoff", false);
            out.put("outboundBlocked", false);
            return out;
        }

        final ChannelAiConfigDO finalLlm = llmCfg;
        List<LlmClient.Message> msgs = new ArrayList<>();
        msgs.add(LlmClient.Message.system(sysPrompt));
        msgs.addAll(history);
        LlmClient.Result r = ChannelAiHealthTracker.runUntracked(() ->
                LlmClient.chat(finalLlm.getLlmBaseUrl(), finalLlm.getLlmApiKey(), finalLlm.getLlmModel(), msgs, 0.25));
        boolean modelHandoff = AiPromptBuilder.isHandoff(r.content());
        String stripped = modelHandoff ? "" : AiPromptBuilder.stripIntent(r.content());
        SalesRuleEngine.OutboundCheck check = SalesRuleEngine.validateOutbound(stripped, eval, ctx);

        out.put("llmUsed", true);
        out.put("intent", AiPromptBuilder.intent(r.content()));
        out.put("handoff", modelHandoff || check.blocked());
        out.put("outboundBlocked", check.blocked());
        out.put("blockReason", check.blockReason());
        out.put("reply", (modelHandoff || check.blocked()) ? "" : check.cleanedContent());
        out.put("rawCandidate", check.cleanedContent());
        return out;
    }

    private ActivePolicy resolveDryRunPolicy(DryRunReq req) {
        if (StrUtil.isNotBlank(req.getOverrideBaseInstruction()) || (req.getOverrideRules() != null && !req.getOverrideRules().isEmpty())) {
            ActivePolicy active = getActivePolicy();
            return new ActivePolicy(
                    null,
                    "试跑预览",
                    ChannelAiSalesPolicyDefaults.DEFAULT_ROLE_NAME,
                    StrUtil.blankToDefault(req.getOverrideBaseInstruction(), active.baseInstruction()),
                    req.getOverrideRules() != null ? req.getOverrideRules() : active.rules());
        }
        if ("draft".equalsIgnoreCase(req.getTarget())) {
            ChannelAiSalesPolicyVersionDO draft = TenantUtils.executeIgnore(() -> policyVersionMapper.selectWorkingDraft());
            if (draft != null) {
                return new ActivePolicy(
                        draft.getId(),
                        StrUtil.blankToDefault(draft.getVersionTag(), "draft") + " (草稿)",
                        ChannelAiSalesPolicyDefaults.DEFAULT_ROLE_NAME,
                        draft.getBaseInstruction(),
                        ChannelAiSalesPolicyDefaults.parseRules(draft.getRulesJson()));
            }
        }
        return getActivePolicy();
    }

    private static List<SalesRule> normalizeAndValidateRules(List<SalesRule> input) {
        if (input == null || input.isEmpty()) {
            throw exception(AI_LLM_FAIL, "销售话术规则列表不能为空");
        }
        List<SalesRule> out = new ArrayList<>(input.size());
        Set<String> seenIds = new HashSet<>();
        int nextAuto = input.size() + 1;
        for (SalesRule raw : input) {
            if (raw == null) continue;
            String id = StrUtil.trim(raw.getId());
            if (StrUtil.isBlank(id)) {
                while (seenIds.contains(String.format("R%02d", nextAuto))) {
                    nextAuto++;
                }
                id = String.format("R%02d", nextAuto++);
            } else {
                id = id.toUpperCase(Locale.ROOT);
            }
            if (!seenIds.add(id)) {
                throw exception(AI_LLM_FAIL, "规则编号「" + id + "」重复，请保持唯一");
            }
            String scene = StrUtil.trim(raw.getScene());
            String goal = StrUtil.trim(raw.getGoal());
            if (StrUtil.isBlank(scene) || StrUtil.isBlank(goal)) {
                throw exception(AI_LLM_FAIL, "规则「" + id + "」的场景名称和本轮目标不能为空");
            }
            out.add(SalesRule.builder()
                    .id(StrUtil.maxLength(id, 16))
                    .enabled(raw.getEnabled() == null || Boolean.TRUE.equals(raw.getEnabled()))
                    .group(StrUtil.maxLength(StrUtil.blankToDefault(StrUtil.trim(raw.getGroup()), "自定义规则"), 64))
                    .scene(StrUtil.maxLength(scene, 100))
                    .trigger(StrUtil.maxLength(StrUtil.trimToEmpty(raw.getTrigger()), 250))
                    .goal(StrUtil.maxLength(goal, 250))
                    .reference(StrUtil.isBlank(raw.getReference()) ? null : StrUtil.maxLength(raw.getReference().trim(), 500))
                    .guard(StrUtil.maxLength(StrUtil.trimToEmpty(raw.getGuard()), 250))
                    .source(StrUtil.maxLength(StrUtil.blankToDefault(StrUtil.trim(raw.getSource()), "平台维护"), 100))
                    .build());
        }
        if (out.isEmpty()) {
            throw exception(AI_LLM_FAIL, "销售话术规则列表不能为空");
        }
        return out;
    }

    private static String suggestNextVersionTag(String currentTag) {
        String cur = StrUtil.blankToDefault(StrUtil.trim(currentTag), "2.0");
        int dot = cur.lastIndexOf('.');
        if (dot > 0 && dot + 1 < cur.length()) {
            String prefix = cur.substring(0, dot);
            String minorStr = cur.substring(dot + 1).replaceAll("\\D", "");
            if (!minorStr.isEmpty()) {
                return prefix + "." + (Integer.parseInt(minorStr) + 1);
            }
        }
        return cur + ".1";
    }

    private static Map<String, Object> toVersionMap(ActivePolicy p) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", p.id());
        m.put("versionTag", p.versionTag());
        m.put("status", ChannelAiSalesPolicyVersionDO.STATUS_PUBLISHED);
        m.put("isActive", true);
        m.put("roleName", p.roleName());
        m.put("baseInstruction", p.baseInstruction());
        m.put("rules", p.rules());
        m.put("ruleCount", p.rules().size());
        m.put("enabledRuleCount", p.rules().stream().filter(SalesRule::isRuleEnabled).count());
        return m;
    }

    private static Map<String, Object> toRowMap(ChannelAiSalesPolicyVersionDO row, boolean includeDetail) {
        List<SalesRule> rules = ChannelAiSalesPolicyDefaults.parseRules(row.getRulesJson());
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", row.getId());
        m.put("versionNo", row.getVersionNo());
        m.put("versionTag", row.getVersionTag());
        m.put("status", row.getStatus());
        m.put("isActive", Boolean.TRUE.equals(row.getIsActive()));
        m.put("roleName", StrUtil.blankToDefault(row.getRoleName(), ChannelAiSalesPolicyDefaults.DEFAULT_ROLE_NAME));
        m.put("remark", row.getRemark());
        m.put("ruleCount", rules.size());
        m.put("enabledRuleCount", rules.stream().filter(SalesRule::isRuleEnabled).count());
        m.put("publishedTime", row.getPublishedTime());
        m.put("updateTime", row.getUpdateTime());
        if (includeDetail) {
            m.put("baseInstruction", row.getBaseInstruction());
            m.put("rules", rules);
        }
        return m;
    }

    /** 查看指定历史版本的完整指令与规则明细（用于对比或预览后再回滚） */
    public Map<String, Object> getVersionDetail(Long id) {
        return TenantUtils.executeIgnore(() -> {
            ChannelAiSalesPolicyVersionDO row = id == null ? null : policyVersionMapper.selectById(id);
            if (row == null) {
                throw exception(AI_LLM_FAIL, "指定版本不存在");
            }
            return toRowMap(row, true);
        });
    }

}
