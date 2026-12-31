package cn.iocoder.yudao.module.channel.service.ai;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.common.pojo.PageParam;
import cn.iocoder.yudao.framework.common.pojo.PageResult;
import cn.iocoder.yudao.module.channel.controller.admin.whatsapp.vo.ChannelWaConversationRespVO;
import cn.iocoder.yudao.module.channel.dal.dataobject.ai.ChannelAiConfigDO;
import cn.iocoder.yudao.module.channel.dal.dataobject.ai.ChannelAiDraftDO;
import cn.iocoder.yudao.module.channel.dal.dataobject.ai.ChannelAiForbiddenWordDO;
import cn.iocoder.yudao.module.channel.dal.dataobject.ai.ChannelAiKnowledgeDO;
import cn.iocoder.yudao.module.channel.dal.dataobject.mail.ChannelMailAccountDO;
import cn.iocoder.yudao.module.channel.dal.dataobject.mail.ChannelMailMessageDO;
import cn.iocoder.yudao.module.channel.dal.dataobject.whatsapp.ChannelWaAccountDO;
import cn.iocoder.yudao.module.channel.dal.dataobject.whatsapp.ChannelWaConversationDO;
import cn.iocoder.yudao.module.channel.dal.dataobject.whatsapp.ChannelWaMessageDO;
import cn.iocoder.yudao.module.channel.dal.dataobject.cloud.ChannelCloudFileDO;
import cn.iocoder.yudao.module.channel.dal.mysql.ai.ChannelAiConfigMapper;
import cn.iocoder.yudao.module.channel.dal.mysql.ai.ChannelAiDraftMapper;
import cn.iocoder.yudao.module.channel.dal.mysql.ai.ChannelAiForbiddenWordMapper;
import cn.iocoder.yudao.module.channel.dal.mysql.ai.ChannelAiKnowledgeMapper;
import cn.iocoder.yudao.module.channel.controller.admin.mail.vo.ChannelMailSendReqVO;
import cn.iocoder.yudao.module.channel.controller.admin.whatsapp.vo.ChannelWaSendReqVO;
import cn.iocoder.yudao.module.channel.service.credit.ChannelAiUsageService;
import cn.iocoder.yudao.module.channel.dal.dataobject.worktime.ChannelAiDeferredDO;
import cn.iocoder.yudao.module.channel.dal.mysql.worktime.ChannelAiDeferredMapper;
import cn.iocoder.yudao.module.channel.service.worktime.ChannelWorkTimeService;
import cn.iocoder.yudao.module.channel.service.worktime.ChannelWorkTimeService.Decision;
import cn.iocoder.yudao.module.channel.service.mail.ChannelMailService;
import cn.iocoder.yudao.module.channel.service.mail.HtmlText;
import cn.iocoder.yudao.module.channel.service.lead.LeadNoiseFilter;
import cn.iocoder.yudao.module.channel.service.mail.MailSenderNoise;
import cn.iocoder.yudao.module.channel.service.whatsapp.ChannelWhatsAppService;
import cn.iocoder.yudao.module.crm.dal.dataobject.customer.CrmCustomerDO;
import cn.iocoder.yudao.module.crm.dal.mysql.customer.CrmCustomerMapper;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.*;
import java.util.regex.Pattern;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.channel.enums.ErrorCodeConstants.*;

/**
 * AI 数字员工：按知识库生成回复，起草或自动发出；遇到转人工、违禁词、业务员正在跟进等情况只留草稿。
 */
@Service
@Slf4j
public class ChannelAiService {

    private static final double TEMPERATURE = 0.3;
    private static final int MAIL_HISTORY = 6;
    private static final int WA_HISTORY = 12;
    private static final int HISTORY_CHARS = 2000;
    /** 系统退信、通知类邮件不回复 */
    private static final Pattern NO_REPLY = Pattern.compile("(?i)(no-?reply|mailer-daemon|postmaster|notification|bounce)");
    /** 正在处理或近期已处理完的入站消息幂等锁（防同一条客户消息重复回调生成重复草稿或重复外发，验收 #08） */
    private final Set<String> inFlightInboundKeys = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final Map<String, Long> processedInboundKeys = new java.util.concurrent.ConcurrentHashMap<>();

    private String inboundDedupKey(String channel, Long refId, Long messageId) {
        Long tid = cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder.getTenantId();
        return (tid == null ? 0L : tid) + ":" + channel + ":" + (refId == null ? 0L : refId) + ":" + (messageId == null ? 0L : messageId);
    }

    private boolean tryAcquireInboundSlot(String key) {
        long now = System.currentTimeMillis();
        if (processedInboundKeys.size() > 4096) {
            processedInboundKeys.entrySet().removeIf(e -> now - e.getValue() > 600_000L);
        }
        Long prev = processedInboundKeys.get(key);
        if (prev != null && now - prev < 600_000L) {
            return false;
        }
        return inFlightInboundKeys.add(key);
    }

    private void markInboundProcessed(String key) {
        processedInboundKeys.put(key, System.currentTimeMillis());
    }

    @Resource
    private cn.iocoder.yudao.module.channel.service.policy.ChannelSendPolicyService channelSendPolicyService;
    @Resource
    private ChannelAiConfigMapper channelAiConfigMapper;
    @Resource
    private ChannelAiKnowledgeMapper channelAiKnowledgeMapper;
    @Resource
    private ChannelAiForbiddenWordMapper channelAiForbiddenWordMapper;
    @Resource
    private ChannelAiDraftMapper channelAiDraftMapper;
    @Resource
    private ChannelMailService mailService;
    @Resource
    private ChannelWhatsAppService whatsAppService;
    @Resource
    private CrmCustomerMapper customerMapper;
    @Resource
    private ChannelAiUsageService channelAiUsageService;
    @Resource
    private ChannelWorkTimeService channelWorkTimeService;
    @Resource
    private cn.iocoder.yudao.module.channel.service.notify.ChannelNotifyService channelNotifyService;
    @Resource
    private cn.iocoder.yudao.module.channel.service.cases.ChannelAiCaseService channelAiCaseService;
    @Resource
    private ChannelAiDeferredMapper channelAiDeferredMapper;
    @Resource
    private cn.iocoder.yudao.module.channel.dal.mysql.mail.ChannelMailMessageMapper channelMailMessageMapper;
    @Resource
    private cn.iocoder.yudao.module.channel.dal.mysql.whatsapp.ChannelWaMessageMapper channelWaMessageMapper;
    @Resource
    private cn.iocoder.yudao.module.channel.dal.mysql.whatsapp.ChannelWaConversationMapper channelWaConversationMapper;
    @Resource
    private ChannelAiSalesPolicyService salesPolicyService;
    @Resource
    private cn.iocoder.yudao.module.crm.dal.mysql.tag.CrmTagMapper crmTagMapper;
    @Resource
    private cn.iocoder.yudao.module.crm.dal.mysql.nature.CrmCustomerNatureMapper crmCustomerNatureMapper;
    @Resource
    private cn.iocoder.yudao.module.crm.dal.mysql.contract.CrmContractMapper crmContractMapper;
    @Resource
    private cn.iocoder.yudao.module.channel.dal.mysql.mail.ChannelMailAttachmentMapper channelMailAttachmentMapper;
    @Resource
    private cn.iocoder.yudao.module.channel.dal.mysql.reactivate.ChannelReactivateItemMapper channelReactivateItemMapper;
    @org.springframework.context.annotation.Lazy
    @Resource
    private cn.iocoder.yudao.module.channel.service.outreach.ChannelOutreachService channelOutreachService;

    // ==================== 配置 ====================

    public ChannelAiConfigDO getConfig() {
        ChannelAiConfigDO c = channelAiConfigMapper.selectCurrent();
        if (c == null) {
            c = ChannelAiConfigDO.builder().agentName("Sales Assistant").personality("professional")
                    .defaultLanguage("auto").mailMode(ChannelAiConfigDO.MODE_OFF).waMode(ChannelAiConfigDO.MODE_OFF)
                    .humanPauseHours(12).build();
        } else {
            c.setPersonality("professional");
            if (ChannelAiSalesPolicyDefaults.isLegacyBuiltInPreset(c.getExtraInstructions())) {
                c.setExtraInstructions("");
            }
        }
        return c;
    }

    public void saveConfig(ChannelAiConfigDO req) {
        ChannelAiConfigDO old = channelAiConfigMapper.selectCurrent();
        req.setPersonality("professional");
        if (ChannelAiSalesPolicyDefaults.isLegacyBuiltInPreset(req.getExtraInstructions())) {
            req.setExtraInstructions("");
        }
        req.setMailMode(req.getMailMode() == null && old != null
                ? normalizeMode(old.getMailMode()) : normalizeMode(req.getMailMode()));
        req.setWaMode(req.getWaMode() == null && old != null
                ? normalizeMode(old.getWaMode()) : normalizeMode(req.getWaMode()));
        if (req.getHumanPauseHours() == null || req.getHumanPauseHours() < 0) {
            req.setHumanPauseHours(old != null && old.getHumanPauseHours() != null && old.getHumanPauseHours() >= 0
                    ? old.getHumanPauseHours() : 12);
        }
        if (StrUtil.isBlank(req.getLlmApiKey())) {
            req.setLlmApiKey(null); // 不填表示不修改
        }
        if (StrUtil.isBlank(req.getSearchApiKey())) {
            req.setSearchApiKey(null); // 不填表示不修改
        } else {
            req.setSearchApiKey(req.getSearchApiKey().trim());
        }
        if (StrUtil.isBlank(req.getSearchBaseUrl())) {
            req.setSearchBaseUrl(null);
        } else {
            req.setSearchBaseUrl(StrUtil.maxLength(WebSearchClient.normalizeBaseUrl(req.getSearchBaseUrl()), 255));
        }
        if (old == null) {
            req.setId(null);
            channelAiConfigMapper.insert(req);
        } else {
            req.setId(old.getId());
            channelAiConfigMapper.updateById(req);
        }
        // 某渠道切换为「关闭」时，立即停止尚未执行的延迟任务并清理历史待发送的自动草稿（重开后仅针对新消息起草）
        if (ChannelAiConfigDO.MODE_OFF.equals(req.getWaMode())) {
            channelAiDeferredMapper.cancelWaitingByChannel(ChannelAiDraftDO.CHANNEL_WHATSAPP);
            channelAiDraftMapper.discardPendingAutoDrafts(ChannelAiDraftDO.CHANNEL_WHATSAPP);
        }
        if (ChannelAiConfigDO.MODE_OFF.equals(req.getMailMode())) {
            channelAiDeferredMapper.cancelWaitingByChannel(ChannelAiDraftDO.CHANNEL_MAIL);
            channelAiDraftMapper.discardPendingAutoDrafts(ChannelAiDraftDO.CHANNEL_MAIL);
        }
        ChannelAiHealthTracker.clearCurrentTenant();
    }

    /** 保存可选的深度推理模型（与主模型共用同一 API Key，留空表示回退主模型） */
    public void saveDeepModel(String deepModel) {
        if (deepModel == null) {
            return;
        }
        ChannelAiConfigDO cur = channelAiConfigMapper.selectCurrent();
        if (cur == null) {
            return;
        }
        ChannelAgentSettings.Skills skills = ChannelAgentSettings.skills(cur);
        skills.setDeepModel(StrUtil.maxLength(deepModel.trim(), 120));
        channelAiConfigMapper.updateById(new ChannelAiConfigDO()
                .setId(cur.getId())
                .setSkillsJson(ChannelAgentSettings.write(skills)));
    }

    private static String normalizeMode(String m) {
        return List.of(ChannelAiConfigDO.MODE_DRAFT, ChannelAiConfigDO.MODE_AUTO).contains(m) ? m : ChannelAiConfigDO.MODE_OFF;
    }

    /** 用一句话测试大模型配置；req 中 Key 为空时用已保存的 */
    public String testConfig(ChannelAiConfigDO req) {
        ChannelAiConfigDO saved = channelAiConfigMapper.selectCurrent();
        boolean usingSavedKey = StrUtil.isBlank(req.getLlmApiKey());
        String key = !usingSavedKey ? req.getLlmApiKey() : saved == null ? null : saved.getLlmApiKey();
        try {
            LlmClient.Result r = ChannelAiHealthTracker.runUntracked(() ->
                    LlmClient.chat(req.getLlmBaseUrl(), key, req.getLlmModel(),
                            List.of(LlmClient.Message.user("Reply with the single word: OK")), 0));
            if (usingSavedKey) {
                ChannelAiHealthTracker.clearCurrentTenant();
            }
            return r.content();
        } catch (LlmClient.LlmException e) {
            throw exception(AI_LLM_FAIL, e.getMessage());
        }
    }

    // ==================== 知识库与违禁词 ====================

    public List<ChannelAiKnowledgeDO> listKnowledge(String type) {
        return channelAiKnowledgeMapper.selectListByType(StrUtil.emptyToNull(type));
    }

    /** 公司物料：管理员维护 */
    public Long saveKnowledge(ChannelAiKnowledgeDO k) {
        if (k.getId() != null) {
            ChannelAiKnowledgeDO old = channelAiKnowledgeMapper.selectById(k.getId());
            if (old == null || old.isPersonal()) {
                throw exception(AI_KNOWLEDGE_NOT_EXISTS);
            }
        }
        k.setScope(ChannelAiKnowledgeDO.SCOPE_ENTERPRISE);
        k.setOwnerUserId(null);
        return doSaveKnowledge(k);
    }

    // ==================== 个人物料：业务员自己维护，只在他负责的会话里使用 ====================

    public List<ChannelAiKnowledgeDO> listPersonal(Long userId) {
        return channelAiKnowledgeMapper.selectPersonal(userId);
    }

    public Long savePersonal(Long userId, ChannelAiKnowledgeDO k) {
        if (k.getId() != null) {
            validatePersonal(userId, k.getId());
        }
        if (!ChannelAiKnowledgeDO.TYPE_FAQ.equals(k.getType())) {
            k.setType(ChannelAiKnowledgeDO.TYPE_PRODUCT); // 个人物料不能写企业介绍（企业介绍每次回复都会带上）
        }
        k.setScope(ChannelAiKnowledgeDO.SCOPE_PERSONAL);
        k.setOwnerUserId(userId);
        k.setFileId(null);
        return doSaveKnowledge(k);
    }

    public void deletePersonal(Long userId, Long id) {
        validatePersonal(userId, id);
        channelAiKnowledgeMapper.deleteById(id);
    }

    private void validatePersonal(Long userId, Long id) {
        ChannelAiKnowledgeDO old = channelAiKnowledgeMapper.selectById(id);
        if (old == null || !old.isPersonal() || !java.util.Objects.equals(old.getOwnerUserId(), userId)) {
            throw exception(AI_KNOWLEDGE_NOT_EXISTS);
        }
    }

