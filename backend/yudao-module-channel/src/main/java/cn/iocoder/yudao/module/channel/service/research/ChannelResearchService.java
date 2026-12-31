package cn.iocoder.yudao.module.channel.service.research;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.common.pojo.PageParam;
import cn.iocoder.yudao.framework.common.pojo.PageResult;
import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.module.channel.dal.dataobject.ai.ChannelAiConfigDO;
import cn.iocoder.yudao.module.channel.dal.dataobject.ai.ChannelAiKnowledgeDO;
import cn.iocoder.yudao.module.channel.dal.dataobject.mail.ChannelMailMessageDO;
import cn.iocoder.yudao.module.channel.dal.dataobject.research.ChannelResearchDO;
import cn.iocoder.yudao.module.channel.dal.dataobject.whatsapp.ChannelWaConversationDO;
import cn.iocoder.yudao.module.channel.dal.dataobject.whatsapp.ChannelWaMessageDO;
import cn.iocoder.yudao.module.channel.dal.mysql.ai.ChannelAiKnowledgeMapper;
import cn.iocoder.yudao.module.channel.dal.mysql.mail.ChannelMailMessageMapper;
import cn.iocoder.yudao.module.channel.dal.mysql.research.ChannelResearchMapper;
import cn.iocoder.yudao.module.channel.dal.mysql.whatsapp.ChannelWaConversationMapper;
import cn.iocoder.yudao.module.channel.dal.mysql.whatsapp.ChannelWaMessageMapper;
import cn.iocoder.yudao.module.channel.service.ai.ChannelAiService;
import cn.iocoder.yudao.module.channel.service.ai.LlmClient;
import cn.iocoder.yudao.module.channel.service.ai.WebSearchClient;
import cn.iocoder.yudao.module.channel.service.credit.ChannelAiUsageService;
import cn.iocoder.yudao.module.channel.service.lead.LeadInference;
import cn.iocoder.yudao.module.channel.service.mail.HtmlText;
import cn.iocoder.yudao.module.crm.dal.dataobject.clue.CrmClueDO;
import cn.iocoder.yudao.module.crm.dal.dataobject.customer.CrmCustomerDO;
import cn.iocoder.yudao.module.crm.dal.mysql.clue.CrmClueMapper;
import cn.iocoder.yudao.module.crm.dal.mysql.customer.CrmCustomerMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.channel.enums.ErrorCodeConstants.*;

/**
 * 深度背调：用后台配置的大模型给客户做背调。资料来源：
 * 客户官网的公开页面、我方与客户的往来记录、联网搜索的公开结果（在智能体里配置了联网搜索时），
 * 以及大模型自身掌握的公开知识（单独列出、标注需核实）。
 * 报告包括企业概况、客户类型（贸易商 / 终端工厂）、采购情况、规模、痛点、推荐我方产品、报价与付款建议、风险提示，
 * 可一键补充到 CRM 客户 / 线索。只收集企业层面的公开商业信息。
 */
@Service
@Slf4j
public class ChannelResearchService {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final int SNIPPET = 240;
    private static final java.util.regex.Pattern EMAIL_PATTERN =
            java.util.regex.Pattern.compile("[A-Za-z0-9._%+\\-]+@[A-Za-z0-9.\\-]+\\.[A-Za-z]{2,}");
    private static final java.util.regex.Pattern URL_PATTERN =
            java.util.regex.Pattern.compile("(?i)(?:https?://)?(?:www\\.)?[a-z0-9\\-]+(?:\\.[a-z0-9\\-]+)+(?:/[^\\s,，;；]*)?");
    private static final java.util.regex.Pattern PHONE_PATTERN =
            java.util.regex.Pattern.compile("(?:\\+?\\d{1,3}[\\s\\-.]?)?(?:\\(?\\d{2,4}\\)?[\\s\\-.]?)?\\d{3,4}[\\s\\-.]?\\d{3,5}");
    private static final Set<String> NON_OFFICIAL_HOSTS = Set.of(
            "linkedin.com", "facebook.com", "instagram.com", "twitter.com", "x.com", "youtube.com",
            "tiktok.com", "wikipedia.org", "alibaba.com", "made-in-china.com", "globalsources.com",
            "dnb.com", "zoominfo.com", "crunchbase.com", "yellowpages.com", "yelp.com",
            "panjiva.com", "importyeti.com", "volza.com", "importgenius.com", "kompass.com",
            "bloomberg.com", "reuters.com", "amazon.com", "ebay.com", "reddit.com", "quora.com"
    );

    private record ResearchClues(String email, String phone, String rawQuery) {}