    private Long doSaveKnowledge(ChannelAiKnowledgeDO k) {
        if (k.getCategory() != null && !ChannelAiKnowledgeDO.CATEGORIES.contains(k.getCategory())) {
            k.setCategory(null);
        }
        if (StrUtil.isBlank(k.getContent())) {
            throw exception(AI_KNOWLEDGE_EMPTY);
        }
        if (!List.of(ChannelAiKnowledgeDO.TYPE_COMPANY, ChannelAiKnowledgeDO.TYPE_PRODUCT, ChannelAiKnowledgeDO.TYPE_FAQ).contains(k.getType())) {
            k.setType(ChannelAiKnowledgeDO.TYPE_FAQ);
        }
        if (k.getEnabled() == null) {
            k.setEnabled(true);
        }
        if (k.getSort() == null) {
            k.setSort(0);
        }
        k.setEmbedding("");
        k.setEmbeddingModel(""); // 内容可能变了，旧向量作废；下面能生成就立即生成
        if (k.getId() == null) {
            channelAiKnowledgeMapper.insert(k);
        } else {
            if (channelAiKnowledgeMapper.selectById(k.getId()) == null) {
                throw exception(AI_KNOWLEDGE_NOT_EXISTS);
            }
            channelAiKnowledgeMapper.updateById(k);
        }
        ChannelAiConfigDO cfg = getConfig();
        // 长期记忆走独立必带通道，无需生成向量，省去多租户向量存储与调用成本
        if (!k.isMemory() && semanticEnabled(cfg) && channelAiUsageService.hasBalance()) {
            try {
                embedKnowledge(cfg, List.of(k), currentUserId());
            } catch (Exception e) {
                log.warn("[saveKnowledge][条目({}) 生成向量失败，暂按关键词检索] {}", k.getId(), e.getMessage());
            }
        }
        return k.getId();
    }

    /**
     * 写入即演进（活笔记本模式）：每次用户对话教 AI 或纠偏时，自动决策 ADD / UPDATE（去重合并、新规覆盖冲突旧规）、
     * 自动分流「全局红线（必带）」与「场景经验（无限存储+双语关键词按需召回）」。
     */
    public Map<String, Object> teachMemory(String rawInstruction, Long personalUserId) {
        String instruction = StrUtil.trim(rawInstruction);
        if (StrUtil.isBlank(instruction)) {
            throw exception(AI_KNOWLEDGE_EMPTY);
        }
        List<ChannelAiKnowledgeDO> source = personalUserId == null
                ? channelAiKnowledgeMapper.selectListByType(ChannelAiKnowledgeDO.TYPE_FAQ)
                : channelAiKnowledgeMapper.selectPersonal(personalUserId);
        List<ChannelAiKnowledgeDO> existing = new ArrayList<>();
        for (ChannelAiKnowledgeDO k : source) {
            boolean matchScope = personalUserId == null ? !k.isPersonal() : k.isPersonal();
            if (k != null && matchScope && k.isMemory() && Boolean.TRUE.equals(k.getEnabled()) && StrUtil.isNotBlank(k.getContent())) {
                existing.add(k);
            }
        }
        existing.sort((a, b) -> Long.compare(
                b.getId() == null ? 0L : b.getId(),
                a.getId() == null ? 0L : a.getId()));
        Map<Long, ChannelAiKnowledgeDO> existingById = new HashMap<>();
        for (ChannelAiKnowledgeDO k : existing) {
            if (k.getId() != null) {
                existingById.put(k.getId(), k);
            }
        }

        String action = "ADD";
        Long targetId = null;
        String tier = "GLOBAL";
        String topic = "业务规范";
        String keywords = "";
        String rule = StrUtil.maxLength(instruction, 240);
        String reply = null;

        ChannelAiConfigDO cfg = getConfig();
        if (StrUtil.isNotBlank(cfg.getLlmBaseUrl()) && StrUtil.isNotBlank(cfg.getLlmApiKey()) && StrUtil.isNotBlank(cfg.getLlmModel())) {
            StringBuilder userMsg = new StringBuilder("【用户刚教的新规矩/纠偏】\n").append(instruction).append("\n\n");
            if (!existing.isEmpty()) {
                userMsg.append("【笔记本里已有的记忆（最多展示最近 40 条）】\n");
                int limit = Math.min(40, existing.size());
                for (int i = 0; i < limit; i++) {
                    ChannelAiKnowledgeDO k = existing.get(i);
                    userMsg.append("ID=").append(k.getId()).append(" | ")
                            .append(StrUtil.nullToEmpty(k.getTitle())).append(" | ")
                            .append(StrUtil.maxLength(k.getContent().trim().replace('\n', ' '), 160)).append("\n");
                }
            }
            String sys = "你是外贸 B2B AI 销售的长期记忆管理器（活笔记本引擎）。请分析用户刚教的新规矩，对照已有记忆做出演进决策：\n"
                    + "1. ACTION：若与已有某条记忆主题重复、可合并，或新规矩推翻/修改了旧数字（如起订量、交期、付款、折扣），填 UPDATE 并给出对应旧记忆的 TARGET_ID；否则填 ADD。\n"
                    + "2. TIER：若是全局通用底线/话术风格/付款/折扣原则，填 GLOBAL；若是针对特定国家、特定产品型号、特定认证或冷门场景的细分经验，填 SCENARIO。\n"
                    + "3. TOPIC：从「报价折扣」「起订量交期」「付款风控」「产品认证」「沟通风格」「国家物流」选最贴合的 1 个。\n"
                    + "4. KEYWORDS：给出 3-5 个英文核心检索词（逗号分隔，例如 MOQ, lead time, Brazil, CNPJ），用于在英文对话中精准召回。\n"
                    + "5. RULE：提炼成 1 句清晰、可直接执行的规范（≤160字，保留所有关键数字和条件）。\n"
                    + "6. REPLY：用 1 句自然简洁的中文向用户汇报已记住（若为 UPDATE 请说明已自动更新/覆盖旧规矩）。\n"
                    + "严格按以下 7 行键值格式输出，不要输出任何额外文字或 Markdown：\n"
                    + "ACTION: ADD 或 UPDATE\n"
                    + "TARGET_ID: 数字ID 或 NONE\n"
                    + "TIER: GLOBAL 或 SCENARIO\n"
                    + "TOPIC: 主题\n"
                    + "KEYWORDS: kw1, kw2, kw3\n"
                    + "RULE: 提炼后的规则\n"
                    + "REPLY: 给用户的确认语";
            try {
                LlmClient.Result r = LlmClient.chat(cfg.getLlmBaseUrl(), cfg.getLlmApiKey(), cfg.getLlmModel(),
                        List.of(LlmClient.Message.system(sys), LlmClient.Message.user(userMsg.toString())), 0.15);
                for (String rawLine : StrUtil.nullToEmpty(r.content()).split("\\r?\\n")) {
                    String line = rawLine.trim();
                    int sep = line.indexOf(':');
                    if (sep <= 0) {
                        sep = line.indexOf('：');
                    }
                    if (sep <= 0) {
                        continue;
                    }
                    String k = line.substring(0, sep).trim().toUpperCase(Locale.ROOT);
                    String v = line.substring(sep + 1).trim();
                    if (v.isEmpty()) {
                        continue;
                    }
                    switch (k) {
                        case "ACTION" -> action = v.toUpperCase(Locale.ROOT).contains("UPDATE") ? "UPDATE" : "ADD";
                        case "TARGET_ID" -> {
                            String digits = v.replaceAll("[^0-9]", "");
                            if (!digits.isEmpty()) {
                                targetId = Long.parseLong(digits);
                            }
                        }
                        case "TIER" -> tier = v.toUpperCase(Locale.ROOT).contains("SCENARIO") ? "SCENARIO" : "GLOBAL";
                        case "TOPIC" -> topic = StrUtil.maxLength(v, 10);
                        case "KEYWORDS" -> keywords = StrUtil.maxLength(v.replace('，', ','), 80);
                        case "RULE" -> rule = StrUtil.maxLength(v, 240);
                        case "REPLY" -> reply = StrUtil.maxLength(v, 200);
                        default -> {
                        }
                    }
                }
            } catch (Exception e) {
                log.warn("[teachMemory][LLM 演进分析失败，降级为直接写入] {}", e.getMessage());
            }
        }

        boolean isGlobal = !"SCENARIO".equals(tier);
        String prefix = (isGlobal ? "【红线·" : "【场景·") + topic + "】";
        String kwSuffix = StrUtil.isNotBlank(keywords) ? " (" + keywords + ")" : "";
        String title = StrUtil.maxLength(prefix + StrUtil.maxLength(rule, 20) + kwSuffix, 120);
        int sortVal = isGlobal ? 1 : 0;

        String replacedContent = null;
        Long savedId;
        if ("UPDATE".equals(action) && targetId != null && existingById.containsKey(targetId)) {
            ChannelAiKnowledgeDO old = existingById.get(targetId);
            replacedContent = old.getContent();
            old.setTitle(title);
            old.setContent(rule);
            old.setCategory(ChannelAiKnowledgeDO.CATEGORY_MEMORY);
            old.setSort(sortVal);
            old.setEnabled(true);
            channelAiKnowledgeMapper.updateById(old);
            savedId = old.getId();
        } else {
            action = "ADD";
            ChannelAiKnowledgeDO created = ChannelAiKnowledgeDO.builder()
                    .type(ChannelAiKnowledgeDO.TYPE_FAQ)
                    .category(ChannelAiKnowledgeDO.CATEGORY_MEMORY)
                    .title(title)
                    .content(rule)
                    .enabled(true)
                    .sort(sortVal)
                    .scope(personalUserId == null ? ChannelAiKnowledgeDO.SCOPE_ENTERPRISE : ChannelAiKnowledgeDO.SCOPE_PERSONAL)
                    .ownerUserId(personalUserId)
                    .embedding("")
                    .embeddingModel("")
                    .build();
            channelAiKnowledgeMapper.insert(created);
            savedId = created.getId();
        }

        if (StrUtil.isBlank(reply)) {
            reply = "UPDATE".equals(action)
                    ? "已自动更新并覆盖旧规矩（" + topic + " · " + (isGlobal ? "全局红线" : "场景按需召回") + "），后续全渠道即时生效。"
                    : "已记入" + (isGlobal ? "全局红线" : "场景记忆库") + "（" + topic + "），后续回复将自动遵守。";
        }
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("id", savedId);
        res.put("action", action);
        res.put("tier", tier);
        res.put("topic", topic);
        res.put("keywords", keywords);
        res.put("rule", rule);
        res.put("reply", reply);
        if (replacedContent != null) {
            res.put("replacedContent", replacedContent);
        }
        return res;
    }

    /**
     * 一键 AI 梳理合并长期记忆：去重、合并同类规则、以新规则覆盖冲突旧规则，控制条数在 15 条以内
     * @param personalUserId 为 null 时梳理公司级长期记忆；非 null 时梳理该业务员的个人长期记忆
     */
    public Map<String, Object> consolidateMemories(Long personalUserId) {
        List<ChannelAiKnowledgeDO> source = personalUserId == null
                ? channelAiKnowledgeMapper.selectListByType(ChannelAiKnowledgeDO.TYPE_FAQ)
                : channelAiKnowledgeMapper.selectPersonal(personalUserId);
        List<ChannelAiKnowledgeDO> mems = new ArrayList<>();
        for (ChannelAiKnowledgeDO k : source) {
            boolean matchScope = personalUserId == null ? !k.isPersonal() : k.isPersonal();
            if (k != null && matchScope && k.isMemory() && Boolean.TRUE.equals(k.getEnabled()) && StrUtil.isNotBlank(k.getContent())) {
                mems.add(k);
            }
        }
        int before = mems.size();
        if (before < 2) {
            return Map.of("before", before, "after", before, "merged", false);
        }
        // 按时间从旧到新排列，让模型明确“越靠后的规则越新，冲突时以新规则为准”
        mems.sort(java.util.Comparator.comparingLong(k -> k.getId() == null ? 0L : k.getId()));
        ChannelAiConfigDO cfg = getConfig();
        if (StrUtil.isBlank(cfg.getLlmBaseUrl()) || StrUtil.isBlank(cfg.getLlmApiKey()) || StrUtil.isBlank(cfg.getLlmModel())) {
            throw exception(AI_LLM_FAIL, "请先在 AI 助手配置大模型 API Key");
        }
        StringBuilder userContent = new StringBuilder("以下是按时间从旧到新排列的 AI 销售长期记忆规则：\n");
        for (int i = 0; i < mems.size(); i++) {
            userContent.append(i + 1).append(". ").append(mems.get(i).getContent().trim().replace('\n', ' ')).append("\n");
        }
        String sys = "你是外贸 B2B 销售规范整理专家。请把用户提供的多条零散长期记忆规则进行去重、合并和精简：\n"
                + "1. 语义重复或相近的规则合并成 1 条清晰、可执行的规则；\n"
                + "2. 如果新规则（序号更大）与旧规则冲突（如起订量、折扣、付款方式变更），只保留最新规则；\n"
                + "3. 保留所有关键数字、底线、禁忌与具体话术要求，不要丢掉重要信息；\n"
                + "4. 总条数控制在 15 条以内，每条不超过 120 字；\n"
                + "5. 严格按每行 1 条规则输出纯文本，不要输出序号、项目符号、Markdown 或任何解释说明。";
        LlmClient.Result r;
        try {
            r = LlmClient.chat(cfg.getLlmBaseUrl(), cfg.getLlmApiKey(), cfg.getLlmModel(),
                    List.of(LlmClient.Message.system(sys), LlmClient.Message.user(userContent.toString())), 0.2);
        } catch (LlmClient.LlmException e) {
            throw exception(AI_LLM_FAIL, e.getMessage());
        }
        List<String> cleaned = new ArrayList<>();
        for (String raw : StrUtil.nullToEmpty(r.content()).split("\\r?\\n")) {
            String line = raw.replaceFirst("^\\s*(?:\\d+[.、)\\]]|[-*•·])\\s*", "").trim();
            if (line.length() >= 4 && cleaned.size() < 15) {
                cleaned.add(StrUtil.maxLength(line, 240));
            }
        }
        if (cleaned.isEmpty()) {
            return Map.of("before", before, "after", before, "merged", false);
        }
        for (ChannelAiKnowledgeDO old : mems) {
            channelAiKnowledgeMapper.deleteById(old.getId());
        }
        int sort = 0;
        for (String rule : cleaned) {
            ChannelAiKnowledgeDO item = ChannelAiKnowledgeDO.builder()
                    .type(ChannelAiKnowledgeDO.TYPE_FAQ)
                    .category(ChannelAiKnowledgeDO.CATEGORY_MEMORY)
                    .title("【长期记忆】" + StrUtil.maxLength(rule, 24))
                    .content(rule)
                    .enabled(true)
                    .sort(sort++)
                    .scope(personalUserId == null ? ChannelAiKnowledgeDO.SCOPE_ENTERPRISE : ChannelAiKnowledgeDO.SCOPE_PERSONAL)
                    .ownerUserId(personalUserId)
                    .embedding("")
                    .embeddingModel("")
                    .build();
            channelAiKnowledgeMapper.insert(item);
        }
        return Map.of("before", before, "after", cleaned.size(), "merged", true);
    }

    /**
     * 30 秒官网一键建库：抓取企业官网公开页面，用租户大模型提炼 4 份结构化外贸基础资料写入知识库
     */
    public Map<String, Object> bootstrapKnowledgeFromWebsite(String rawUrl) {
        ChannelAiConfigDO cfg = getConfig();
        if (StrUtil.isBlank(cfg.getLlmBaseUrl()) || StrUtil.isBlank(cfg.getLlmApiKey()) || StrUtil.isBlank(cfg.getLlmModel())) {
            throw exception(AI_LLM_FAIL, "请先在 AI 助手配置大模型 API Key");
        }
        cn.iocoder.yudao.module.channel.service.research.WebsiteFetcher fetcher =
                new cn.iocoder.yudao.module.channel.service.research.WebsiteFetcher(List.of());
        List<cn.iocoder.yudao.module.channel.service.research.WebsiteFetcher.Page> pages;
        try {
            java.net.URI root = cn.iocoder.yudao.module.channel.service.research.WebsiteFetcher.normalize(rawUrl);
            pages = fetcher.fetchSiteWithFallback(root);
        } catch (Exception e) {
            throw exception(AI_LLM_FAIL, "官网抓取失败：" + StrUtil.blankToDefault(e.getMessage(), "请检查网址是否可公开访问"));
        }
        if (pages == null || pages.isEmpty()) {
            throw exception(AI_LLM_FAIL, "未能从该官网读取到有效正文内容");
        }
        StringBuilder siteText = new StringBuilder();
        for (cn.iocoder.yudao.module.channel.service.research.WebsiteFetcher.Page p : pages) {
            if (siteText.length() >= 9000) {
                break;
            }
            siteText.append("【页面】").append(StrUtil.nullToEmpty(p.title())).append(" (").append(p.url()).append(")\n")
                    .append(StrUtil.maxLength(StrUtil.nullToEmpty(p.text()), 2500)).append("\n\n");
        }
        String sys = "你是资深外贸 B2B 销售顾问。请根据以下企业官网公开文本，为 AI 外贸数字员工整理 4 份简洁实用的知识库草稿。\n"
                + "请严格按照以下 4 个分隔标题输出（不要使用 JSON，不要编造官网未提及的具体价格或证书编号，未知项请写「[待补充]」）：\n"
                + "===工厂实力与资质认证===\n（公司简介、成立年份、工厂规模/产能、核心优势、资质认证、OEM/ODM能力）\n"
                + "===主营产品与起订量(MOQ)===\n（主营产品系列、核心卖点、适用行业/场景、MOQ 与包装规格）\n"
                + "===样品、交期与付款条款===\n（打样政策、常规生产交期、贸易条款 FOB/CIF/EXW、付款方式与售后保障）\n"
                + "===海外买家常见问题(FAQ)===\n（提炼 4-6 条海外买家最可能问的高频 Q&A）";
        LlmClient.Result r;
        try {
            r = LlmClient.chat(cfg.getLlmBaseUrl(), cfg.getLlmApiKey(), cfg.getLlmModel(),
                    List.of(LlmClient.Message.system(sys), LlmClient.Message.user(siteText.toString())), 0.2);
        } catch (LlmClient.LlmException e) {
            throw exception(AI_LLM_FAIL, e.getMessage());
        }
        String out = StrUtil.nullToEmpty(r.content());
        String[][] specs = new String[][]{
                {"工厂实力与资质认证", "certificate"},
                {"主营产品与起订量(MOQ)", "product"},
                {"样品、交期与付款条款", "price"},
                {"海外买家常见问题(FAQ)", "other"}
        };
        List<String> createdTitles = new ArrayList<>();
        for (int i = 0; i < specs.length; i++) {
            String title = specs[i][0];
            String cat = specs[i][1];
            String marker = "===" + title + "===";
            int start = out.indexOf(marker);
            if (start < 0) {
                continue;
            }
            int bodyStart = start + marker.length();
            int end = out.length();
            for (int j = i + 1; j < specs.length; j++) {
                int nextIdx = out.indexOf("===" + specs[j][0] + "===", bodyStart);
                if (nextIdx >= 0) {
                    end = Math.min(end, nextIdx);
                }
            }
            String body = out.substring(bodyStart, end).trim();
            if (body.length() < 10) {
                continue;
            }
            saveKnowledge(ChannelAiKnowledgeDO.builder()
                    .type(ChannelAiKnowledgeDO.TYPE_COMPANY)
                    .category(cat)
                    .title(title)
                    .content(StrUtil.maxLength(body, 1500))
                    .enabled(true)
                    .sort(i)
                    .build());
            createdTitles.add(title);
        }
        if (createdTitles.isEmpty() && StrUtil.isNotBlank(out)) {
            saveKnowledge(ChannelAiKnowledgeDO.builder()
                    .type(ChannelAiKnowledgeDO.TYPE_COMPANY)
                    .category("other")
                    .title("官网自动提炼企业资料")
                    .content(StrUtil.maxLength(out.trim(), 2000))
                    .enabled(true)
                    .build());
            createdTitles.add("官网自动提炼企业资料");
        }
        return Map.of("created", createdTitles.size(), "pages", pages.size(), "titles", createdTitles);
    }

    // ==================== 语义检索 ====================

    private static final int EMBED_BATCH = 16;

    private static boolean semanticEnabled(ChannelAiConfigDO cfg) {
        return StrUtil.isNotBlank(cfg.getEmbeddingModel()) && StrUtil.isNotBlank(cfg.getLlmBaseUrl())
                && StrUtil.isNotBlank(cfg.getLlmApiKey());
    }

    private static Long currentUserId() {
        try {
            return cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils.getLoginUserId();
        } catch (Exception e) {
            return null;
        }
    }

    private static String embedText(ChannelAiKnowledgeDO k) {
        return StrUtil.maxLength(StrUtil.nullToEmpty(k.getTitle()) + "\n" + StrUtil.nullToEmpty(k.getContent()), 4000);
    }

    /** 为条目生成向量并保存，按 token 扣AI 用量；返回处理的条数 */
    private int embedKnowledge(ChannelAiConfigDO cfg, List<ChannelAiKnowledgeDO> items, Long userId) {
        int tokens = 0;
        for (int i = 0; i < items.size(); i += EMBED_BATCH) {
            List<ChannelAiKnowledgeDO> batch = items.subList(i, Math.min(items.size(), i + EMBED_BATCH));
            LlmClient.Embeddings e = LlmClient.embed(cfg.getLlmBaseUrl(), cfg.getLlmApiKey(), cfg.getEmbeddingModel(),
                    batch.stream().map(ChannelAiService::embedText).toList());
            for (int j = 0; j < batch.size(); j++) {
                ChannelAiKnowledgeDO k = batch.get(j);
                k.setEmbedding(VectorMath.toJson(e.vectors().get(j))).setEmbeddingModel(cfg.getEmbeddingModel());
                channelAiKnowledgeMapper.updateById(new ChannelAiKnowledgeDO().setId(k.getId())
                        .setEmbedding(k.getEmbedding()).setEmbeddingModel(k.getEmbeddingModel()));
            }
            tokens += e.tokens();
        }
        if (!items.isEmpty()) {
            channelAiUsageService.consume("knowledge", null, userId, Math.max(tokens, 1), "知识库向量化");
        }
        return items.size();
    }

    /** 配置了向量模型且有余额时为这些条目生成向量；失败只记日志（之后可在知识库里「建立语义索引」补上） */
    public void embedQuietly(List<ChannelAiKnowledgeDO> items) {
        ChannelAiConfigDO cfg = getConfig();
        if (items.isEmpty() || !semanticEnabled(cfg) || !channelAiUsageService.hasBalance()) {
            return;
        }
        try {
            embedKnowledge(cfg, items, currentUserId());
        } catch (Exception e) {
            log.warn("[embedQuietly][{} 条生成向量失败，暂按关键词检索] {}", items.size(), e.getMessage());
        }
    }

    /** 为还没有向量（或向量模型已更换）的启用条目建索引，返回处理条数 */
    public int reindexKnowledge(Long userId) {
        ChannelAiConfigDO cfg = getConfig();
        if (!semanticEnabled(cfg)) {
            throw exception(AI_EMBEDDING_NOT_CONFIGURED);
        }
        List<ChannelAiKnowledgeDO> todo = channelAiKnowledgeMapper.selectEnabled().stream()
                .filter(k -> !cfg.getEmbeddingModel().equals(k.getEmbeddingModel()) || StrUtil.isBlank(k.getEmbedding()))
                .toList();
        try {
            return embedKnowledge(cfg, todo, userId);
        } catch (LlmClient.LlmException e) {
            throw exception(AI_LLM_FAIL, e.getMessage());
        }
    }

    /** 语义得分 + 消耗的 token；未配置向量模型或调用失败时返回 null（退回关键词检索） */
    private record Semantic(Map<Long, Double> scores, int tokens, float[] query) {
    }

    private Semantic semanticScores(ChannelAiConfigDO cfg, List<ChannelAiKnowledgeDO> all, String text) {
        if (!semanticEnabled(cfg) || StrUtil.isBlank(text)) {
            return null;
        }
        List<ChannelAiKnowledgeDO> indexed = all.stream()
                .filter(k -> cfg.getEmbeddingModel().equals(k.getEmbeddingModel()) && StrUtil.isNotBlank(k.getEmbedding()))
                .toList();
        if (indexed.isEmpty()) {
            return null;
        }
        try {
            LlmClient.Embeddings e = LlmClient.embed(cfg.getLlmBaseUrl(), cfg.getLlmApiKey(), cfg.getEmbeddingModel(),
                    List.of(StrUtil.maxLength(text, 4000)));
            float[] q = e.vectors().get(0);
            Map<Long, Double> scores = new HashMap<>();
            for (ChannelAiKnowledgeDO k : indexed) {
                scores.put(k.getId(), VectorMath.cosine(q, VectorMath.parse(k.getEmbedding())));
            }
            return new Semantic(scores, e.tokens(), q);
        } catch (Exception ex) {
            log.warn("[semanticScores][向量检索失败，退回关键词检索] {}", ex.getMessage());
            return null;
        }
    }

    /** 检索测试：返回命中的条目及得分（知识库页面「检索测试」） */
    public List<Map<String, Object>> searchKnowledge(Long userId, String q) {
        ChannelAiConfigDO cfg = getConfig();
        List<ChannelAiKnowledgeDO> all = channelAiKnowledgeMapper.selectEnabledFor(userId);
        Semantic sem = semanticEnabled(cfg) && channelAiUsageService.hasBalance() ? semanticScores(cfg, all, q) : null;
        if (sem != null) {
            channelAiUsageService.consume("knowledge", null, userId, Math.max(sem.tokens(), 1), "知识库检索测试");
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (AiPromptBuilder.Hit h : AiPromptBuilder.rank(all, q, sem == null ? null : sem.scores())) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", h.knowledge().getId());
            m.put("type", h.knowledge().getType());
            m.put("scope", h.knowledge().isPersonal() ? ChannelAiKnowledgeDO.SCOPE_PERSONAL : ChannelAiKnowledgeDO.SCOPE_ENTERPRISE);
            m.put("category", h.knowledge().getCategory());
            m.put("title", h.knowledge().getTitle());
            m.put("content", StrUtil.maxLength(h.knowledge().getContent(), 200));
            m.put("keywordScore", h.keywordScore());
            m.put("semanticScore", Math.round(h.semanticScore() * 1000) / 1000.0);
            m.put("score", Math.round(h.score() * 100) / 100.0);
            m.put("semantic", sem != null);
            out.add(m);
            if (out.size() >= 10) {
                break;
            }
        }
        return out;
    }

    public void deleteKnowledge(Long id) {
        ChannelAiKnowledgeDO old = channelAiKnowledgeMapper.selectById(id);
        if (old == null || old.isPersonal()) {
            throw exception(AI_KNOWLEDGE_NOT_EXISTS);
        }
        channelAiKnowledgeMapper.deleteById(id);
    }

    public List<ChannelAiForbiddenWordDO> listForbidden() {
        return channelAiForbiddenWordMapper.selectList();
    }

    public Long saveForbidden(ChannelAiForbiddenWordDO w) {
        if (StrUtil.isBlank(w.getWord())) {
            throw exception(AI_FORBIDDEN_EMPTY);
        }
        w.setWord(w.getWord().trim());
        ChannelAiForbiddenWordDO same = channelAiForbiddenWordMapper.selectByWord(w.getWord());
        if (same != null && !Objects.equals(same.getId(), w.getId())) {
            throw exception(AI_FORBIDDEN_EXISTS);
        }
        if (w.getEnabled() == null) {
            w.setEnabled(true);
        }
        if (w.getId() == null) {
            channelAiForbiddenWordMapper.insert(w);
        } else {
            channelAiForbiddenWordMapper.updateById(w);
        }
        return w.getId();
    }

    public void deleteForbidden(Long id) {
        channelAiForbiddenWordMapper.deleteById(id);
    }

    // ==================== 生成 ====================

    /** 一次生成的结果 */
    /**
     * @param intent      咨询意图（模型在回复第一行给出的分类），可能为空
     * @param supportType 转人工时的看板分类（handoff、missing、permission、crisis、other）
     */
    /** files：AI 决定一并发送的企业云盘文件；ruleCode / policyVersion / evidenceSummary 为内部追溯字段（客户不可见） */
    public record Generated(String content, boolean handoff, String forbidden, int promptTokens, int completionTokens, String model,
                            int knowledgeHits, String question, String intent, String supportType, List<ChannelCloudFileDO> files,
                            String ruleCode, String policyVersion, String evidenceSummary, Integer suggestedStage) {
        public Generated(String content, boolean handoff, String forbidden, int promptTokens, int completionTokens, String model,
                         int knowledgeHits, String question, String intent, String supportType, List<ChannelCloudFileDO> files) {
            this(content, handoff, forbidden, promptTokens, completionTokens, model, knowledgeHits, question, intent,
                    supportType, files, null, null, null, null);
        }
    }