    private final ExecutorService executor = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "channel-research");
        t.setDaemon(true);
        return t;
    });

    @Resource
    private ChannelResearchMapper channelResearchMapper;
    @Resource
    private CrmCustomerMapper crmCustomerMapper;
    @Resource
    private CrmClueMapper crmClueMapper;
    @Resource
    private ChannelMailMessageMapper channelMailMessageMapper;
    @Resource
    private ChannelWaConversationMapper channelWaConversationMapper;
    @Resource
    private ChannelWaMessageMapper channelWaMessageMapper;
    @Resource
    private ChannelAiKnowledgeMapper channelAiKnowledgeMapper;
    @Resource
    private ChannelAiService channelAiService;
    @Resource
    private ChannelAiUsageService channelAiUsageService;

    /** 允许访问的内网主机，逗号分隔（仅自动化测试使用，生产请保持为空） */
    @Value("${cgch.research.allowed-private-hosts:}")
    private String allowedPrivateHosts;
    private WebsiteFetcher fetcher;

    @PostConstruct
    public void init() {
        fetcher = new WebsiteFetcher(StrUtil.split(allowedPrivateHosts, ',', true, true));
    }

    /** 服务启动/发版重启后，自动回收各租户遗留的僵尸 running 背调记录（创建于本次启动之前的），避免界面一直卡在「背调中」 */
    @org.springframework.context.event.EventListener(org.springframework.boot.context.event.ApplicationReadyEvent.class)
    public void recoverOrphanedRunningOnStartup() {
        try {
            TenantUtils.executeIgnore(() -> {
                // 老进程里的 running 记录都创建于本次启动前（预留 15s 给启动窗口内新进来的请求，避免误杀）
                java.time.LocalDateTime cutoff = java.time.LocalDateTime.now().minusSeconds(15);
                List<ChannelResearchDO> stuck = channelResearchMapper.selectList(
                        new LambdaQueryWrapperX<ChannelResearchDO>()
                                .eq(ChannelResearchDO::getStatus, ChannelResearchDO.STATUS_RUNNING)
                                .lt(ChannelResearchDO::getCreateTime, cutoff)
                                .last("LIMIT 200"));
                for (ChannelResearchDO row : stuck) {
                    channelResearchMapper.updateById(new ChannelResearchDO().setId(row.getId())
                            .setStatus(ChannelResearchDO.STATUS_FAILED)
                            .setReasonDetail("服务升级或重启中断，请点击「重新背调」继续"));
                }
                if (!stuck.isEmpty()) {
                    log.info("[recoverOrphanedRunningOnStartup][已自动回收 {} 条中断的背调任务]", stuck.size());
                }
            });
        } catch (Exception e) {
            log.warn("[recoverOrphanedRunningOnStartup][回收中断背调任务异常] {}", e.getMessage());
        }
    }

    @PreDestroy
    public void shutdown() {
        executor.shutdown();
    }

    // ==================== 发起 ====================

    /** 发起背调（旧签名兼容） */
    public Long create(Long userId, String website, String companyName, String facebookUrl, String linkedinUrl,
            Long customerId, Long clueId) {
        return create(userId, website, companyName, facebookUrl, linkedinUrl, null, null, null, customerId, clueId);
    }

    /** 发起背调（10 参旧签名兼容） */
    public Long create(Long userId, String website, String companyName, String facebookUrl, String linkedinUrl,
            String email, String phone, String rawQuery, Long customerId, Long clueId) {
        return create(userId, website, companyName, facebookUrl, linkedinUrl, email, phone, rawQuery, customerId, clueId, false);
    }

    /** 发起背调：支持任意碎片线索（电话/邮箱/官网/公司名/社媒/客户/线索），force=true 时显式重跑不复用 24h 旧报告 */
    public Long create(Long userId, String website, String companyName, String facebookUrl, String linkedinUrl,
            String email, String phone, String rawQuery, Long customerId, Long clueId, boolean force) {
        CrmCustomerDO customer = customerId == null ? null : crmCustomerMapper.selectById(customerId);
        CrmClueDO clue = clueId == null ? null : crmClueMapper.selectById(clueId);
        if (customerId != null && customer == null) {
            throw exception(RESEARCH_INVALID, "客户不存在");
        }
        if (clueId != null && clue == null) {
            throw exception(RESEARCH_INVALID, "线索不存在");
        }

        // 从 rawQuery（任意粘贴文本，如电话、邮箱、官网、社媒链接、公司名或邮件签名）中自动提取多维线索
        String raw = StrUtil.trimToNull(rawQuery);
        String resolvedEmail = StrUtil.trimToNull(email);
        String resolvedPhone = StrUtil.trimToNull(phone);
        String site = StrUtil.trimToNull(website);
        String fbRaw = StrUtil.trimToNull(facebookUrl);
        String liRaw = StrUtil.trimToNull(linkedinUrl);
        String nameRaw = StrUtil.trimToNull(companyName);

        if (raw != null) {
            String leftover = raw;
            java.util.regex.Matcher em = EMAIL_PATTERN.matcher(leftover);
            if (resolvedEmail == null && em.find()) {
                resolvedEmail = em.group().trim();
                leftover = leftover.replace(em.group(), " ");
            }
            java.util.regex.Matcher um = URL_PATTERN.matcher(leftover);
            while (um.find()) {
                String token = um.group().trim();
                String lower = token.toLowerCase(Locale.ROOT);
                if (lower.contains("facebook.com") || lower.contains("fb.com")) {
                    if (fbRaw == null) fbRaw = token;
                    leftover = leftover.replace(token, " ");
                } else if (lower.contains("linkedin.com")) {
                    if (liRaw == null) liRaw = token;
                    leftover = leftover.replace(token, " ");
                } else if (!token.contains("@") && looksLikeDomain(token)) {
                    if (site == null) site = token;
                    leftover = leftover.replace(token, " ");
                }
            }
            java.util.regex.Matcher pm = PHONE_PATTERN.matcher(leftover);
            if (resolvedPhone == null && pm.find()) {
                String candidate = pm.group().trim();
                String digits = candidate.replaceAll("\\D", "");
                if (digits.length() >= 7 && digits.length() <= 16) {
                    resolvedPhone = candidate;
                    leftover = leftover.replace(candidate, " ");
                }
            }
            String cleaned = leftover.replaceAll("[\\s,，;；|]+", " ").trim();
            if (nameRaw == null && StrUtil.isNotBlank(cleaned)) {
                nameRaw = sanitizeCandidateName(cleaned);
            }
        }

        // 从关联的 CRM 客户 / 线索中补充电话、WhatsApp、邮箱与官网
        if (customer != null) {
            if (resolvedEmail == null) resolvedEmail = StrUtil.trimToNull(customer.getEmail());
            if (resolvedPhone == null) {
                resolvedPhone = firstNonBlank(customer.getWhatsapp(), customer.getMobile(), customer.getTelephone());
            }
            if (site == null) {
                site = StrUtil.blankToDefault(StrUtil.trimToNull(customer.getWebsite()), LeadInference.websiteFromEmail(resolvedEmail));
            }
        }
        if (clue != null) {
            if (resolvedEmail == null) resolvedEmail = StrUtil.trimToNull(clue.getEmail());
            if (resolvedPhone == null) {
                resolvedPhone = firstNonBlank(clue.getMobile(), clue.getTelephone());
            }
            if (site == null) {
                site = StrUtil.blankToDefault(StrUtil.trimToNull(clue.getWebsite()), LeadInference.websiteFromEmail(resolvedEmail));
            }
        }
        // 独立传入企业邮箱时，也自动推断官网
        if (site == null && resolvedEmail != null) {
            site = LeadInference.websiteFromEmail(resolvedEmail);
        }

        String fb = socialUrl("facebook", fbRaw);
        String li = socialUrl("linkedin", liRaw);
        if (site == null && fb == null && li == null && customer == null && clue == null
                && StrUtil.isBlank(nameRaw) && resolvedEmail == null && resolvedPhone == null) {
            throw exception(RESEARCH_INVALID, "请至少提供一项线索：电话/WhatsApp、邮箱、官网、公司名称、社交主页或选择客户/线索");
        }
        if (site != null) {
            try {
                site = WebsiteFetcher.normalize(site).toString();
            } catch (WebsiteFetcher.FetchException e) {
                // 如果只是从原始文本里顺手识别出的域名不规范，不阻断整体全网反查
                if (StrUtil.isNotBlank(website)) {
                    throw exception(RESEARCH_INVALID, e.getMessage());
                }
                site = null;
            }
        }
        String name = StrUtil.blankToDefault(nameRaw,
                customer != null ? StrUtil.blankToDefault(customer.getCompanyName(), customer.getName())
                        : clue != null ? StrUtil.blankToDefault(clue.getCompanyName(), clue.getName())
                        : firstNonBlank(resolvedEmail, resolvedPhone));
        // 去重：同一对象（有官网或客户/线索时）24 小时内已有记录直接复用
        ChannelResearchDO dup = (site != null || customerId != null || clueId != null)
                ? findRecentDuplicate(site, customerId, clueId) : null;
        if (dup != null) {
            java.time.LocalDateTime lastTouch = dup.getUpdateTime() != null ? dup.getUpdateTime() : dup.getCreateTime();
            boolean stuckRunning = ChannelResearchDO.STATUS_RUNNING.equals(dup.getStatus())
                    && lastTouch != null
                    && lastTouch.isBefore(java.time.LocalDateTime.now().minusMinutes(8));
            boolean explicitRerun = force && ChannelResearchDO.STATUS_DONE.equals(dup.getStatus());
            if (ChannelResearchDO.STATUS_FAILED.equals(dup.getStatus()) || stuckRunning || explicitRerun) {
                // 失败记录、卡死超过 8 分钟（> 150s LLM 超时重试的最坏 ~5 分钟）的僵尸 running 记录或用户显式点击「重新背调」时，复用原记录重新执行（ZHISHU-02）
                channelResearchMapper.updateById(new ChannelResearchDO().setId(dup.getId())
                        .setStatus(ChannelResearchDO.STATUS_RUNNING).setReasonDetail("")
                        .setCompanyName(StrUtil.maxLength(name, 200)).setWebsite(site)
                        .setFacebookUrl(fb).setLinkedinUrl(li));
                submitRun(dup.getId(), new ResearchClues(resolvedEmail, resolvedPhone, raw));
                return dup.getId();
            }
            return dup.getId();
        }
        ChannelResearchDO r = ChannelResearchDO.builder().companyName(StrUtil.maxLength(name, 200)).website(site).facebookUrl(fb).linkedinUrl(li)
                .customerId(customerId).clueId(clueId).status(ChannelResearchDO.STATUS_RUNNING).userId(userId).build();
        channelResearchMapper.insert(r);
        submitRun(r.getId(), new ResearchClues(resolvedEmail, resolvedPhone, raw));
        return r.getId();
    }

    /** 异步执行一次背调；异常兜底并把可理解的原因写回记录（技术细节只进日志） */
    private void submitRun(Long id, ResearchClues clues) {
        Long tenantId = TenantContextHolder.getTenantId();
        executor.submit(() -> TenantUtils.execute(tenantId, () -> {
            try {
                run(id, clues);
                // run 内部有兜底，但线程异常/任务被丢弃时状态可能仍停在 running
                ChannelResearchDO now = channelResearchMapper.selectById(id);
                if (now != null && ChannelResearchDO.STATUS_RUNNING.equals(now.getStatus())) {
                    fail(id, "背调异常中断，请重新发起");
                }
            } catch (Throwable e) {
                log.warn("[create][背调({}) 执行失败]", id, e);
                fail(id, "背调失败：" + friendlyError(e));
            }
        }));
    }

    /** 把技术异常翻译成用户能看懂且可操作的业务原因（ZHISHU-05） */
    static String friendlyError(Throwable e) {
        String msg = StrUtil.nullToEmpty(e == null ? null : e.getMessage());
        String lower = msg.toLowerCase(Locale.ROOT);
        // 优先识别跨租户高频的大模型/网络类错误，给出明确可操作提示（不吞成模糊的“技术异常”）
        if (lower.contains("timed out") || lower.contains("timeout") || msg.contains("超时")) {
            return "大模型或网络响应超时，请稍后点击「重新背调」重试";
        }
        if (lower.contains("http 401") || lower.contains("http 403") || lower.contains("invalid_api_key")
                || lower.contains("incorrect api key") || lower.contains("authentication") || lower.contains("unauthorized")) {
            return "大模型 API Key 无效或已失效，请在「AI 助手 → 左下角引擎配置」检查密钥";
        }
        if (lower.contains("http 402") || lower.contains("insufficient") || lower.contains("quota")
                || lower.contains("balance") || lower.contains("billing") || lower.contains("arrears")) {
            return "大模型服务商账户余额或配额不足，请检查大模型平台额度";
        }
        if (lower.contains("http 429") || lower.contains("rate limit") || lower.contains("ratelimit")
                || lower.contains("too many requests")) {
            return "大模型接口请求过于频繁触发限流，请稍等片刻后重试";
        }
        if (lower.contains("http 404") || lower.contains("model_not_found") || lower.contains("does not exist")) {
            return "所配置的大模型名称不可用或不存在，请在「AI 助手 → 左下角引擎配置」核对模型名称";
        }
        if (lower.contains("http 500") || lower.contains("http 502") || lower.contains("http 503")
                || lower.contains("http 504") || lower.contains("bad gateway")
                || lower.contains("service unavailable") || lower.contains("overloaded")) {
            return "大模型上游服务暂时繁忙，请稍后点击「重新背调」重试";
        }
        if (lower.contains("connection refused") || lower.contains("unknownhost") || lower.contains("connect failed")) {
            return "无法连接所配置的大模型接口地址，请检查「AI 助手 → 引擎配置」中的 Base URL";
        }
        boolean technical = msg.contains("out of bounds") || msg.contains("Index ") || msg.contains("NullPointer")
                || msg.contains("java.") || msg.contains("Exception") || msg.contains("Error")
                // 没有中文的异常信息多为框架/网络英文原文，也不直接展示
                || !msg.matches(".*[\\u4e00-\\u9fa5].*");
        if (technical) {
            return "技术异常（已记录日志），请稍后重试或更换官网/线索";
        }
        return StrUtil.subPre(msg, 180);
    }

    /**
     * 防止用户把整段询盘聊天/问卷（如 200 字英文问答）粘进搜索框时整段被当成公司名：
     * 完整原文仍通过 rawQuery 传给大模型研判，此处仅提取简洁标题供列表展示与检索。
     */
    static String sanitizeCandidateName(String cleaned) {
        if (StrUtil.isBlank(cleaned)) return null;
        String s = cleaned.trim();
        if (s.length() <= 56 && !s.contains("?") && !s.contains("？")) {
            return s;
        }
        // 取问号/句号/冒号前的首段短语，最多保留 48 个字符
        int cut = -1;
        for (char sep : new char[]{'?', '？', '。', '\n'}) {
            int idx = s.indexOf(sep);
            if (idx >= 4 && (cut < 0 || idx < cut)) {
                cut = idx;
            }
        }
        String head = cut > 0 ? s.substring(0, cut).trim() : s;
        return head.length() > 48 ? head.substring(0, 48).trim() + "…" : head;
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (StrUtil.isNotBlank(v)) return v.trim();
        }
        return null;
    }

    private static boolean looksLikeDomain(String token) {
        if (StrUtil.isBlank(token) || token.contains("@")) return false;
        String t = token.toLowerCase(Locale.ROOT);
        if (t.startsWith("http://") || t.startsWith("https://") || t.startsWith("www.")) return true;
        int dot = t.lastIndexOf('.');
        if (dot <= 0 || dot >= t.length() - 2) return false;
        String tld = t.substring(dot + 1);
        int slash = tld.indexOf('/');
        if (slash > 0) tld = tld.substring(0, slash);
        return tld.matches("[a-z]{2,10}");
    }

    /** 找 24 小时内同一官网/客户/线索的记录（running 或 done） */
    private ChannelResearchDO findRecentDuplicate(String site, Long customerId, Long clueId) {
        try {
            java.time.LocalDateTime since = java.time.LocalDateTime.now().minusHours(24);
            java.util.List<ChannelResearchDO> list = channelResearchMapper.selectList(
                    new LambdaQueryWrapperX<ChannelResearchDO>()
                            .eqIfPresent(ChannelResearchDO::getCustomerId, customerId)
                            .eqIfPresent(ChannelResearchDO::getClueId, clueId)
                            .in(ChannelResearchDO::getStatus, java.util.List.of(ChannelResearchDO.STATUS_RUNNING,
                                    ChannelResearchDO.STATUS_DONE, ChannelResearchDO.STATUS_FAILED))
                            .gt(ChannelResearchDO::getCreateTime, since)
                            .orderByDesc(ChannelResearchDO::getId)
                            .last("LIMIT 20"));
            for (ChannelResearchDO x : list) {
                if (java.util.Objects.equals(site, x.getWebsite())) {
                    return x;
                }
            }
        } catch (Exception e) {
            log.warn("[findRecentDuplicate] {}", e.getMessage());
        }
        return null;
    }

    private void fail(Long id, String reason) {
        channelResearchMapper.updateById(new ChannelResearchDO().setId(id).setStatus(ChannelResearchDO.STATUS_FAILED)
                .setReasonDetail(StrUtil.maxLength(reason, 250)));
    }

    /**
     * 同步为客户做一次背调（客户唤醒写信前调用），返回完成或失败的记录。
     * 官网取客户资料里的官网或企业邮箱域名，没有时只靠往来记录、联网搜索和大模型知识。
     */
    public ChannelResearchDO runForCustomer(Long userId, Long customerId) {
        CrmCustomerDO c = crmCustomerMapper.selectById(customerId);
        if (c == null) {
            return null;
        }
        String site = StrUtil.blankToDefault(StrUtil.trimToNull(c.getWebsite()), LeadInference.websiteFromEmail(c.getEmail()));
        if (site != null) {
            try {
                site = WebsiteFetcher.normalize(site).toString();
            } catch (WebsiteFetcher.FetchException e) {
                site = null;
            }
        }
        ChannelResearchDO r = ChannelResearchDO.builder()
                .companyName(StrUtil.maxLength(StrUtil.blankToDefault(c.getCompanyName(), c.getName()), 200)).website(site)
                .customerId(customerId).status(ChannelResearchDO.STATUS_RUNNING).userId(userId).build();
        channelResearchMapper.insert(r);
        try {
            String phone = firstNonBlank(c.getWhatsapp(), c.getMobile(), c.getTelephone());
            run(r.getId(), new ResearchClues(StrUtil.trimToNull(c.getEmail()), phone, null));
        } catch (Throwable e) {
            log.warn("[runForCustomer][客户({}) 背调失败]", customerId, e);
            fail(r.getId(), "背调失败：" + friendlyError(e));
        }
        return channelResearchMapper.selectById(r.getId());
    }

    /** 客户最近一次完成的背调；maxAgeDays 天以前的不算 */
    public ChannelResearchDO latestDone(Long customerId, int maxAgeDays) {
        if (customerId == null) {
            return null;
        }
        return channelResearchMapper.selectOne(new LambdaQueryWrapperX<ChannelResearchDO>()
                .eq(ChannelResearchDO::getCustomerId, customerId).eq(ChannelResearchDO::getStatus, ChannelResearchDO.STATUS_DONE)
                .ge(ChannelResearchDO::getCreateTime, java.time.LocalDateTime.now().minusDays(maxAgeDays))
                .orderByDesc(ChannelResearchDO::getId).last("LIMIT 1"));
    }

    /** 与客户的最近往来摘要（邮件、WhatsApp） */
    public List<String> recentHistory(Long customerId) {
        return customerId == null ? List.of() : history(new ChannelResearchDO().setCustomerId(customerId));
    }

    private void run(Long id) {
        run(id, new ResearchClues(null, null, null));
    }

    private void run(Long id, ResearchClues clues) {
        ChannelResearchDO r = channelResearchMapper.selectById(id);
        if (r == null) {
            return;
        }
        ChannelAiConfigDO cfg = channelAiService.getConfig();
        if (cfg == null || StrUtil.hasBlank(cfg.getLlmBaseUrl(), cfg.getLlmApiKey(), cfg.getLlmModel())) {
            fail(id, "请先在数字员工设置中配置大模型");
            return;
        }
        if (!channelAiUsageService.hasBalance()) {
            fail(id, "AI 用量余额不足");
            return;
        }
        // 1. 官网公开页面（若已有官网先抓；任何 URL/重定向格式异常均降级记入 siteNote，不中断整体背调）
        List<WebsiteFetcher.Page> pages = new ArrayList<>();
        String siteNote = null;
        if (StrUtil.isNotBlank(r.getWebsite())) {
            try {
                pages = fetcher.fetchSiteWithFallback(URI.create(r.getWebsite().trim()));
                if (!pages.isEmpty()) { // 记下实际可访问的地址（可能已从 https 改为 http）
                    URI actual = URI.create(pages.get(0).url().trim().replace(" ", "%20"));
                    String root = actual.getScheme() + "://" + actual.getHost() + (actual.getPort() > 0 ? ":" + actual.getPort() : "") + "/";
                    if (!root.equals(r.getWebsite())) {
                        r.setWebsite(root);
                        channelResearchMapper.updateById(new ChannelResearchDO().setId(id).setWebsite(root));
                    }
                }
            } catch (WebsiteFetcher.FetchException e) {
                siteNote = e.getMessage();
            } catch (Exception e) {
                log.info("[run][背调({}) 官网抓取异常，降级继续] site={} err={}", id, r.getWebsite(), e.getMessage());
                siteNote = "官网地址或重定向异常，未能直接读取官网页面";
            }
        }
        // 2. 我方往来记录（单源异常不阻断整体背调）
        List<String> history = List.of();
        try {
            history = history(r);
        } catch (Exception e) {
            log.warn("[run][背调({}) 读取往来记录异常，降级继续] {}", id, e.getMessage());
        }
        // 3. 第一阶段：多线索全网定向反查（电话 / 邮箱 / 公司名 / 官网 / 社媒）
        List<WebSearchClient.Hit> hits = List.of();
        try {
            hits = search(cfg, r, clues);
        } catch (Exception e) {
            log.warn("[run][背调({}) 联网搜索异常，降级继续] {}", id, e.getMessage());
        }
        if (StrUtil.isBlank(cfg.getSearchApiKey())) {
            String warn = "未配置联网搜索 API Key，本次未执行全网搜索（可在「AI 助手 → 左下角引擎配置」填入 Tavily Key 以反查电话、邮箱与反爬官网）";
            siteNote = StrUtil.isBlank(siteNote) ? warn : siteNote + "；" + warn;
        }
        // 4. 第二阶段（顺藤摸瓜）：若起初没有官网，从全网搜索结果中自动识别疑似企业官网并二次抓取
        if (pages.isEmpty() && r.getWebsite() == null && !hits.isEmpty()) {
            String discovered = discoverOfficialWebsite(hits);
            if (discovered != null) {
                try {
                    pages = fetcher.fetchSiteWithFallback(URI.create(discovered.trim()));
                    if (!pages.isEmpty()) {
                        URI actual = URI.create(pages.get(0).url().trim().replace(" ", "%20"));
                        String root = actual.getScheme() + "://" + actual.getHost() + (actual.getPort() > 0 ? ":" + actual.getPort() : "") + "/";
                        r.setWebsite(root);
                        channelResearchMapper.updateById(new ChannelResearchDO().setId(id).setWebsite(root));
                    }
                } catch (Exception ignored) {
                    // 二次抓取失败不阻断，继续用搜索结果生成报告
                }
            }
        }
        if (pages.isEmpty() && history.isEmpty() && hits.isEmpty()
                && StrUtil.isBlank(r.getCompanyName()) && StrUtil.isBlank(r.getWebsite())
                && StrUtil.isBlank(r.getFacebookUrl()) && StrUtil.isBlank(r.getLinkedinUrl())
                && StrUtil.isBlank(clues.email()) && StrUtil.isBlank(clues.phone())) {
            fail(id, StrUtil.blankToDefault(siteNote, "没有可用的资料：官网无法访问，也没有往来记录或联网搜索结果"));
            return;
        }
        // 5. 大模型整理（资料不足时可补充自身掌握的公开知识，单独标注）
        try {
            String model = cn.iocoder.yudao.module.channel.service.ai.ChannelAgentSettings.resolveDeepModel(cfg);
            LlmClient.Result res = LlmClient.chatJsonLong(cfg.getLlmBaseUrl(), cfg.getLlmApiKey(), model, List.of(
                    LlmClient.Message.system(systemPrompt()), LlmClient.Message.user(userPrompt(r, clues, pages, history, hits, siteNote))), 0.2);
            JsonNode report = parseReport(res.content());
            channelAiUsageService.consume("research", id, r.getUserId(), res.promptTokens() + res.completionTokens(), "深度背调");
            List<Map<String, String>> sources = new ArrayList<>();
            pages.forEach(p -> sources.add(Map.of(
                    "url", StrUtil.nullToEmpty(p.url()),
                    "title", StrUtil.nullToEmpty(p.title()),
                    "snippet", StrUtil.nullToEmpty(StrUtil.maxLength(p.text(), SNIPPET)),
                    "type", "website")));
            Set<String> seen = sources.stream().map(x -> x.get("url")).collect(Collectors.toSet());
            hits.stream().filter(h -> StrUtil.isNotBlank(h.url()) && seen.add(h.url())).forEach(h -> sources.add(Map.of(
                    "url", StrUtil.nullToEmpty(h.url()),
                    "title", StrUtil.nullToEmpty(h.title()),
                    "snippet", StrUtil.nullToEmpty(StrUtil.maxLength(h.content(), SNIPPET)),
                    "type", "search")));
            String name = StrUtil.blankToDefault(report.path("companyName").asText(null), r.getCompanyName());
            channelResearchMapper.updateById(new ChannelResearchDO().setId(id).setStatus(ChannelResearchDO.STATUS_DONE)
                    .setReport(report.toString()).setSources(JsonUtils.toJsonString(sources))
                    .setCompanyName(StrUtil.maxLength(name, 200)).setReasonDetail(StrUtil.nullToEmpty(siteNote)));
        } catch (Throwable e) {
            log.warn("[run][背调({}) AI 整理失败]", id, e);
            fail(id, "AI 整理失败：" + friendlyError(e));
        }
    }

    /** 多线索全网反查：电话、邮箱、公司名、官网、社媒任意线索均可触发，最多 5 组查询，去重后最多 16 条 */
    private List<WebSearchClient.Hit> search(ChannelAiConfigDO cfg, ChannelResearchDO r, ResearchClues clues) {
        if (StrUtil.isBlank(cfg.getSearchApiKey())) {
            return List.of();
        }
        String host = null;
        if (r.getWebsite() != null) {
            try {
                host = StrUtil.removePrefix(URI.create(r.getWebsite()).getHost(), "www.");
            } catch (Exception ignored) {
                // 忽略
            }
        }
        List<String> queries = new ArrayList<>();
        // 1) 邮箱精确反查（含 Gmail 等个人邮箱）
        if (StrUtil.isNotBlank(clues.email())) {
            queries.add("\"" + clues.email() + "\"");
        }
        // 2) 电话 / WhatsApp 反查（同时覆盖带格式与纯数字）
        if (StrUtil.isNotBlank(clues.phone())) {
            String digits = clues.phone().replaceAll("\\D", "");
            queries.add("\"" + clues.phone() + "\" company OR contact OR whatsapp");
            if (digits.length() >= 8 && !digits.equals(clues.phone())) {
                queries.add("\"" + digits + "\" company OR supplier OR buyer");
            }
        }
        // 3) 公司名 / 官网 / 社媒常规深度检索（排除超长询盘句子，避免整句加双引号导致搜出 0 条）
        String company = StrUtil.trimToNull(r.getCompanyName());
        boolean companyIsLongSentence = company != null
                && (company.length() > 56 || company.contains("?") || company.contains("？") || company.endsWith("…"));
        boolean companyIsContact = company != null && (company.equals(clues.email()) || company.equals(clues.phone()));
        String who = (company != null && !companyIsContact && !companyIsLongSentence) ? "\"" + company + "\"" : host;
        if (StrUtil.isBlank(who)) who = socialHandle(r.getFacebookUrl());
        if (StrUtil.isBlank(who)) who = socialHandle(r.getLinkedinUrl());
        if (StrUtil.isNotBlank(who)) {
            String site = host != null && company != null && !companyIsContact ? " " + host : "";
            queries.add(who + site + " company profile products");
            queries.add(who + " importer shipments suppliers import records");
            queries.add(who + " employees revenue company size");
        }
        if (queries.isEmpty()) {
            return List.of();
        }
        Map<String, WebSearchClient.Hit> out = new LinkedHashMap<>();
        int ran = 0;
        for (String q : queries) {
            if (ran >= 5) break;
            ran++;
            for (WebSearchClient.Hit h : WebSearchClient.search(cfg.getSearchBaseUrl(), cfg.getSearchApiKey(), q)) {
                if (out.size() < 16) {
                    out.putIfAbsent(StrUtil.blankToDefault(h.url(), h.title()), h);
                }
            }
        }
        return new ArrayList<>(out.values());
    }

    /** 从联网搜索结果中挑出最像买家官网的独立域名（排除社媒与 B2B 平台黄页） */
    private static String discoverOfficialWebsite(List<WebSearchClient.Hit> hits) {
        for (WebSearchClient.Hit h : hits) {
            if (StrUtil.isBlank(h.url())) continue;
            try {
                URI uri = URI.create(h.url());
                String host = uri.getHost();
                if (StrUtil.isBlank(host)) continue;
                String norm = StrUtil.removePrefix(host.toLowerCase(Locale.ROOT), "www.");
                boolean skip = NON_OFFICIAL_HOSTS.stream().anyMatch(d -> norm.equals(d) || norm.endsWith("." + d));
                if (!skip) {
                    return (StrUtil.blankToDefault(uri.getScheme(), "https")) + "://" + host + "/";
                }
            } catch (Exception ignored) {
                // 跳过非法链接
            }
        }
        return null;
    }

    /** 与该客户 / 线索的最近往来（邮件和 WhatsApp 各取最近几条摘要） */
    private List<String> history(ChannelResearchDO r) {
        List<String> out = new ArrayList<>();
        if (r.getCustomerId() == null && r.getClueId() == null) {
            return out;
        }
        LambdaQueryWrapperX<ChannelMailMessageDO> mq = new LambdaQueryWrapperX<>();
        mq.eqIfPresent(ChannelMailMessageDO::getCustomerId, r.getCustomerId());
        if (r.getCustomerId() == null) {
            mq.eq(ChannelMailMessageDO::getClueId, r.getClueId());
        }
        mq.ne(ChannelMailMessageDO::getFolder, ChannelMailMessageDO.FOLDER_DRAFT).orderByDesc(ChannelMailMessageDO::getId).last("LIMIT 8");
        for (ChannelMailMessageDO m : channelMailMessageMapper.selectList(mq)) {
            boolean in = Integer.valueOf(ChannelMailMessageDO.DIRECTION_IN).equals(m.getDirection());
            out.add((in ? "客户来信" : "我方发出") + "（邮件 "
                    + (m.getSentTime() == null ? "" : m.getSentTime().format(DAY)) + "）主题：" + StrUtil.nullToEmpty(m.getSubject())
                    + "；" + HtmlText.snippet(m.getTextBody(), m.getHtmlBody(), 300));
        }
        LambdaQueryWrapperX<ChannelWaConversationDO> cq = new LambdaQueryWrapperX<>();
        cq.eqIfPresent(ChannelWaConversationDO::getCustomerId, r.getCustomerId());
        if (r.getCustomerId() == null) {
            cq.eq(ChannelWaConversationDO::getClueId, r.getClueId());
        }
        for (ChannelWaConversationDO c : channelWaConversationMapper.selectList(cq.last("LIMIT 3"))) {
            List<ChannelWaMessageDO> msgs = channelWaMessageMapper.selectList(new LambdaQueryWrapperX<ChannelWaMessageDO>()
                    .eq(ChannelWaMessageDO::getConversationId, c.getId()).orderByDesc(ChannelWaMessageDO::getId).last("LIMIT 8"));
            Collections.reverse(msgs);
            for (ChannelWaMessageDO m : msgs) {
                if (StrUtil.isNotBlank(m.getTextBody())) {
                    boolean in = Integer.valueOf(ChannelWaMessageDO.DIRECTION_IN).equals(m.getDirection());
                    out.add((in ? "客户" : "我方") + "（WhatsApp "
                            + (m.getMessageTime() == null ? "" : m.getMessageTime().format(DAY)) + "）：" + StrUtil.maxLength(m.getTextBody(), 300));
                }
            }
        }
        return out;
    }

    /** 把用户填的社交主页整理成链接：支持完整链接、@handle、用户名、company/xxx 这类路径 */
    static String socialUrl(String kind, String raw) {
        String v = StrUtil.trimToNull(raw);
        if (v == null) {
            return null;
        }
        boolean fb = "facebook".equals(kind);
        if (v.startsWith("http://") || v.startsWith("https://")) {
            return StrUtil.maxLength(v, 500);
        }
        String host = fb ? "facebook.com" : "linkedin.com";
        if (v.contains(".")) {
            return StrUtil.maxLength("https://" + StrUtil.removePrefix(v, "//"), 500);
        }
        String handle = StrUtil.removePrefix(v, "@");
        if (handle.contains("/")) {
            return StrUtil.maxLength("https://" + host + "/" + handle, 500);
        }
        return StrUtil.maxLength("https://" + host + (fb ? "/" : "/in/") + handle, 500);
    }

    /** 从主页链接里取 handle，作为没有公司名时的搜索关键词 */
    static String socialHandle(String url) {
        if (StrUtil.isBlank(url)) {
            return null;
        }
        try {
            String path = StrUtil.removePrefix(URI.create(url).getPath(), "/");
            path = StrUtil.removePrefix(path, "in/");
            path = StrUtil.removePrefix(path, "company/");
            path = StrUtil.removePrefix(path, "pages/");
            return StrUtil.isBlank(path) ? null : StrUtil.subBefore(path, "/", false).replace('-', ' ');
        } catch (Exception e) {
            return null;
        }
    }

    private static String systemPrompt() {
        return "你是外贸企业的客户背调分析师。根据提供的「客户官网公开页面」「联网搜索结果」和「我方与客户的往来记录」，"
                + "为业务员整理一份客户背调报告：判断对方是谁（贸易商还是终端工厂）、最近在哪采购、买多少、规模和付款信用如何，"
                + "以及该给什么价、要不要预付款、推荐我方哪些产品。\n"
                + "规则：\n1. 事实只能来自提供的资料；资料里没有的写 null 或空数组，不要编造（尤其是规模、营收、成立时间、采购量）。\n"
                + "2. 如果你本身了解这家公司的公开信息，可以写进 modelKnowledge，每条注明「需核实」，不要混进其他字段。\n"
                + "3. 判断类字段（buyerKind、painPoints、quoteAdvice、paymentAdvice、recommendedProducts）是你的分析，要写出依据；依据不足时明确说明。\n"
                + "4. 只整理企业层面的商业信息；联系方式只记录官网公开的公司邮箱、电话、地址，不记录员工个人信息。\n"
                + "5. 用简体中文撰写，公司名、产品名保留原文。\n"
                + "6. 很多客户没有公司名和官网，只有 Facebook / LinkedIn 主页：这时以主页公开信息为主要依据——" +
                "主页名称常是公司名或店主名，简介含行业与地址，帖子能看出产品线和经营规模；在 summary 末尾注明「信息来源：社交主页」。\n"
                + "7. 只输出合法 JSON 对象（不要用 markdown 代码块包裹，字符串内容里引用原文请用中文引号「」不要用未转义的英文双引号，各字段精炼简洁避免超长截断），字段：companyName, countryCode（ISO 二字码）, summary（2~4 句概况）, "
                + "businessType（manufacturer/brand/distributor/wholesaler/retailer/e-commerce/trading/other 之一）, "
                + "buyerKind（{\"kind\": \"trader\" 贸易商/转卖 | \"end_user\" 终端工厂/自用 | \"unknown\", \"reason\": 依据}）, "
                + "mainProducts（数组）, markets（数组）, scale（规模线索，原文依据）, certifications（数组）, "
                + "companyContacts（字符串数组，官网公开的公司联系方式，每项用纯字符串如 \"邮箱：sales@xxx.com\"、\"电话：+1-xxx\"，不要返回对象）, "
                + "purchasing（{\"suppliers\": 最近的供应商或采购来源数组, \"products\": 采购的品类数组, \"volume\": 采购量或频率线索, \"basis\": 依据}）, "
                + "creditSignals（数组：付款能力与信用线索，如成立年限、规模、负面信息）, "
                + "purchasingSignals（数组：他们可能向我们采购什么、依据是什么）, painPoints（数组：对方可能的痛点，如交期、价格、新品、认证）, "
                + "recommendedProducts（数组：[{\"name\": 我方产品名, \"reason\": 推荐理由}]，只能从「我方企业与产品」里挑）, "
                + "quoteAdvice（报价策略建议）, paymentAdvice（付款方式建议，如是否要求预付款、比例）, "
                + "talkingPoints（数组：业务员跟进时的切入点）, risks（数组：需要注意的风险或疑点）, "
                + "modelKnowledge（数组：你自身了解的公开信息，每条注明需核实）, confidence（high/medium/low）。";
    }

    private String userPrompt(ChannelResearchDO r, ResearchClues clues, List<WebsiteFetcher.Page> pages, List<String> history,
                              List<WebSearchClient.Hit> hits, String siteNote) {
        StringBuilder sb = new StringBuilder();
        sb.append("背调对象：").append(StrUtil.blankToDefault(r.getCompanyName(), "（未知）"))
                .append("；官网：").append(StrUtil.blankToDefault(r.getWebsite(), "（无）"));
        if (StrUtil.isNotBlank(clues.email())) {
            sb.append("；邮箱：").append(clues.email());
        }
        if (StrUtil.isNotBlank(clues.phone())) {
            sb.append("；电话/WhatsApp：").append(clues.phone());
        }
        if (StrUtil.isNotBlank(r.getFacebookUrl())) {
            sb.append("；Facebook：").append(r.getFacebookUrl());
        }
        if (StrUtil.isNotBlank(r.getLinkedinUrl())) {
            sb.append("；LinkedIn：").append(r.getLinkedinUrl());
        }
        sb.append("\n");
        if (StrUtil.isNotBlank(clues.rawQuery())) {
            sb.append("业务员提供的原始线索：").append(StrUtil.maxLength(clues.rawQuery(), 300)).append("\n");
        }
        if (siteNote != null) {
            sb.append("官网/联网情况：").append(siteNote).append("\n");
        }
        String ours = channelAiKnowledgeMapper.selectEnabled().stream()
                .filter(k -> !ChannelAiKnowledgeDO.TYPE_FAQ.equals(k.getType()))
                .map(k -> StrUtil.nullToEmpty(k.getTitle()) + "：" + StrUtil.maxLength(k.getContent(), 300))
                .collect(Collectors.joining("\n"));
        if (StrUtil.isNotBlank(ours)) {
            sb.append("\n## 我方企业与产品（用于判断采购信号、推荐产品）\n").append(StrUtil.maxLength(ours, 3000)).append("\n");
        }
        if (!pages.isEmpty()) {
            sb.append("\n## 客户官网公开页面\n");
            for (WebsiteFetcher.Page p : pages) {
                sb.append("### ").append(p.title()).append("（").append(p.url()).append("）\n").append(p.text()).append("\n\n");
            }
        }
        if (!hits.isEmpty()) {
            sb.append("\n## 联网搜索结果（公开网页摘要，可能包含同名公司，注意甄别）\n");
            for (WebSearchClient.Hit h : hits) {
                sb.append("- ").append(h.title()).append("（").append(h.url()).append("）：").append(h.content()).append("\n");
            }
        }
        if (!history.isEmpty()) {
            sb.append("\n## 我方与客户的往来记录（最近）\n").append(String.join("\n", history)).append("\n");
        }
        if (pages.isEmpty() && hits.isEmpty() && history.isEmpty()) {
            sb.append("\n（没有官网、搜索结果和往来记录，只能依据你自身了解的公开信息，请全部写进 modelKnowledge 并注明需核实，其他事实字段留空。）\n");
        }
        return sb.toString();
    }

    private static final ObjectMapper LENIENT_JSON = com.fasterxml.jackson.databind.json.JsonMapper.builder()
            .enable(com.fasterxml.jackson.core.json.JsonReadFeature.ALLOW_UNESCAPED_CONTROL_CHARS)
            .enable(com.fasterxml.jackson.core.json.JsonReadFeature.ALLOW_TRAILING_COMMA)
            .enable(com.fasterxml.jackson.core.json.JsonReadFeature.ALLOW_SINGLE_QUOTES)
            .build();

    public static JsonNode parseReport(String content) {
        String s = stripCodeFence(StrUtil.nullToEmpty(content));
        int i = s.indexOf('{');
        if (i >= 0) {
            int j = s.lastIndexOf('}');
            String candidate = j > i ? s.substring(i, j + 1) : s.substring(i);
            JsonNode direct = tryParseObject(candidate, JSON);
            if (direct != null) {
                return direct;
            }
            JsonNode lenient = tryParseObject(candidate, LENIENT_JSON);
            if (lenient != null) {
                return lenient;
            }
            // 常见坏 JSON 场景：1) 字符串值内夹杂未转义英文双引号；2) 输出超长被截断缺少闭合括号
            String repaired = repairJson(s.substring(i));
            JsonNode fixed = tryParseObject(repaired, LENIENT_JSON);
            if (fixed != null) {
                log.warn("[parseReport] 背调 JSON 存在语法缺陷或截断，已自动修复解析成功");
                return fixed;
            }
            log.warn("[parseReport] 背调 JSON 解析与自动修复均失败，原文长度={}", s.length());
        }
        return JSON.createObjectNode().put("summary", s).put("confidence", "low");
    }

    /**
     * 读取已入库的背调 report JSON；若属于历史解析失败导致整段原始 JSON 被塞进 summary 的脏记录，
     * 自动二次修复为结构化报告，并将字符串数组字段里偶发的对象元素规范化为可读文本，
     * 确保所有前端页面与历史记录无需重跑也能正常展示（杜绝 [object Object]）。
     */
    public static JsonNode parseStoredReport(String storedJson) {
        if (StrUtil.isBlank(storedJson)) {
            return null;
        }
        JsonNode node = tryParseObject(storedJson, LENIENT_JSON);
        if (node == null) {
            node = parseReport(storedJson);
        } else {
            String summary = node.path("summary").asText("");
            if (looksLikeEmbeddedJsonReport(summary)) {
                JsonNode recovered = parseReport(summary);
                if (recovered != null && recovered.isObject()
                        && !looksLikeEmbeddedJsonReport(recovered.path("summary").asText(""))) {
                    node = recovered;
                }
            }
        }
        return normalizeReportNode(node);
    }

    private static final List<String> STRING_ARRAY_FIELDS = List.of(
            "companyContacts", "mainProducts", "markets", "certifications",
            "creditSignals", "purchasingSignals", "painPoints", "talkingPoints",
            "risks", "modelKnowledge");

    private static final List<String> OBJ_LABEL_KEYS = List.of(
            "type", "label", "channel", "platform", "name", "title", "key");

    private static final List<String> OBJ_VALUE_KEYS = List.of(
            "value", "contact", "detail", "text", "content", "info", "email", "phone", "address", "url");

    private static final Map<String, String> OBJ_FIELD_LABELS = Map.ofEntries(
            Map.entry("email", "邮箱"),
            Map.entry("mail", "邮箱"),
            Map.entry("phone", "电话"),
            Map.entry("tel", "电话"),
            Map.entry("telephone", "电话"),
            Map.entry("mobile", "手机"),
            Map.entry("whatsapp", "WhatsApp"),
            Map.entry("address", "地址"),
            Map.entry("website", "官网"),
            Map.entry("url", "链接"),
            Map.entry("linkedin", "LinkedIn"),
            Map.entry("facebook", "Facebook"),
            Map.entry("name", "名称"));

    private static JsonNode normalizeReportNode(JsonNode node) {
        if (!(node instanceof com.fasterxml.jackson.databind.node.ObjectNode obj)) {
            return node;
        }
        for (String field : STRING_ARRAY_FIELDS) {
            normalizeStringArrayField(obj, field);
        }
        if (obj.get("purchasing") instanceof com.fasterxml.jackson.databind.node.ObjectNode purchasing) {
            normalizeStringArrayField(purchasing, "suppliers");
            normalizeStringArrayField(purchasing, "products");
        }
        return obj;
    }

    private static void normalizeStringArrayField(com.fasterxml.jackson.databind.node.ObjectNode parent, String field) {
        JsonNode arr = parent.get(field);
        if (arr == null || !arr.isArray()) {
            return;
        }
        boolean hasNonText = false;
        for (JsonNode item : arr) {
            if (!item.isTextual()) {
                hasNonText = true;
                break;
            }
        }
        if (!hasNonText) {
            return;
        }
        com.fasterxml.jackson.databind.node.ArrayNode out = JSON.createArrayNode();
        for (JsonNode item : arr) {
            String formatted = flattenJsonItem(item);
            if (StrUtil.isNotBlank(formatted)) {
                out.add(formatted);
            }
        }
        parent.set(field, out);
    }

    private static String flattenJsonItem(JsonNode item) {
        if (item == null || item.isNull() || item.isMissingNode()) {
            return "";
        }
        if (item.isTextual()) {
            return item.asText().trim();
        }
        if (item.isValueNode()) {
            return item.asText().trim();
        }
        if (item.isArray()) {
            List<String> parts = new ArrayList<>();
            for (JsonNode child : item) {
                String t = flattenJsonItem(child);
                if (StrUtil.isNotBlank(t)) {
                    parts.add(t);
                }
            }
            return String.join("、", parts);
        }
        if (item.isObject()) {
            int nonEmptyCount = 0;
            java.util.Iterator<Map.Entry<String, JsonNode>> cntIt = item.fields();
            while (cntIt.hasNext()) {
                if (StrUtil.isNotBlank(flattenJsonItem(cntIt.next().getValue()))) {
                    nonEmptyCount++;
                }
            }
            if (nonEmptyCount <= 2) {
                String labelKey = null;
                for (String k : OBJ_LABEL_KEYS) {
                    JsonNode v = item.get(k);
                    if (v != null && v.isTextual() && StrUtil.isNotBlank(v.asText())) {
                        labelKey = k;
                        break;
                    }
                }
                String valKey = null;
                for (String k : OBJ_VALUE_KEYS) {
                    if (k.equals(labelKey)) continue;
                    JsonNode v = item.get(k);
                    if (v != null && !v.isNull() && StrUtil.isNotBlank(flattenJsonItem(v))) {
                        valKey = k;
                        break;
                    }
                }
                if (labelKey != null && valKey != null) {
                    String l = flattenJsonItem(item.get(labelKey));
                    String v = flattenJsonItem(item.get(valKey));
                    return StrUtil.isNotBlank(l) && StrUtil.isNotBlank(v) ? l + "：" + v : StrUtil.blankToDefault(l, v);
                }
            }
            List<String> parts = new ArrayList<>();
            java.util.Iterator<Map.Entry<String, JsonNode>> it = item.fields();
            while (it.hasNext()) {
                Map.Entry<String, JsonNode> e = it.next();
                String text = flattenJsonItem(e.getValue());
                if (StrUtil.isBlank(text)) continue;
                String cnLabel = OBJ_FIELD_LABELS.get(e.getKey().toLowerCase(Locale.ROOT));
                parts.add(cnLabel != null ? cnLabel + "：" + text : text);
            }
            return String.join("，", parts);
        }
        return "";
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> parseStoredReportAsMap(String storedJson) {
        JsonNode node = parseStoredReport(storedJson);
        return node == null ? null : JSON.convertValue(node, Map.class);
    }

    private static boolean looksLikeEmbeddedJsonReport(String text) {
        if (StrUtil.isBlank(text)) {
            return false;
        }
        String t = stripCodeFence(text);
        return t.startsWith("{") && (t.contains("\"summary\"") || t.contains("\"buyerKind\"")
                || t.contains("\"quoteAdvice\"") || t.contains("\"companyName\""));
    }

    private static String stripCodeFence(String raw) {
        String s = StrUtil.nullToEmpty(raw).trim();
        if (s.startsWith("```")) {
            int nl = s.indexOf('\n');
            if (nl >= 0) {
                s = s.substring(nl + 1);
            } else {
                // 兼容 ```json { ... } 写在同一行的情况
                s = s.replaceFirst("^```[a-zA-Z]*\\s*", "");
            }
        }
        if (s.endsWith("```")) {
            s = s.substring(0, s.length() - 3);
        }
        return s.trim();
    }

    private static JsonNode tryParseObject(String json, ObjectMapper mapper) {
        try {
            JsonNode n = mapper.readTree(json);
            return n != null && n.isObject() ? n : null;
        } catch (Exception ignored) {
            return null;
        }
    }

    /**
     * 修复大模型常见坏 JSON：
     * 1. 字符串值内部未转义的英文双引号（如 "联系人"Vicki Luo"（...）"）
     * 2. 字符串内部原始换行/制表符
     * 3. 输出被 max_tokens 截断导致缺少末尾引号和闭合 ] / }
     */
    static String repairJson(String input) {
        StringBuilder out = new StringBuilder(input.length() + 32);
        Deque<Character> stack = new ArrayDeque<>();
        boolean inString = false;
        boolean escaped = false;
        boolean expectingKey = false;
        int len = input.length();

        for (int idx = 0; idx < len; idx++) {
            char ch = input.charAt(idx);
            if (inString) {
                if (escaped) {
                    out.append(ch);
                    escaped = false;
                    continue;
                }
                if (ch == '\\') {
                    out.append(ch);
                    escaped = true;
                    continue;
                }
                if (ch == '\n') {
                    out.append("\\n");
                    continue;
                }
                if (ch == '\r') {
                    continue;
                }
                if (ch == '\t') {
                    out.append("\\t");
                    continue;
                }
                if (ch < 0x20) {
                    out.append(' ');
                    continue;
                }
                if (ch == '"') {
                    if (isLikelyClosingQuote(input, idx, expectingKey, stack.peek())) {
                        out.append('"');
                        inString = false;
                    } else {
                        out.append("\\\"");
                    }
                    continue;
                }
                out.append(ch);
            } else {
                if (ch == '"') {
                    inString = true;
                    out.append(ch);
                } else if (ch == '{') {
                    stack.push('{');
                    expectingKey = true;
                    out.append(ch);
                } else if (ch == '[') {
                    stack.push('[');
                    expectingKey = false;
                    out.append(ch);
                } else if (ch == '}') {
                    if (!stack.isEmpty() && stack.peek() == '{') {
                        stack.pop();
                    }
                    expectingKey = false;
                    out.append(ch);
                    if (stack.isEmpty()) {
                        break;
                    }
                } else if (ch == ']') {
                    if (!stack.isEmpty() && stack.peek() == '[') {
                        stack.pop();
                    }
                    expectingKey = false;
                    out.append(ch);
                } else if (ch == ':') {
                    expectingKey = false;
                    out.append(ch);
                } else if (ch == ',') {
                    expectingKey = !stack.isEmpty() && stack.peek() == '{';
                    out.append(ch);
                } else {
                    out.append(ch);
                }
            }
        }

        if (inString) {
            if (escaped) {
                out.setLength(out.length() - 1);
            }
            out.append('"');
        }

        // 截断收尾：去掉末尾孤立的逗号、冒号或未赋值的残缺键
        String trimmed = out.toString().trim();
        if (trimmed.endsWith(":")) {
            trimmed = trimmed + " null";
        } else if (trimmed.endsWith(",")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1).trim();
        } else if (expectingKey && trimmed.endsWith("\"")) {
            trimmed = trimmed + ": null";
        }
        StringBuilder closed = new StringBuilder(trimmed);
        while (!stack.isEmpty()) {
            char open = stack.pop();
            closed.append(open == '{' ? '}' : ']');
        }
        return closed.toString();
    }

    private static boolean isLikelyClosingQuote(String s, int quoteIdx, boolean expectingKey, Character container) {
        int nextIdx = nextNonWs(s, quoteIdx + 1);
        if (nextIdx < 0) {
            return true;
        }
        char next = s.charAt(nextIdx);
        if (expectingKey) {
            return next == ':';
        }
        if (next == '}' || next == ']') {
            return true;
        }
        if (next == ',') {
            int afterComma = nextNonWs(s, nextIdx + 1);
            if (afterComma < 0) {
                return true;
            }
            char c2 = s.charAt(afterComma);
            if (container != null && container == '{') {
                return c2 == '"' || c2 == '}';
            }
            return c2 == '"' || c2 == '{' || c2 == '[' || c2 == ']'
                    || c2 == '-' || (c2 >= '0' && c2 <= '9')
                    || c2 == 't' || c2 == 'f' || c2 == 'n';
        }
        return false;
    }

    private static int nextNonWs(String s, int from) {
        for (int i = from; i < s.length(); i++) {
            if (!Character.isWhitespace(s.charAt(i))) {
                return i;
            }
        }
        return -1;
    }

    // ==================== 查询与应用 ====================

    public ChannelResearchDO get(Long id) {
        ChannelResearchDO r = channelResearchMapper.selectById(id);
        if (r == null) {
            throw exception(RESEARCH_NOT_EXISTS);
        }
        return r;
    }

    public PageResult<ChannelResearchDO> page(PageParam req, Long customerId, Long clueId) {
        return page(req, customerId, clueId, false);
    }

    public PageResult<ChannelResearchDO> page(PageParam req, Long customerId, Long clueId, boolean onlyCustomer) {
        markStuckAsFailed();
        return channelResearchMapper.selectPage(req, customerId, clueId, null, onlyCustomer);
    }

    /** 执行线程丢失/异常时 running 会一直停住；超过 10 分钟的统一标记失败 */
    private void markStuckAsFailed() {
        try {
            java.time.LocalDateTime deadline = java.time.LocalDateTime.now().minusMinutes(10);
            java.util.List<ChannelResearchDO> stuck = channelResearchMapper.selectList(
                    new LambdaQueryWrapperX<ChannelResearchDO>()
                            .eq(ChannelResearchDO::getStatus, ChannelResearchDO.STATUS_RUNNING)
                            .lt(ChannelResearchDO::getCreateTime, deadline));
            for (ChannelResearchDO x : stuck) {
                fail(x.getId(), "背调超时（超过 10 分钟未完成），请重新发起");
            }
        } catch (Exception e) {
            log.warn("[markStuckAsFailed] {}", e.getMessage());
        }
    }

    /** 每个客户最近一次背调（客户列表「背调结果」列） */
    public List<ChannelResearchDO> latestByCustomers(Collection<Long> customerIds) {
        if (customerIds == null || customerIds.isEmpty()) {
            return List.of();
        }
        markStuckAsFailed();
        List<Long> ids = customerIds.stream().filter(java.util.Objects::nonNull).distinct().limit(200).toList();
        if (ids.isEmpty()) {
            return List.of();
        }
        String in = ids.stream().map(String::valueOf).collect(java.util.stream.Collectors.joining(","));
        // 每个客户只取最新一条背调（原来把客户的全部历史报告都拉到内存再过滤；报告字段是 mediumtext）
        List<ChannelResearchDO> latest = channelResearchMapper.selectList(new LambdaQueryWrapperX<ChannelResearchDO>()
                .inSql(ChannelResearchDO::getId,
                        "SELECT MAX(id) FROM channel_research WHERE deleted = 0 AND customer_id IN (" + in + ") GROUP BY customer_id")
                .orderByDesc(ChannelResearchDO::getId));
        return new ArrayList<>(latest);
    }

    public void delete(Long id) {
        get(id);
        channelResearchMapper.deleteById(id);
    }

    /** 把报告里的公司名、官网、国家补到关联客户 / 线索的空字段上，并把概况追加到备注；返回更新了哪些字段 */
    public List<String> apply(Long id) {
        ChannelResearchDO r = get(id);
        if (!ChannelResearchDO.STATUS_DONE.equals(r.getStatus())) {
            throw exception(RESEARCH_INVALID, "背调还没有完成");
        }
        if (r.getCustomerId() == null && r.getClueId() == null) {
            throw exception(RESEARCH_INVALID, "这份背调没有关联客户或线索");
        }
        JsonNode rep = parseStoredReport(r.getReport());
        String company = text(rep, "companyName");
        String country = text(rep, "countryCode");
        country = country != null && country.matches("(?i)[a-z]{2}") ? country.toUpperCase(Locale.ROOT) : null;
        String summary = text(rep, "summary");
        String note = summary == null ? null : "【AI 背调 " + java.time.LocalDate.now() + "】" + summary;
        List<String> changed = new ArrayList<>();
        if (r.getCustomerId() != null) {
            CrmCustomerDO c = crmCustomerMapper.selectById(r.getCustomerId());
            if (c != null) {
                CrmCustomerDO u = new CrmCustomerDO().setId(c.getId());
                String nextRemark = null;
                if (StrUtil.isBlank(c.getCompanyName()) && company != null) { u.setCompanyName(company); changed.add("公司名称"); }
                if (StrUtil.isBlank(c.getWebsite()) && r.getWebsite() != null) { u.setWebsite(r.getWebsite()); changed.add("官网"); }
                if (StrUtil.isBlank(c.getCountryCode()) && country != null) { u.setCountryCode(country); changed.add("国家"); }
                if (note != null && !StrUtil.contains(c.getRemark(), note)) {
                    nextRemark = StrUtil.maxLength(StrUtil.isBlank(c.getRemark()) ? note : c.getRemark() + "\n" + note, 1000);
                    u.setRemark(nextRemark);
                    changed.add("备注");
                }
                crmCustomerMapper.updateById(u);
                if (nextRemark != null) {
                    // 追加备注可能触发 1000 字截断而改变黑板尾部字段，显式同步派生列
                    crmCustomerMapper.syncDealBoardColumns(c.getId(), nextRemark);
                }
            }
        } else {
            CrmClueDO c = crmClueMapper.selectById(r.getClueId());
            if (c != null) {
                CrmClueDO u = new CrmClueDO().setId(c.getId());
                if (StrUtil.isBlank(c.getCompanyName()) && company != null) { u.setCompanyName(company); changed.add("公司名称"); }
                if (StrUtil.isBlank(c.getWebsite()) && r.getWebsite() != null) { u.setWebsite(r.getWebsite()); changed.add("官网"); }
                if (StrUtil.isBlank(c.getCountryCode()) && country != null) { u.setCountryCode(country); changed.add("国家"); }
                if (note != null && !StrUtil.contains(c.getRemark(), note)) {
                    u.setRemark(StrUtil.maxLength(StrUtil.isBlank(c.getRemark()) ? note : c.getRemark() + "\n" + note, 1000));
                    changed.add("备注");
                }
                crmClueMapper.updateById(u);
            }
        }
        return changed;
    }

    private static String text(JsonNode n, String k) {
        JsonNode v = n.path(k);
        return v.isMissingNode() || v.isNull() || StrUtil.isBlank(v.asText()) ? null : v.asText().trim();
    }

}