    /** 回复里的发送文件标记 */
    private static final Pattern SEND_FILE = Pattern.compile("\\[SEND_FILE:\\s*(\\d+)\\s*]");

    @Resource
    private cn.iocoder.yudao.module.channel.service.cloud.ChannelCloudFileService channelCloudFileService;

    /** 邮件：AI 选的云盘文件转成附件编号 */
    private List<Long> mailAttachments(Generated g, Long userId) {
        List<Long> ids = new ArrayList<>();
        for (ChannelCloudFileDO f : g.files()) {
            ids.add(mailService.attachStoredFile(userId, f.getName(), f.getMimeType(), f.getSize(), f.getUrl()));
        }
        return ids;
    }

    /** WhatsApp / Messenger：文字发出后逐个发送 AI 选的文件；单个失败只记日志 */
    private void sendWaFiles(Generated g, Long userId, Long conversationId) {
        for (ChannelCloudFileDO f : g.files()) {
            try {
                byte[] bytes = channelCloudFileService.content(f);
                var m = whatsAppService.sendMedia(userId, conversationId,
                        new cn.iocoder.yudao.module.channel.service.file.BytesMultipartFile(f.getName(), f.getMimeType(), bytes), null);
                if (m != null && m.getId() != null) {
                    channelWaMessageMapper.updateById(new ChannelWaMessageDO().setId(m.getId()).setAiGenerated(true));
                }
            } catch (Exception e) {
                log.warn("[sendWaFiles][会话 {} 发送文件 {} 失败] {}", conversationId, f.getName(), e.getMessage());
            }
        }
    }

    /** 没有自动发出（起草、转人工）时，把 AI 建议的附件写在草稿末尾，方便业务员一起发 */
    private static String withFileNote(String content, Generated g) {
        if (g.files().isEmpty()) {
            return content;
        }
        return StrUtil.nullToEmpty(content) + "\n\n（AI 建议附上云盘文件：" + g.files().stream().map(ChannelCloudFileDO::getName)
                .collect(java.util.stream.Collectors.joining("、")) + "）";
    }

    /**
     * 允许联网报价：客户在问价格、企业资料里又没有价格时，联网检索公开市场参考价附在提示里。
     * AI 只能把它当作市场参考区间说明，并注明以正式报价为准。
     */
    private String webQuoteBlock(ChannelAiConfigDO cfg, String customerText, String system) {
        ChannelAgentSettings.Skills skills = ChannelAgentSettings.skills(cfg);
        if (!skills.isQuote() || !skills.isWebQuote() || StrUtil.isBlank(cfg.getSearchApiKey())
                || !WebSearchClient.asksPrice(customerText)) {
            return "";
        }
        int i = system.lastIndexOf("## 企业资料");
        if (WebSearchClient.hasPrice(i < 0 ? system : system.substring(i))) {
            return ""; // 企业资料里有价格，以资料为准
        }
        String company = ChannelAgentSettings.company(cfg).getIndustry();
        String query = StrUtil.maxLength(StrUtil.trim(customerText).replaceAll("\\s+", " "), 300) + " wholesale price per unit"
                + (StrUtil.isBlank(company) ? "" : " " + company);
        List<WebSearchClient.Hit> hits = WebSearchClient.search(cfg.getSearchBaseUrl(), cfg.getSearchApiKey(), query);
        if (hits.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder("\n\n## 公开市场参考价（联网检索，仅供参考）\n")
                .append("企业资料里没有这次询问的价格。可以参考下列公开信息，给客户一个大致的市场价格区间，")
                .append("必须说明这是市场参考价、最终价格以我们的正式报价为准，并询问数量、规格等信息以便正式报价；")
                .append("不要编造下列信息里没有的数字，不要提及信息来源网站。\n");
        for (WebSearchClient.Hit h : hits) {
            sb.append("- ").append(h.title()).append("：").append(h.content()).append("\n");
        }
        return sb.toString();
    }

    /** 配技能「AI 发送文件」开启时，列出可以发送的文件，告诉 AI 怎么标记 */
    private String fileBlock(ChannelAiConfigDO cfg, List<ChannelCloudFileDO> files) {
        if (files.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder("\n\n## 可以发给客户的资料文件\n")
                .append("客户明确需要或明显会用到下列资料（报价单、产品目录、参数表、证书等）时，在回复正文的最后单独一行写 [SEND_FILE:编号]，")
                .append("系统会把文件作为附件发出。一次最多 3 个，只发和客户需求直接相关的；正文里可以说「附件是……」，不要写文件链接；")
                .append("没有合适的文件就不要写标记。\n");
        for (ChannelCloudFileDO f : files) {
            sb.append("- 编号 ").append(f.getId()).append("：").append(f.getName());
            if (StrUtil.isNotBlank(f.getDescription())) {
                sb.append("（").append(f.getDescription()).append("）");
            }
            sb.append("\n");
        }
        return sb.toString();
    }

    /** 构建当前买家完整已确认档案（含客户性质、标签、表单来源、需求产品、当前阶段、已上传图纸状态与最新订单记录） */
    private SalesRuleEngine.CustomerContext buildCustomerContext(ChannelAiConfigDO cfg, Long customerId,
                                                                 List<LlmClient.Message> history, boolean hasUploadedFile,
                                                                 boolean hasSendableCatalog, String knowledgeText) {
        CrmCustomerDO c = customerId == null ? null : customerMapper.selectById(customerId);
        String natureName = null;
        List<String> tagNames = List.of();
        String latestOrderStatus = null;
        String sourceLabel = null;
        if (c != null) {
            if (c.getNatureId() != null && c.getNatureId() > 0) {
                try {
                    var nature = crmCustomerNatureMapper.selectById(c.getNatureId());
                    if (nature != null && StrUtil.isNotBlank(nature.getName())) {
                        natureName = nature.getName().trim();
                    }
                } catch (Exception ignored) {
                }
            }
            if (c.getTagIds() != null && !c.getTagIds().isEmpty()) {
                try {
                    tagNames = crmTagMapper.selectBatchIds(c.getTagIds()).stream()
                            .map(cn.iocoder.yudao.module.crm.dal.dataobject.tag.CrmTagDO::getName)
                            .filter(StrUtil::isNotBlank)
                            .map(String::trim)
                            .toList();
                } catch (Exception ignored) {
                }
            }
            if (c.getSource() != null) {
                try {
                    sourceLabel = cn.iocoder.yudao.framework.dict.core.DictFrameworkUtils
                            .parseDictDataLabel("crm_customer_source", c.getSource());
                } catch (Exception ignored) {
                }
            }
            try {
                List<cn.iocoder.yudao.module.crm.dal.dataobject.contract.CrmContractDO> orders =
                        crmContractMapper.selectList(new cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX<cn.iocoder.yudao.module.crm.dal.dataobject.contract.CrmContractDO>()
                                .eq(cn.iocoder.yudao.module.crm.dal.dataobject.contract.CrmContractDO::getCustomerId, c.getId())
                                .orderByDesc(cn.iocoder.yudao.module.crm.dal.dataobject.contract.CrmContractDO::getId)
                                .last("LIMIT 1"));
                if (!orders.isEmpty()) {
                    var ord = orders.get(0);
                    String audit = Objects.equals(ord.getAuditStatus(), 20) ? "已确认生效" : "已登记处理中";
                    latestOrderStatus = StrUtil.blankToDefault(ord.getName(), ord.getNo()) + "（" + audit
                            + (StrUtil.isNotBlank(ord.getRemark()) ? " · " + StrUtil.maxLength(ord.getRemark().trim(), 80) : "") + "）";
                }
            } catch (Exception ignored) {
            }
        }
        String lastAssistant = "";
        if (history != null) {
            for (int i = history.size() - 1; i >= 0; i--) {
                if ("assistant".equals(history.get(i).role())) {
                    lastAssistant = StrUtil.nullToEmpty(history.get(i).content());
                    break;
                }
            }
        }
        return SalesRuleEngine.CustomerContext.builder()
                .customerName(c == null ? null : c.getName())
                .companyName(c == null ? null : c.getCompanyName())
                .countryCode(c == null ? null : c.getCountryCode())
                .stage(c == null ? null : c.getStage())
                .sourceLabel(sourceLabel)
                .formSource(c == null ? null : c.getFormSource())
                .demandProduct(c == null ? null : c.getDemandProduct())
                .natureName(natureName)
                .tagNames(tagNames)
                .remark(c == null ? null : c.getRemark())
                .latestOrderStatus(latestOrderStatus)
                .hasUploadedDrawingOrFile(hasUploadedFile)
                .lastOutboundText(lastAssistant)
                .quoteEnabled(ChannelAgentSettings.skills(cfg).isQuote())
                .hasSendableCatalog(hasSendableCatalog)
                .knowledgeText(knowledgeText)
                .build();
    }

    /**
     * 客户明确要求停止联系（R24 / 退订）：
     * 1) 写入发送抑制黑名单；2) 终止 7 轮未回复智能触达；3) 跳过所有待发送的客户唤醒任务；4) 取消延迟队列与旧自动草稿。
     */
    public void cancelPendingMarketingForOptOut(String channel, Long refId, Long messageId) {
        Long customerId = null;
        String address = null;
        String rawText = "客户明确要求停止联系";
        if (ChannelAiDraftDO.CHANNEL_MAIL.equals(channel)) {
            ChannelMailMessageDO m = messageId != null ? mailService.getMessageInternal(messageId)
                    : (refId != null ? mailService.getMessageInternal(refId) : null);
            if (m != null) {
                customerId = m.getCustomerId();
                address = m.getFromAddress();
                rawText = StrUtil.maxLength(StrUtil.blankToDefault(m.getTextBody(), m.getSubject()), 200);
            }
        } else if (refId != null) {
            ChannelWaConversationDO conv = whatsAppService.getConversationInternal(refId);
            if (conv != null) {
                customerId = conv.getCustomerId();
                address = conv.getWaId();
                try {
                    channelWaConversationMapper.updateById(
                            new ChannelWaConversationDO().setId(conv.getId()).setAiEnabled(false).setPrivateAiEnabled(false));
                } catch (Exception ignored) {
                }
            }
        }
        if (StrUtil.isNotBlank(address)) {
            try {
                channelSendPolicyService.add(channel, address,
                        cn.iocoder.yudao.module.channel.dal.dataobject.policy.ChannelSuppressionDO.REASON_UNSUBSCRIBE,
                        rawText, null);
            } catch (Exception ignored) {
            }
        }
        // 严禁换渠道追发（R24）：同步将该客户档案下已登记的邮箱、WhatsApp/手机号一并写入对应渠道抑制名单，并关闭客户 AI 自动托管
        if (customerId != null) {
            try {
                CrmCustomerDO cust = customerMapper.selectById(customerId);
                if (cust != null) {
                    if (Boolean.TRUE.equals(cust.getAiHosted())) {
                        customerMapper.updateById(new CrmCustomerDO().setId(cust.getId()).setAiHosted(false));
                    }
                    if (StrUtil.isNotBlank(cust.getEmail()) && cust.getEmail().contains("@")) {
                        try {
                            channelSendPolicyService.add(ChannelAiDraftDO.CHANNEL_MAIL, cust.getEmail(),
                                    cn.iocoder.yudao.module.channel.dal.dataobject.policy.ChannelSuppressionDO.REASON_UNSUBSCRIBE,
                                    rawText, null);
                        } catch (Exception ignored) {
                        }
                    }
                    for (String phone : List.of(StrUtil.nullToEmpty(cust.getWhatsapp()), StrUtil.nullToEmpty(cust.getMobile()))) {
                        if (phone.replaceAll("\\D", "").length() >= 6) {
                            try {
                                channelSendPolicyService.add(ChannelAiDraftDO.CHANNEL_WHATSAPP, phone,
                                        cn.iocoder.yudao.module.channel.dal.dataobject.policy.ChannelSuppressionDO.REASON_UNSUBSCRIBE,
                                        rawText, null);
                            } catch (Exception ignored) {
                            }
                        }
                    }
                }
            } catch (Exception ignored) {
            }
        }
        if (customerId != null && channelOutreachService != null) {
            try {
                channelOutreachService.markDoNotContact(null, customerId, "客户明确拒绝联系（R24），自动终止营销与触达");
            } catch (Exception ignored) {
            }
        }
        if (customerId != null || StrUtil.isNotBlank(address)) {
            try {
                com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<cn.iocoder.yudao.module.channel.dal.dataobject.reactivate.ChannelReactivateItemDO> rw =
                        new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<cn.iocoder.yudao.module.channel.dal.dataobject.reactivate.ChannelReactivateItemDO>()
                                .in(cn.iocoder.yudao.module.channel.dal.dataobject.reactivate.ChannelReactivateItemDO::getStatus,
                                        List.of(cn.iocoder.yudao.module.channel.dal.dataobject.reactivate.ChannelReactivateItemDO.STATUS_GENERATING,
                                                cn.iocoder.yudao.module.channel.dal.dataobject.reactivate.ChannelReactivateItemDO.STATUS_DRAFT,
                                                cn.iocoder.yudao.module.channel.dal.dataobject.reactivate.ChannelReactivateItemDO.STATUS_APPROVED))
                                .set(cn.iocoder.yudao.module.channel.dal.dataobject.reactivate.ChannelReactivateItemDO::getStatus,
                                        cn.iocoder.yudao.module.channel.dal.dataobject.reactivate.ChannelReactivateItemDO.STATUS_SKIPPED)
                                .set(cn.iocoder.yudao.module.channel.dal.dataobject.reactivate.ChannelReactivateItemDO::getReasonDetail,
                                        "客户已明确拒绝联系（R24），系统自动撤销待发唤醒任务");
                final Long cid = customerId;
                final String addr = address;
                if (cid != null && StrUtil.isNotBlank(addr)) {
                    rw.and(w -> w.eq(cn.iocoder.yudao.module.channel.dal.dataobject.reactivate.ChannelReactivateItemDO::getCustomerId, cid)
                            .or().eq(cn.iocoder.yudao.module.channel.dal.dataobject.reactivate.ChannelReactivateItemDO::getRecipient, addr));
                } else if (cid != null) {
                    rw.eq(cn.iocoder.yudao.module.channel.dal.dataobject.reactivate.ChannelReactivateItemDO::getCustomerId, cid);
                } else {
                    rw.eq(cn.iocoder.yudao.module.channel.dal.dataobject.reactivate.ChannelReactivateItemDO::getRecipient, addr);
                }
                channelReactivateItemMapper.update(
                        new cn.iocoder.yudao.module.channel.dal.dataobject.reactivate.ChannelReactivateItemDO(), rw);
            } catch (Exception ignored) {
            }
        }
        if (refId != null) {
            try {
                channelAiDeferredMapper.supersede(channel, refId);
                channelAiDraftMapper.discardPendingAutoDraftsForRef(channel, refId);
            } catch (Exception ignored) {
            }
        }
    }

    /**
     * 生成回复。handlerUserId 是这次回复代表的业务员（会话的处理人 / 邮箱所属人 / 点「AI 起草」的人），
     * 决定能用到哪些个人物料；公司物料所有人都能用。
     */
    private Generated generate(ChannelAiConfigDO cfg, String channel, String customerText, List<LlmClient.Message> history, Long handlerUserId) {
        return generate(cfg, channel, customerText, history, handlerUserId, null, false);
    }

    private Generated generate(ChannelAiConfigDO cfg, String channel, String customerText, List<LlmClient.Message> history, Long handlerUserId, Long customerId) {
        return generate(cfg, channel, customerText, history, handlerUserId, customerId, false);
    }

    private Generated generate(ChannelAiConfigDO cfg, String channel, String customerText, List<LlmClient.Message> history,
                               Long handlerUserId, Long customerId, boolean hasUploadedFile) {
        ChannelAiSalesPolicyService.ActivePolicy activePolicy = salesPolicyService.getActivePolicy();
        List<ChannelAiKnowledgeDO> knowledge = channelAiKnowledgeMapper.selectEnabledFor(handlerUserId);
        Semantic sem = semanticScores(cfg, knowledge, customerText);
        List<ChannelCloudFileDO> sendable = ChannelAgentSettings.skills(cfg).isSendFiles() ? channelCloudFileService.aiSendable() : List.of();
        AiPromptBuilder.MemoryPick memPick = AiPromptBuilder.pickMemories(knowledge);
        String pickedKnowledge = AiPromptBuilder.pickKnowledge(knowledge, customerText, sem == null ? null : sem.scores(), memPick.injectedIds());

        SalesRuleEngine.CustomerContext customerCtx = buildCustomerContext(
                cfg, customerId, history, hasUploadedFile, !sendable.isEmpty(), pickedKnowledge);
        SalesRuleEngine.Evaluation eval = SalesRuleEngine.evaluate(customerText, history, customerCtx, activePolicy.rules());

        String system = AiPromptBuilder.systemPrompt(cfg, knowledge, customerText, channel,
                sem == null ? null : sem.scores(), activePolicy, eval);
        String webQuote = webQuoteBlock(cfg, customerText, system);
        system = system + webQuote
                + channelAiCaseService.promptBlock(customerText, sem == null ? null : sem.query()) + fileBlock(cfg, sendable);
        List<LlmClient.Message> messages = new ArrayList<>();
        messages.add(LlmClient.Message.system(system));
        messages.addAll(history);
        LlmClient.Result r;
        try {
            r = LlmClient.chat(cfg.getLlmBaseUrl(), cfg.getLlmApiKey(), cfg.getLlmModel(), messages, TEMPERATURE);
        } catch (LlmClient.LlmException e) {
            throw exception(AI_LLM_FAIL, e.getMessage());
        }
        boolean handoff = AiPromptBuilder.isHandoff(r.content());
        String intent = AiPromptBuilder.intent(r.content());
        String supportType = handoff ? AiPromptBuilder.handoffType(r.content()) : null;
        String content = handoff ? "" : AiPromptBuilder.stripIntent(r.content());
        List<ChannelCloudFileDO> files = new ArrayList<>();
        java.util.regex.Matcher fm = SEND_FILE.matcher(content);
        while (fm.find() && files.size() < 3) {
            long id = Long.parseLong(fm.group(1));
            sendable.stream().filter(f -> f.getId() == id && !files.contains(f)).findFirst().ifPresent(files::add);
        }
        content = SEND_FILE.matcher(content).replaceAll("").replaceAll("\\n{3,}", "\n\n").trim();

        String evidenceSummary = eval.evidenceSummary();
        if (!handoff) {
            SalesRuleEngine.OutboundCheck outboundCheck = SalesRuleEngine.validateOutbound(
                    content, eval, customerCtx, StrUtil.isNotBlank(webQuote));
            content = outboundCheck.cleanedContent();
            if (outboundCheck.blocked()) {
                handoff = true;
                supportType = StrUtil.blankToDefault(outboundCheck.handoffType(), "handoff");
                content = "";
                files.clear();
                evidenceSummary = StrUtil.maxLength(
                        (StrUtil.isBlank(evidenceSummary) ? "" : evidenceSummary + "；") + outboundCheck.blockReason(), 480);
            }
        }

        String hit = handoff ? null : AiPromptBuilder.firstForbidden(content,
                channelAiForbiddenWordMapper.selectEnabled().stream().map(ChannelAiForbiddenWordDO::getWord).toList());
        int embedTokens = sem == null ? 0 : sem.tokens(); // 检索用的向量 token 一并计入本次消耗
        int hits = AiPromptBuilder.rank(knowledge, customerText, sem == null ? null : sem.scores()).size();
        return new Generated(content, handoff, hit, r.promptTokens() + embedTokens, r.completionTokens(), cfg.getLlmModel(),
                hits, StrUtil.maxLength(StrUtil.trim(customerText), 250), intent, supportType, files,
                eval.primaryRuleCode(), activePolicy.versionTag(), evidenceSummary, eval.suggestedNextStage());
    }

    /** 邮件往来 → 对话历史：客户来信为 user，我方回复为 assistant */
    private List<LlmClient.Message> mailHistory(ChannelMailMessageDO m) {
        List<ChannelMailMessageDO> thread = mailService.getThreadInternal(m);
        List<ChannelMailMessageDO> recent = thread.subList(Math.max(0, thread.size() - MAIL_HISTORY), thread.size());
        List<LlmClient.Message> list = new ArrayList<>();
        for (ChannelMailMessageDO t : recent) {
            String body = StrUtil.isNotBlank(t.getTextBody()) ? t.getTextBody() : HtmlText.toText(t.getHtmlBody());
            body = HtmlText.snippet(body, null, HISTORY_CHARS);
            String text = "主题：" + StrUtil.nullToEmpty(t.getSubject()) + "\n" + body;
            list.add(t.getDirection() == ChannelMailMessageDO.DIRECTION_IN ? LlmClient.Message.user(text) : LlmClient.Message.assistant(body));
        }
        if (list.isEmpty() || !"user".equals(list.get(list.size() - 1).role())) {
            list.add(LlmClient.Message.user("主题：" + StrUtil.nullToEmpty(m.getSubject()) + "\n"
                    + HtmlText.snippet(m.getTextBody(), m.getHtmlBody(), HISTORY_CHARS)));
        }
        return list;
    }

    private List<LlmClient.Message> waHistory(Long conversationId) {
        List<LlmClient.Message> list = new ArrayList<>();
        for (ChannelWaMessageDO t : whatsAppService.getRecentMessagesInternal(conversationId, WA_HISTORY)) {
            String text = StrUtil.blankToDefault(t.getTextBody(), "[" + t.getType() + "]");
            if (t.getDirection() == ChannelWaMessageDO.DIRECTION_IN && StrUtil.isNotBlank(t.getSenderName())) {
                text = t.getSenderName() + "：" + text; // 群聊：标出是哪位成员说的
            }
            if (list.size() > 0 && list.get(list.size() - 1).role().equals(t.getDirection() == ChannelWaMessageDO.DIRECTION_IN ? "user" : "assistant")) {
                LlmClient.Message last = list.remove(list.size() - 1); // 连续同一方的消息合并
                list.add(new LlmClient.Message(last.role(), last.content() + "\n" + text));
            } else {
                list.add(t.getDirection() == ChannelWaMessageDO.DIRECTION_IN ? LlmClient.Message.user(text) : LlmClient.Message.assistant(text));
            }
        }
        return list;
    }

    private static String lastUserText(List<LlmClient.Message> history) {
        for (int i = history.size() - 1; i >= 0; i--) {
            if ("user".equals(history.get(i).role())) {
                return history.get(i).content();
            }
        }
        return "";
    }

    // ==================== 智能体测试对话 ====================

    /**
     * 测试数字员工：用当前的人设、知识库、话术规则回复一段模拟的客户对话，不保存记录，按 token 扣点。
     *
     * @param channel  mail 或 whatsapp（会话），影响回复格式
     * @param messages 对话历史，role 为 user（客户）或 assistant（数字员工）
     */
    public Map<String, Object> testReply(Long userId, String channel, List<LlmClient.Message> messages) {
        ChannelAiConfigDO cfg = getConfig();
        String ch = ChannelAiDraftDO.CHANNEL_MAIL.equals(channel) ? ChannelAiDraftDO.CHANNEL_MAIL : ChannelAiDraftDO.CHANNEL_WHATSAPP;
        List<LlmClient.Message> history = messages.stream()
                .filter(m -> StrUtil.isNotBlank(m.content()) && ("user".equals(m.role()) || "assistant".equals(m.role())))
                .map(m -> new LlmClient.Message(m.role(), StrUtil.maxLength(m.content(), HISTORY_CHARS))).toList();
        if (history.isEmpty() || !"user".equals(history.get(history.size() - 1).role())) {
            throw exception(AI_LLM_FAIL, "请先输入客户的问题");
        }
        List<LlmClient.Message> trimmedHistory = history.subList(Math.max(0, history.size() - 20), history.size());
        String userQ = lastUserText(trimmedHistory);
        ChannelAiSalesPolicyService.ActivePolicy activePolicy = salesPolicyService.getActivePolicy();
        SalesRuleEngine.Evaluation preEval = SalesRuleEngine.evaluate(
                userQ, trimmedHistory, buildCustomerContext(cfg, null, trimmedHistory, false, false, ""), activePolicy.rules());
        if (preEval.preAction() != SalesRuleEngine.PreAction.REPLY) {
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("content", "");
            r.put("handoff", false);
            r.put("knowledgeHits", 0);
            r.put("files", List.of());
            r.put("preAction", preEval.preAction().name());
            r.put("ruleCode", preEval.primaryRuleCode());
            r.put("policyVersion", activePolicy.versionTag());
            r.put("evidenceSummary", preEval.evidenceSummary());
            return r;
        }
        Generated g = generate(cfg, ch, userQ, trimmedHistory, userId);
        channelAiUsageService.consume(ch, 0L, userId, g.promptTokens() + g.completionTokens(), "智能体测试对话");
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("content", ChannelAiDraftDO.CHANNEL_MAIL.equals(ch) ? withSignature(g, cfg) : g.content());
        r.put("handoff", g.handoff());
        r.put("forbidden", g.forbidden());
        r.put("knowledgeHits", g.knowledgeHits());
        r.put("files", g.files().stream().map(ChannelCloudFileDO::getName).toList());
        r.put("preAction", SalesRuleEngine.PreAction.REPLY.name());
        r.put("ruleCode", g.ruleCode());
        r.put("policyVersion", g.policyVersion());
        r.put("evidenceSummary", g.evidenceSummary());
        if (g.suggestedStage() != null) {
            r.put("suggestedStage", SalesRuleEngine.stageName(g.suggestedStage()));
        }
        return r;
    }

    // ==================== 手动起草（工作台「AI 起草」按钮） ====================

    private boolean hasInboundMailAttachment(ChannelMailMessageDO m) {
        if (m == null) {
            return false;
        }
        if (Boolean.TRUE.equals(m.getHasAttachments())) {
            return true;
        }
        try {
            if (mailService.getThreadInternal(m).stream()
                    .anyMatch(t -> t.getDirection() == ChannelMailMessageDO.DIRECTION_IN && Boolean.TRUE.equals(t.getHasAttachments()))) {
                return true;
            }
            return m.getId() != null && !channelMailAttachmentMapper.selectListByMessageId(m.getId()).isEmpty();
        } catch (Exception ignored) {
            return false;
        }
    }

    private static boolean hasInboundWaFile(List<ChannelWaMessageDO> messages) {
        return messages != null && messages.stream().anyMatch(x -> x.getDirection() == ChannelWaMessageDO.DIRECTION_IN
                && (StrUtil.isNotBlank(x.getFileUrl()) || StrUtil.isNotBlank(x.getMediaId())
                || List.of("image", "document", "file").contains(StrUtil.nullToEmpty(x.getType()))));
    }

    public ChannelAiDraftDO draftForMail(Long userId, Long messageId) {
        ChannelMailMessageDO m = mailService.getMessage(userId, messageId);
        ChannelAiConfigDO cfg = getConfig();
        List<LlmClient.Message> history = mailHistory(m);
        Generated g = generate(cfg, ChannelAiDraftDO.CHANNEL_MAIL, lastUserText(history), history,
                userId, m.getCustomerId(), hasInboundMailAttachment(m));
        return charge(saveDraft(ChannelAiDraftDO.CHANNEL_MAIL, m.getId(), withFileNote(withSignature(g, cfg), g), g, ChannelAiDraftDO.STATUS_PENDING,
                g.handoff() ? ChannelAiDraftDO.REASON_HANDOFF : g.forbidden() != null ? ChannelAiDraftDO.REASON_FORBIDDEN : ChannelAiDraftDO.REASON_MANUAL,
                g.forbidden()), userId, "邮件起草");
    }

    public ChannelAiDraftDO draftForWhatsApp(Long userId, Long conversationId) {
        ChannelWaConversationRespVO conv = whatsAppService.getConversation(userId, conversationId); // 校验归属
        ChannelAiConfigDO cfg = getConfig();
        List<LlmClient.Message> history = waHistory(conversationId);
        boolean waHasFile = hasInboundWaFile(whatsAppService.getRecentMessagesInternal(conversationId, WA_HISTORY));
        Generated g = generate(cfg, ChannelAiDraftDO.CHANNEL_WHATSAPP, lastUserText(history), history,
                userId, conv == null ? null : conv.getCustomerId(), waHasFile);
        return charge(saveDraft(ChannelAiDraftDO.CHANNEL_WHATSAPP, conversationId, withFileNote(g.content(), g), g, ChannelAiDraftDO.STATUS_PENDING,
                g.handoff() ? ChannelAiDraftDO.REASON_HANDOFF : g.forbidden() != null ? ChannelAiDraftDO.REASON_FORBIDDEN : ChannelAiDraftDO.REASON_MANUAL,
                g.forbidden()), userId, "WhatsApp 起草");
    }

    private static String withSignature(Generated g, ChannelAiConfigDO cfg) {
        if (g.handoff() || StrUtil.isBlank(cfg.getMailSignature())) {
            return g.content();
        }
        return g.content() + "\n\n" + cfg.getMailSignature().trim();
    }

    private ChannelAiDraftDO saveDraft(String channel, Long refId, String content, Generated g, String status,
                                       String reason, String detail) {
        // 同一会话/邮件写入新的待审核草稿前，自动作废旧的待处理草稿，确保始终最多只保留 1 条待审稿（验收 #08）
        if (refId != null && ChannelAiDraftDO.STATUS_PENDING.equals(status)) {
            channelAiDraftMapper.discardAllPendingForRef(channel, refId);
        }
        ChannelAiDraftDO d = ChannelAiDraftDO.builder().channel(channel).refId(refId).content(content).status(status)
                .reason(reason).reasonDetail(StrUtil.maxLength(detail, 250))
                .promptTokens(g.promptTokens()).completionTokens(g.completionTokens()).model(g.model())
                .knowledgeHits(g.knowledgeHits()).question(g.question())
                .supportType(g.handoff() ? g.supportType() : g.forbidden() != null ? "compliance"
                        : ChannelAiDraftDO.REASON_CONDITION.equals(reason) ? "handoff" : null)
                .ruleCode(g.ruleCode())
                .policyVersion(g.policyVersion())
                .evidenceSummary(StrUtil.maxLength(g.evidenceSummary(), 500))
                .build();
        channelAiDraftMapper.insert(d);
        saveIntent(channel, refId, g.intent());
        return d;
    }

    /** 记录咨询意图（只在尚未分类时写入），看板「流量占比」据此统计 */
    private void saveIntent(String channel, Long refId, String intent) {
        if (intent == null || refId == null) {
            return;
        }
        try {
            if (ChannelAiDraftDO.CHANNEL_MAIL.equals(channel)) {
                ChannelMailMessageDO m = mailService.getMessageInternal(refId);
                if (m != null && m.getIntent() == null) {
                    mailService.updateIntentInternal(m.getId(), intent);
                }
            } else {
                ChannelWaConversationDO c = whatsAppService.getConversationInternal(refId);
                if (c != null && c.getIntent() == null) {
                    whatsAppService.updateIntentInternal(c.getId(), intent);
                }
            }
        } catch (Exception e) {
            log.warn("[saveIntent][{} {}] {}", channel, refId, e.getMessage());
        }
    }

    /** 记录本次 AI 用量（不再扣点，费用由客户自己的模型账户承担） */
    private ChannelAiDraftDO charge(ChannelAiDraftDO d, Long userId, String remark) {
        int tokens = (d.getPromptTokens() == null ? 0 : d.getPromptTokens()) + (d.getCompletionTokens() == null ? 0 : d.getCompletionTokens());
        channelAiUsageService.consume(d.getChannel(), d.getId(), userId, tokens, remark);
        if (!ChannelAiDraftDO.REASON_MANUAL.equals(d.getReason())) {
            channelNotifyService.onDraft(d); // 转人工、违禁词、发送失败时提醒业务员
        }
        return d;
    }


    public ChannelAiDraftDO getPendingDraft(String channel, Long refId) {
        ChannelAiDraftDO draft = channelAiDraftMapper.selectLatestPending(channel, refId);
        if (draft == null) {
            return null;
        }
        // 全局渠道关闭时优先级最高：隐藏并清理历史自动草稿，仅保留业务员人工主动点击「AI 起草」生成的草稿
        ChannelAiConfigDO cfg = channelAiConfigMapper.selectCurrent();
        boolean channelOff = ChannelAiDraftDO.CHANNEL_MAIL.equals(channel)
                ? (cfg == null || ChannelAiConfigDO.MODE_OFF.equals(cfg.getMailMode()))
                : (cfg == null || ChannelAiConfigDO.MODE_OFF.equals(cfg.getWaMode()));
        if (channelOff && !ChannelAiDraftDO.REASON_MANUAL.equals(draft.getReason())) {
            // 一次性清理该对象下所有历史自动草稿，防止同一会话残留多条旧草稿逐次冒出
            channelAiDraftMapper.discardPendingAutoDraftsForRef(channel, refId);
            ChannelAiDraftDO remaining = channelAiDraftMapper.selectLatestPending(channel, refId);
            return (remaining != null && ChannelAiDraftDO.REASON_MANUAL.equals(remaining.getReason()))
                    ? remaining : null;
        }
        // 会话未开启「AI 托管」：不再保留/展示该会话的自动草稿（手动点击「AI 起草」的草稿不在此列，由前端在点击当次展示）
        if (ChannelAiDraftDO.CHANNEL_WHATSAPP.equals(channel)
                && !ChannelAiDraftDO.REASON_MANUAL.equals(draft.getReason())) {
            ChannelWaConversationDO conv = whatsAppService.getConversationInternal(refId);
            if (conv != null && !conv.allowsAiReply()) {
                channelAiDraftMapper.discardPendingAutoDraftsForRef(channel, refId);
                return null;
            }
        }
        return draft;
    }

    public PageResult<ChannelAiDraftDO> getDraftPage(PageParam page, String channel, String status) {
        return channelAiDraftMapper.selectPage(page, channel, status);
    }

    /** 业务员采用（已发送）或放弃草稿 */
    public void closeDraft(Long id, boolean used) {
        ChannelAiDraftDO d = channelAiDraftMapper.selectById(id);
        if (d == null) {
            throw exception(AI_DRAFT_NOT_EXISTS);
        }
        channelAiDraftMapper.updateById(new ChannelAiDraftDO().setId(id)
                .setStatus(used ? ChannelAiDraftDO.STATUS_SENT : ChannelAiDraftDO.STATUS_DISCARDED));
    }

    // ==================== 自动处理（收到新消息时，已在对应租户上下文中调用） ====================

    public void handleMailInbound(Long messageId) {
        handleMailInbound(messageId, false);
    }

    /** @param afterWait 是否为「业务员优先」等待到期后的处理（不再重新等待） */
    public void handleMailInbound(Long messageId, boolean afterWait) {
        ChannelAiConfigDO cfg = channelAiConfigMapper.selectCurrent();
        if (cfg == null || ChannelAiConfigDO.MODE_OFF.equals(cfg.getMailMode())) {
            return;
        }
        ChannelMailMessageDO m = mailService.getMessageInternal(messageId);
        if (m == null || m.getDirection() != ChannelMailMessageDO.DIRECTION_IN || NO_REPLY.matcher(StrUtil.nullToEmpty(m.getFromAddress())).find()) {
            return;
        }
        ChannelMailAccountDO account = mailService.getAccountInternal(m.getAccountId());
        if (account == null || StrUtil.equalsIgnoreCase(account.getEmail(), m.getFromAddress())) {
            return;
        }
        // 营销/平台通知邮件不生成 AI 草稿（AI-01）：否则 AI 会写「这是营销邮件，无需处理」，
        // 既消耗 token，又把「待确认」堆满，业务员还得逐条忽略
        if (MailSenderNoise.isMarketingMail(m.getFromAddress(), m.getSubject())) {
            log.info("[handleMailInbound][{}] 营销/通知邮件，跳过 AI 自动处理: {} <{}>", messageId,
                    StrUtil.maxLength(m.getSubject(), 120), m.getFromAddress());
            return;
        }
        Decision wt = workTime(cfg.getMailMode(), afterWait);
        if (Decision.DEFER.equals(wt.action())) {
            defer(ChannelAiDraftDO.CHANNEL_MAIL, m.getId(), m.getId(), wt.deferSeconds());
            return;
        }
        String dedupKey = inboundDedupKey(ChannelAiDraftDO.CHANNEL_MAIL, m.getId(), m.getId());
        if (!tryAcquireInboundSlot(dedupKey)) {
            return;
        }
        try {
            List<LlmClient.Message> history = mailHistory(m);
            boolean mailHasAttachment = hasInboundMailAttachment(m);
            ChannelAiSalesPolicyService.ActivePolicy activePolicy = salesPolicyService.getActivePolicy();
            SalesRuleEngine.Evaluation preEval = SalesRuleEngine.evaluate(
                    lastUserText(history), history,
                    buildCustomerContext(cfg, m.getCustomerId(), history, mailHasAttachment, false, ""),
                    activePolicy.rules());
            if (preEval.preAction() == SalesRuleEngine.PreAction.OPT_OUT) {
                cancelPendingMarketingForOptOut(ChannelAiDraftDO.CHANNEL_MAIL, m.getId(), m.getId());
                saveDraft(ChannelAiDraftDO.CHANNEL_MAIL, m.getId(), "", new Generated("", false, null, 0, 0, null,
                                0, StrUtil.maxLength(lastUserText(history), 250), null, null, List.of(),
                                "R24", activePolicy.versionTag(), preEval.evidenceSummary(), null),
                        ChannelAiDraftDO.STATUS_DISCARDED, "opt_out", "客户明确要求停止联系");
                markInboundProcessed(dedupKey);
                return;
            }
            if (preEval.preAction() == SalesRuleEngine.PreAction.SILENT_NO_REPLY) {
                markInboundProcessed(dedupKey);
                return;
            }
            boolean wasCustomerHosted = m.getCustomerId() == null || Optional.ofNullable(customerMapper.selectById(m.getCustomerId()))
                    .map(c -> Boolean.TRUE.equals(c.getAiHosted())).orElse(true);
            Generated g = generate(withWorkTime(cfg, wt), ChannelAiDraftDO.CHANNEL_MAIL, lastUserText(history), history,
                    account.getUserId(), m.getCustomerId(), mailHasAttachment);
            // 生成耗时数秒：期间若渠道已切换为「关闭」、业务员已亲自回复接管或临时关闭了该客户 AI 托管，旧任务直接作废（不再弹稿或发送，验收 #09）
            ChannelAiConfigDO latestCfg = channelAiConfigMapper.selectCurrent();
            if (latestCfg == null || ChannelAiConfigDO.MODE_OFF.equals(latestCfg.getMailMode())) {
                return;
            }
            List<ChannelMailMessageDO> latestThread = mailService.getThreadInternal(m);
            boolean repliedDuringGen = latestThread.stream()
                    .anyMatch(t -> t.getDirection() == ChannelMailMessageDO.DIRECTION_OUT && t.getId() != null && m.getId() != null && t.getId() > m.getId());
            boolean takeoverDuringGen = wasCustomerHosted && m.getCustomerId() != null
                    && Optional.ofNullable(customerMapper.selectById(m.getCustomerId()))
                    .map(c -> !Boolean.TRUE.equals(c.getAiHosted())).orElse(false);
            if (repliedDuringGen || takeoverDuringGen) {
                return;
            }
            String content = withSignature(g, latestCfg);
            String reason = blockReason(latestCfg.getMailMode(), g, m.getCustomerId(),
                    humanRepliedRecently(latestThread.stream()
                            .filter(t -> t.getDirection() == ChannelMailMessageDO.DIRECTION_OUT && !Boolean.TRUE.equals(t.getAiGenerated()))
                            .map(ChannelMailMessageDO::getSentTime).toList(), latestCfg));
            if (reason == null && Decision.DRAFT.equals(wt.action())) {
                reason = wt.reason();
            }
            if (reason != null) {
                charge(saveDraft(ChannelAiDraftDO.CHANNEL_MAIL, m.getId(), withFileNote(content, g), g, ChannelAiDraftDO.STATUS_PENDING, reason, g.forbidden()), account.getUserId(), "邮件自动处理");
                markInboundProcessed(dedupKey);
                return;
            }
            ChannelMailSendReqVO req = new ChannelMailSendReqVO();
            req.setAccountId(account.getId());
            req.setTo(List.of(m.getFromAddress()));
            req.setSubject(StrUtil.startWithIgnoreCase(m.getSubject(), "re:") ? m.getSubject() : "Re: " + StrUtil.nullToEmpty(m.getSubject()));
            req.setText(content);
            req.setReplyToId(m.getId());
            try {
                req.setAttachmentIds(mailAttachments(g, account.getUserId()));
                mailService.send(account.getUserId(), req, true);
                charge(saveDraft(ChannelAiDraftDO.CHANNEL_MAIL, m.getId(), content, g, ChannelAiDraftDO.STATUS_SENT, null, null), account.getUserId(), "邮件自动处理");
            } catch (Exception e) {
                charge(saveDraft(ChannelAiDraftDO.CHANNEL_MAIL, m.getId(), content, g, ChannelAiDraftDO.STATUS_PENDING,
                        ChannelAiDraftDO.REASON_SEND_FAILED, e.getMessage()), account.getUserId(), "邮件自动处理");
            }
            markInboundProcessed(dedupKey);
        } finally {
            inFlightInboundKeys.remove(dedupKey);
        }
    }

    /**
     * @param messageId 触发本次处理的消息；如果之后客户又发了新消息，本次放弃，交给最后一条处理（合并连发）
     */
    public void handleWhatsAppInbound(Long conversationId, Long messageId) {
        handleWhatsAppInbound(conversationId, messageId, false);
    }

    public void handleWhatsAppInbound(Long conversationId, Long messageId, boolean afterWait) {
        ChannelAiConfigDO cfg = channelAiConfigMapper.selectCurrent();
        if (cfg == null || ChannelAiConfigDO.MODE_OFF.equals(cfg.getWaMode())) {
            return;
        }
        ChannelWaConversationDO conv = whatsAppService.getConversationInternal(conversationId);
        if (conv == null || !conv.allowsAiReply()) {
            return;
        }
        List<ChannelWaMessageDO> recent = whatsAppService.getRecentMessagesInternal(conversationId, WA_HISTORY);
        Optional<ChannelWaMessageDO> lastIn = recent.stream().filter(x -> x.getDirection() == ChannelWaMessageDO.DIRECTION_IN)
                .reduce((a, b) -> b);
        if (lastIn.isEmpty() || !lastIn.get().getId().equals(messageId)) {
            return; // 有更新的消息，等它触发
        }
        if (!recent.isEmpty() && recent.get(recent.size() - 1).getDirection() == ChannelWaMessageDO.DIRECTION_OUT) {
            return; // 已经有人回过了
        }
        // 系统/平台通知（Shopify 订单确认、取消、发货通知等）不触发 AI 接待，也不生成"转人工"草稿
        if (LeadNoiseFilter.isSystemNotificationText(lastIn.get().getTextBody())) {
            log.info("[handleWhatsAppInbound][{}] 系统通知，跳过 AI 接待: {}", conversationId,
                    cn.hutool.core.util.StrUtil.maxLength(lastIn.get().getTextBody(), 120));
            return;
        }
        ChannelWaAccountDO account = whatsAppService.getAccountInternal(conv.getAccountId());
        if (account == null) {
            return;
        }
        // 客户已被拉黑（发送策略黑名单）：AI 不应继续自动回复（CONV-02）
        if (ChannelWaAccountDO.PLATFORM_WHATSAPP.equals(StrUtil.blankToDefault(conv.getPlatform(), account.getPlatform()))
                && channelSendPolicyService.isWhatsAppSuppressed(conv.getWaId())) {
            log.info("[handleWhatsAppInbound][{}] 客户在发送黑名单中，跳过 AI 自动回复", conversationId);
            return;
        }
        Decision wt = workTime(cfg.getWaMode(), afterWait);
        if (Decision.DEFER.equals(wt.action())) {
            defer(ChannelAiDraftDO.CHANNEL_WHATSAPP, conversationId, messageId, wt.deferSeconds());
            return;
        }
        String dedupKey = inboundDedupKey(ChannelAiDraftDO.CHANNEL_WHATSAPP, conversationId, messageId);
        if (!tryAcquireInboundSlot(dedupKey)) {
            return;
        }
        try {
            ChannelAgentSettings.Opening opening = ChannelAgentSettings.opening(cfg);
            boolean auto = ChannelAiConfigDO.MODE_AUTO.equals(cfg.getWaMode()) && !Decision.DRAFT.equals(wt.action());
            boolean firstContact = recent.stream().noneMatch(x -> x.getDirection() == ChannelWaMessageDO.DIRECTION_OUT);
            boolean group = ChannelWaConversationDO.isGroup(conv.getWaId());
            List<LlmClient.Message> history = waHistory(conversationId);
            boolean waHasFile = hasInboundWaFile(recent);
            ChannelAiSalesPolicyService.ActivePolicy activePolicy = salesPolicyService.getActivePolicy();
            SalesRuleEngine.Evaluation preEval = SalesRuleEngine.evaluate(
                    lastUserText(history), history,
                    buildCustomerContext(cfg, conv.getCustomerId(), history, waHasFile, false, ""),
                    activePolicy.rules());
            if (preEval.preAction() == SalesRuleEngine.PreAction.OPT_OUT) {
                cancelPendingMarketingForOptOut(ChannelAiDraftDO.CHANNEL_WHATSAPP, conversationId, messageId);
                saveDraft(ChannelAiDraftDO.CHANNEL_WHATSAPP, conversationId, "", new Generated("", false, null, 0, 0, null,
                                0, StrUtil.maxLength(lastUserText(history), 250), null, null, List.of(),
                                "R24", activePolicy.versionTag(), preEval.evidenceSummary(), null),
                        ChannelAiDraftDO.STATUS_DISCARDED, "opt_out", "客户明确要求停止联系");
                markInboundProcessed(dedupKey);
                return;
            }
            if (preEval.preAction() == SalesRuleEngine.PreAction.SILENT_NO_REPLY) {
                markInboundProcessed(dedupKey);
                return;
            }
            boolean sentOpeningHere = false;
            if (auto && firstContact && !group && opening.isEnabled() && StrUtil.isNotBlank(opening.getGreeting()) && whatsAppService.isWindowOpen(conv)) {
                sendQuietly(account.getUserId(), conversationId, opening.getGreeting().trim()); // 固定开场白：确认非拒联/非静默后再发送
                sendOpeningFiles(account.getUserId(), conversationId, opening.getFileIds());
                sentOpeningHere = true;
            }
            boolean wasCustomerHosted = conv.getCustomerId() == null || Optional.ofNullable(customerMapper.selectById(conv.getCustomerId()))
                    .map(c -> Boolean.TRUE.equals(c.getAiHosted())).orElse(true);
            Generated g = generate(withWorkTime(cfg, wt), ChannelAiDraftDO.CHANNEL_WHATSAPP, lastUserText(history), history,
                    conv.handlerUserId(account), conv.getCustomerId(), waHasFile);
            // 生成期间重新拉取会话最新消息与开关：若渠道已关闭、会话已切人工、客户又发了新消息、业务员已人工回复接管，旧任务立即失效（不弹稿、不外发，验收 #09）
            ChannelAiConfigDO latestCfg = channelAiConfigMapper.selectCurrent();
            if (latestCfg == null || ChannelAiConfigDO.MODE_OFF.equals(latestCfg.getWaMode())
                    || !allowsWhatsAppAiReply(conversationId)) {
                return;
            }
            List<ChannelWaMessageDO> latestRecent = whatsAppService.getRecentMessagesInternal(conversationId, WA_HISTORY);
            Optional<ChannelWaMessageDO> latestLastIn = latestRecent.stream()
                    .filter(x -> x.getDirection() == ChannelWaMessageDO.DIRECTION_IN)
                    .reduce((a, b) -> b);
            if (latestLastIn.isEmpty() || !latestLastIn.get().getId().equals(messageId)) {
                return; // 生成期间买家又发了更新的消息，旧任务作废
            }
            final boolean ignoreOpening = sentOpeningHere;
            boolean repliedAfterInbound = latestRecent.stream().anyMatch(x -> x.getDirection() == ChannelWaMessageDO.DIRECTION_OUT
                    && x.getId() != null && messageId != null && x.getId() > messageId
                    && (!ignoreOpening || !Boolean.TRUE.equals(x.getAiGenerated())));
            if (repliedAfterInbound) {
                return; // 生成期间业务员已亲自回复接管，旧任务作废，不再弹稿或重复发送
            }
            boolean takeoverDuringGen = wasCustomerHosted && conv.getCustomerId() != null
                    && Optional.ofNullable(customerMapper.selectById(conv.getCustomerId()))
                    .map(c -> !Boolean.TRUE.equals(c.getAiHosted())).orElse(false);
            if (takeoverDuringGen) {
                return;
            }
            String reason = blockReason(latestCfg.getWaMode(), g, conv.getCustomerId(),
                    humanRepliedRecently(latestRecent.stream()
                            .filter(t -> t.getDirection() == ChannelWaMessageDO.DIRECTION_OUT && !Boolean.TRUE.equals(t.getAiGenerated()))
                            .map(ChannelWaMessageDO::getMessageTime).toList(), latestCfg));
            if (reason == null && Decision.DRAFT.equals(wt.action())) {
                reason = wt.reason();
            }
            if (reason == null && !whatsAppService.isWindowOpen(conv)) {
                reason = ChannelAiDraftDO.REASON_WINDOW_CLOSED;
            }
            if (reason != null) {
                charge(saveDraft(ChannelAiDraftDO.CHANNEL_WHATSAPP, conversationId, withFileNote(g.content(), g), g, ChannelAiDraftDO.STATUS_PENDING, reason, g.forbidden()), account.getUserId(), "WhatsApp 自动处理");
                if (auto && g.handoff() && StrUtil.isNotBlank(opening.getFallback()) && whatsAppService.isWindowOpen(conv)) {
                    sendQuietly(account.getUserId(), conversationId, opening.getFallback().trim()); // 兜底话术：告诉客户稍后由同事回复
                }
                markInboundProcessed(dedupKey);
                return;
            }
            ChannelWaSendReqVO req = new ChannelWaSendReqVO();
            req.setConversationId(conversationId);
            req.setText(g.content());
            try {
                whatsAppService.send(account.getUserId(), req, true);
                sendWaFiles(g, account.getUserId(), conversationId);
                charge(saveDraft(ChannelAiDraftDO.CHANNEL_WHATSAPP, conversationId, g.content(), g, ChannelAiDraftDO.STATUS_SENT, null, null), account.getUserId(), "WhatsApp 自动处理");
            } catch (Exception e) {
                charge(saveDraft(ChannelAiDraftDO.CHANNEL_WHATSAPP, conversationId, g.content(), g, ChannelAiDraftDO.STATUS_PENDING,
                        ChannelAiDraftDO.REASON_SEND_FAILED, e.getMessage()), account.getUserId(), "WhatsApp 自动处理");
            }
            markInboundProcessed(dedupKey);
        } finally {
            inFlightInboundKeys.remove(dedupKey);
        }
    }

    // ==================== 智能跟进 ====================

    /** 跟进最多回看多少天内 AI 发出的消息 */
    private static final int FOLLOW_UP_LOOKBACK_DAYS = 30;

    /**
     * 智能跟进（定时调用，已在租户上下文中）：AI 发出的消息之后客户一直没回复，到了间隔就由 AI 再跟进一次，最多跟进设定的轮数。
     * 只在「自动回复」模式、工作时间允许 AI 接待时执行；WhatsApp 只在 24 小时会话窗口内跟进。
     *
     * @return 本次发出的跟进条数
     */
    public int runFollowUps() {
        ChannelAiConfigDO cfg = channelAiConfigMapper.selectCurrent();
        if (cfg == null || StrUtil.hasBlank(cfg.getLlmBaseUrl(), cfg.getLlmApiKey(), cfg.getLlmModel())) {
            return 0;
        }
        ChannelAgentSettings.Skills s = ChannelAgentSettings.skills(cfg);
        if (!s.isFollowUp() || !channelAiUsageService.hasBalance()) {
            return 0;
        }
        int hours = Math.max(1, s.getFollowUpHours());
        int rounds = Math.max(1, Math.min(3, s.getFollowUpRounds()));
        int sent = 0;
        if (ChannelAiConfigDO.MODE_AUTO.equals(cfg.getMailMode()) && Decision.PROCESS.equals(workTime(cfg.getMailMode(), false).action())) {
            sent += mailFollowUps(cfg, hours, rounds);
        }
        if (ChannelAiConfigDO.MODE_AUTO.equals(cfg.getWaMode()) && Decision.PROCESS.equals(workTime(cfg.getWaMode(), false).action())) {
            sent += waFollowUps(cfg, hours, rounds);
        }
        return sent;
    }

    private static String followUpPrompt(int round, long hoursSince, String channel) {
        String gap = hoursSince >= 48 ? (hoursSince / 24) + " 天" : hoursSince + " 小时";
        return "[系统提示，不是客户发的] 客户在你上一条" + ("mail".equals(channel) ? "邮件" : "消息") + "之后 " + gap + "没有回复。"
                + "请写第 " + round + " 次跟进：简短、礼貌、自然，不要重复上一条的内容；可以补充一条对客户有价值的信息，"
                + "或提一个容易回答的问题，推动客户回复。不要提到“系统提示”。";
    }

    private int mailFollowUps(ChannelAiConfigDO cfg, int hours, int rounds) {
        LocalDateTime now = LocalDateTime.now();
        List<ChannelMailMessageDO> candidates = channelMailMessageMapper.selectList(
                new cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX<ChannelMailMessageDO>()
                        .eq(ChannelMailMessageDO::getDirection, ChannelMailMessageDO.DIRECTION_OUT)
                        .eq(ChannelMailMessageDO::getAiGenerated, true)
                        .between(ChannelMailMessageDO::getSentTime, now.minusDays(FOLLOW_UP_LOOKBACK_DAYS), now.minusHours(hours))
                        .isNotNull(ChannelMailMessageDO::getThreadKey)
                        .orderByDesc(ChannelMailMessageDO::getId).last("LIMIT 200"));
        Set<String> seen = new HashSet<>();
        int sent = 0;
        for (ChannelMailMessageDO c : candidates) {
            if (!seen.add(c.getThreadKey())) {
                continue;
            }
            try {
                if (mailFollowUp(cfg, c, hours, rounds)) {
                    sent++;
                }
            } catch (Exception e) {
                log.warn("[mailFollowUps][邮件({}) 跟进失败] {}", c.getId(), e.getMessage());
            }
        }
        return sent;
    }

    private boolean mailFollowUp(ChannelAiConfigDO cfg, ChannelMailMessageDO c, int hours, int rounds) {
        List<ChannelMailMessageDO> thread = mailService.getThreadInternal(c);
        if (thread.isEmpty()) {
            return false;
        }
        ChannelMailMessageDO last = thread.get(thread.size() - 1);
        if (last.getDirection() != ChannelMailMessageDO.DIRECTION_OUT || !Boolean.TRUE.equals(last.getAiGenerated())
                || last.getSentTime() == null || last.getSentTime().isAfter(LocalDateTime.now().minusHours(hours))) {
            return false; // 客户已回复、人工回复过，或还没到跟进时间
        }
        int trailingAi = 0;
        ChannelMailMessageDO lastIn = null;
        for (int i = thread.size() - 1; i >= 0; i--) {
            ChannelMailMessageDO t = thread.get(i);
            if (t.getDirection() == ChannelMailMessageDO.DIRECTION_IN) {
                lastIn = t;
                break;
            }
            if (!Boolean.TRUE.equals(t.getAiGenerated())) {
                return false; // 中间有人工发出的邮件，交给人工
            }
            trailingAi++;
        }
        int round = trailingAi; // 第一封是 AI 的回复，之后每一封是一次跟进
        if (lastIn == null || round > rounds || NO_REPLY.matcher(StrUtil.nullToEmpty(lastIn.getFromAddress())).find()
                || channelSendPolicyService.isMailSuppressed(lastIn.getFromAddress())) {
            return false;
        }
        ChannelMailAccountDO account = mailService.getAccountInternal(lastIn.getAccountId());
        if (account == null || !Boolean.TRUE.equals(account.getEnabled())) {
            return false;
        }
        List<LlmClient.Message> history = new ArrayList<>();
        for (ChannelMailMessageDO t : thread.subList(Math.max(0, thread.size() - MAIL_HISTORY), thread.size())) {
            String body = HtmlText.snippet(StrUtil.isNotBlank(t.getTextBody()) ? t.getTextBody() : HtmlText.toText(t.getHtmlBody()), null, HISTORY_CHARS);
            history.add(t.getDirection() == ChannelMailMessageDO.DIRECTION_IN
                    ? LlmClient.Message.user("主题：" + StrUtil.nullToEmpty(t.getSubject()) + "\n" + body) : LlmClient.Message.assistant(body));
        }
        long since = java.time.Duration.between(last.getSentTime(), LocalDateTime.now()).toHours();
        history.add(LlmClient.Message.user(followUpPrompt(round, since, ChannelAiDraftDO.CHANNEL_MAIL)));
        String customerText = HtmlText.snippet(lastIn.getTextBody(), lastIn.getHtmlBody(), HISTORY_CHARS);
        Generated g = generate(cfg, ChannelAiDraftDO.CHANNEL_MAIL, customerText, history, account.getUserId(), lastIn.getCustomerId());
        String reason = blockReason(ChannelAiConfigDO.MODE_AUTO, g, lastIn.getCustomerId(), false);
        if (reason != null || StrUtil.isBlank(g.content())) {
            charge(saveDraft(ChannelAiDraftDO.CHANNEL_MAIL, lastIn.getId(), g.content(), g, ChannelAiDraftDO.STATUS_DISCARDED,
                    ChannelAiDraftDO.REASON_FOLLOW_UP, reason), account.getUserId(), "智能跟进（未发送）");
            return false;
        }
        String content = withSignature(g, cfg);
        ChannelMailSendReqVO req = new ChannelMailSendReqVO();
        req.setAccountId(account.getId());
        req.setTo(List.of(lastIn.getFromAddress()));
        req.setSubject(StrUtil.startWithIgnoreCase(lastIn.getSubject(), "re:") ? lastIn.getSubject() : "Re: " + StrUtil.nullToEmpty(lastIn.getSubject()));
        req.setText(content);
        req.setReplyToId(lastIn.getId());
        req.setAttachmentIds(mailAttachments(g, account.getUserId()));
        mailService.send(account.getUserId(), req, true);
        charge(saveDraft(ChannelAiDraftDO.CHANNEL_MAIL, lastIn.getId(), content, g, ChannelAiDraftDO.STATUS_SENT,
                ChannelAiDraftDO.REASON_FOLLOW_UP, null), account.getUserId(), "智能跟进");
        log.info("[mailFollowUp][邮件往来 {} 第 {} 次跟进已发送]", c.getThreadKey(), round);
        return true;
    }

    private int waFollowUps(ChannelAiConfigDO cfg, int hours, int rounds) {
        if (hours >= 24) {
            return 0; // WhatsApp 只能在客户最后一条消息后 24 小时内主动发送普通消息
        }
        LocalDateTime now = LocalDateTime.now();
        List<ChannelWaMessageDO> candidates = channelWaMessageMapper.selectList(
                new cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX<ChannelWaMessageDO>()
                        .eq(ChannelWaMessageDO::getDirection, ChannelWaMessageDO.DIRECTION_OUT)
                        .eq(ChannelWaMessageDO::getAiGenerated, true)
                        .between(ChannelWaMessageDO::getMessageTime, now.minusHours(24), now.minusHours(hours))
                        .orderByDesc(ChannelWaMessageDO::getId).last("LIMIT 200"));
        Set<Long> seen = new HashSet<>();
        int sent = 0;
        for (ChannelWaMessageDO c : candidates) {
            if (!seen.add(c.getConversationId())) {
                continue;
            }
            try {
                if (waFollowUp(cfg, c.getConversationId(), hours, rounds)) {
                    sent++;
                }
            } catch (Exception e) {
                log.warn("[waFollowUps][会话({}) 跟进失败] {}", c.getConversationId(), e.getMessage());
            }
        }
        return sent;
    }

    private boolean waFollowUp(ChannelAiConfigDO cfg, Long conversationId, int hours, int rounds) {
        ChannelWaConversationDO conv = whatsAppService.getConversationInternal(conversationId);
        if (conv == null || !conv.allowsAiReply() || !whatsAppService.isWindowOpen(conv)) {
            return false;
        }
        List<ChannelWaMessageDO> recent = whatsAppService.getRecentMessagesInternal(conversationId, WA_HISTORY);
        if (recent.isEmpty()) {
            return false;
        }
        ChannelWaMessageDO last = recent.get(recent.size() - 1);
        if (last.getDirection() != ChannelWaMessageDO.DIRECTION_OUT || !Boolean.TRUE.equals(last.getAiGenerated())
                || last.getMessageTime() == null || last.getMessageTime().isAfter(LocalDateTime.now().minusHours(hours))) {
            return false;
        }
        int trailingAi = 0;
        boolean hasIn = false;
        for (int i = recent.size() - 1; i >= 0; i--) {
            ChannelWaMessageDO t = recent.get(i);
            if (t.getDirection() == ChannelWaMessageDO.DIRECTION_IN) {
                hasIn = true;
                break;
            }
            if (!Boolean.TRUE.equals(t.getAiGenerated())) {
                return false;
            }
            trailingAi++;
        }
        int round = trailingAi;
        if (!hasIn || round > rounds) {
            return false;
        }
        ChannelWaAccountDO account = whatsAppService.getAccountInternal(conv.getAccountId());
        if (account == null || !Boolean.TRUE.equals(account.getEnabled())
                || channelSendPolicyService.isWhatsAppSuppressed(conv.getWaId())) {
            return false;
        }
        List<LlmClient.Message> history = waHistory(conversationId);
        long since = java.time.Duration.between(last.getMessageTime(), LocalDateTime.now()).toHours();
        history.add(LlmClient.Message.user(followUpPrompt(round, since, ChannelAiDraftDO.CHANNEL_WHATSAPP)));
        Generated g = generate(cfg, ChannelAiDraftDO.CHANNEL_WHATSAPP, lastUserText(waHistory(conversationId)), history, conv.handlerUserId(account), conv.getCustomerId());
        if (!allowsWhatsAppAiReply(conversationId)) {
            return false;
        }
        String reason = blockReason(ChannelAiConfigDO.MODE_AUTO, g, conv.getCustomerId(), false);
        if (reason != null || StrUtil.isBlank(g.content())) {
            charge(saveDraft(ChannelAiDraftDO.CHANNEL_WHATSAPP, conversationId, g.content(), g, ChannelAiDraftDO.STATUS_DISCARDED,
                    ChannelAiDraftDO.REASON_FOLLOW_UP, reason), account.getUserId(), "智能跟进（未发送）");
            return false;
        }
        ChannelWaSendReqVO req = new ChannelWaSendReqVO();
        req.setConversationId(conversationId);
        req.setText(g.content());
        whatsAppService.send(account.getUserId(), req, true);
        sendWaFiles(g, account.getUserId(), conversationId);
        charge(saveDraft(ChannelAiDraftDO.CHANNEL_WHATSAPP, conversationId, g.content(), g, ChannelAiDraftDO.STATUS_SENT,
                ChannelAiDraftDO.REASON_FOLLOW_UP, null), account.getUserId(), "智能跟进");
        log.info("[waFollowUp][会话 {} 第 {} 次跟进已发送]", conversationId, round);
        return true;
    }

    /** 固定开场白附带的企业云盘文件 */
    private void sendOpeningFiles(Long userId, Long conversationId, List<Long> fileIds) {
        if (fileIds == null || fileIds.isEmpty()) {
            return;
        }
        List<ChannelCloudFileDO> files = channelCloudFileService.getEnterpriseFiles(fileIds.stream().limit(2).toList());
        sendWaFiles(new Generated("", false, null, 0, 0, null, 0, null, null, null, files), userId, conversationId);
    }

    /** 由 AI 发送一条固定文本（开场白、兜底话术）；失败只记日志 */
    private void sendQuietly(Long userId, Long conversationId, String text) {
        try {
            ChannelWaSendReqVO req = new ChannelWaSendReqVO();
            req.setConversationId(conversationId);
            req.setText(text);
            whatsAppService.send(userId, req, true);
        } catch (Exception e) {
            log.warn("[sendQuietly][会话 {}] {}", conversationId, e.getMessage());
        }
    }

    // ==================== 工作时间 ====================

    /** 只有「自动回复」模式受工作时间影响；等待到期后的处理不再重新等待 */
    private Decision workTime(String mode, boolean afterWait) {
        if (!ChannelAiConfigDO.MODE_AUTO.equals(mode)) {
            return new Decision(Decision.PROCESS, false, null, 0, null, null);
        }
        Decision d = channelWorkTimeService.decide();
        if (afterWait && Decision.DEFER.equals(d.action())) {
            return new Decision(Decision.PROCESS, false, null, 0, d.localTime(), null);
        }
        return d;
    }

    /** 非工作时间：提示 AI 说明业务员会在上班后跟进 */
    private static ChannelAiConfigDO withWorkTime(ChannelAiConfigDO cfg, Decision wt) {
        if (!wt.offHours()) {
            return cfg;
        }
        ChannelAiConfigDO copy = cn.iocoder.yudao.framework.common.util.object.BeanUtils.toBean(cfg, ChannelAiConfigDO.class);
        String note = "现在是公司的非工作时间（当地时间 " + wt.localTime() + "）。能根据资料回答的照常回答；"
                + "需要业务员处理的事项，告诉客户业务员会在上班后" + (wt.nextWorkTime() == null ? "" : "（约 " + wt.nextWorkTime() + "）")
                + "尽快跟进。";
        copy.setExtraInstructions(StrUtil.isBlank(cfg.getExtraInstructions()) ? note : cfg.getExtraInstructions().trim() + "\n" + note);
        return copy;
    }

    /** 业务员优先：记下等待项，到期仍无人回复再由 AI 处理；同一对象之前的等待项作废 */
    private void defer(String channel, Long refId, Long messageId, long seconds) {
        channelAiDeferredMapper.supersede(channel, refId);
        channelAiDeferredMapper.insert(ChannelAiDeferredDO.builder().channel(channel).refId(refId).messageId(messageId)
                .dueTime(LocalDateTime.now().plusSeconds(seconds)).status(ChannelAiDeferredDO.STATUS_WAITING).build());
    }

    /** 等待到期：渠道已关闭/已有人回复则放弃；客户又发了新消息则交给新消息；否则由 AI 处理。返回最终状态 */
    public String resumeDeferred(ChannelAiDeferredDO d) {
        ChannelAiConfigDO cfg = channelAiConfigMapper.selectCurrent();
        if (ChannelAiDraftDO.CHANNEL_MAIL.equals(d.getChannel())) {
            if (cfg == null || ChannelAiConfigDO.MODE_OFF.equals(cfg.getMailMode())) {
                return ChannelAiDeferredDO.STATUS_SUPERSEDED;
            }
            ChannelMailMessageDO m = mailService.getMessageInternal(d.getRefId());
            if (m == null) {
                return ChannelAiDeferredDO.STATUS_SUPERSEDED;
            }
            boolean replied = mailService.getThreadInternal(m).stream()
                    .anyMatch(t -> t.getDirection() == ChannelMailMessageDO.DIRECTION_OUT && t.getId() > m.getId());
            if (replied) {
                return ChannelAiDeferredDO.STATUS_HUMAN_REPLIED;
            }
            handleMailInbound(m.getId(), true);
            return ChannelAiDeferredDO.STATUS_AI_HANDLED;
        }
        if (cfg == null || ChannelAiConfigDO.MODE_OFF.equals(cfg.getWaMode()) || !allowsWhatsAppAiReply(d.getRefId())) {
            return ChannelAiDeferredDO.STATUS_SUPERSEDED;
        }
        List<ChannelWaMessageDO> recent = whatsAppService.getRecentMessagesInternal(d.getRefId(), WA_HISTORY);
        Optional<ChannelWaMessageDO> lastIn = recent.stream().filter(x -> x.getDirection() == ChannelWaMessageDO.DIRECTION_IN)
                .reduce((a, b) -> b);
        if (lastIn.isEmpty() || !lastIn.get().getId().equals(d.getMessageId())) {
            return ChannelAiDeferredDO.STATUS_SUPERSEDED;
        }
        if (recent.get(recent.size() - 1).getDirection() == ChannelWaMessageDO.DIRECTION_OUT) {
            return ChannelAiDeferredDO.STATUS_HUMAN_REPLIED;
        }
        handleWhatsAppInbound(d.getRefId(), d.getMessageId(), true);
        return ChannelAiDeferredDO.STATUS_AI_HANDLED;
    }

    private boolean allowsWhatsAppAiReply(Long conversationId) {
        ChannelWaConversationDO current = whatsAppService.getConversationInternal(conversationId);
        return current != null && current.allowsAiReply();
    }

    /** 不能自动发出的原因；返回 null 表示可以发 */
    private String blockReason(String mode, Generated g, Long customerId, boolean humanActive) {
        if (g.handoff()) {
            return ChannelAiDraftDO.REASON_HANDOFF;
        }
        if (g.forbidden() != null) {
            return ChannelAiDraftDO.REASON_FORBIDDEN;
        }
        if (ChannelAiConfigDO.MODE_DRAFT.equals(mode)) {
            return ChannelAiDraftDO.REASON_DRAFT_MODE;
        }
        ChannelAgentSettings.Handoff h = ChannelAgentSettings.handoff(channelAiConfigMapper.selectCurrent());
        CrmCustomerDO c = customerId == null ? null : customerMapper.selectById(customerId);
        if (humanActive) {
            if ("off".equals(h.getTakeoverMode()) && c != null && Boolean.TRUE.equals(c.getAiHosted())) {
                // 人工介入后关闭该客户的 AI 托管，之后由人工跟进
                customerMapper.updateById(new CrmCustomerDO().setId(c.getId()).setAiHosted(false));
                return ChannelAiDraftDO.REASON_NOT_HOSTED;
            }
            return ChannelAiDraftDO.REASON_HUMAN_ACTIVE;
        }
        if (c != null) { // 已建档的客户需开启「AI 托管」才自动回复；新询盘默认托管
            if (!Boolean.TRUE.equals(c.getAiHosted())) {
                return ChannelAiDraftDO.REASON_NOT_HOSTED;
            }
            String cond = matchedCondition(h, c);
            if (cond != null) {
                return ChannelAiDraftDO.REASON_CONDITION;
            }
        }
        return null;
    }

    /** 「根据客户条件」转人工：返回命中的条件名称，没有命中返回 null */
    static String matchedCondition(ChannelAgentSettings.Handoff h, CrmCustomerDO c) {
        for (ChannelAgentSettings.Condition cond : h.getConditions()) {
            if (!cond.isEnabled() || cond.getField() == null) {
                continue;
            }
            boolean hit = switch (cond.getField()) {
                case "level" -> c.getLevel() != null && cond.getValues().contains(c.getLevel());
                case "source" -> c.getSource() != null && cond.getValues().contains(c.getSource());
                case "deal" -> Boolean.TRUE.equals(c.getDealStatus());
                default -> false;
            };
            if (hit) {
                return StrUtil.blankToDefault(cond.getName(), cond.getField());
            }
        }
        return null;
    }

    private static boolean humanRepliedRecently(List<LocalDateTime> humanTimes, ChannelAiConfigDO cfg) {
        String mode = ChannelAgentSettings.handoff(cfg).getTakeoverMode();
        if ("none".equals(mode)) {
            return false; // 人工介入不影响 AI 托管
        }
        if ("off".equals(mode)) {
            // 「真人回复后永久交给真人」模式：只要存在历史人工回复，不再受 12 小时窗口限制
            return humanTimes.stream().anyMatch(Objects::nonNull);
        }
        int hours = cfg.getHumanPauseHours() == null ? 12 : cfg.getHumanPauseHours();
        LocalDateTime since = LocalDateTime.now().minusHours(hours);
        return hours > 0 && humanTimes.stream().anyMatch(t -> t != null && t.isAfter(since));
    }

}
