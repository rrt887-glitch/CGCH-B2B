package cn.iocoder.yudao.module.channel.service.quickreply;

import cn.hutool.core.io.FileUtil;
import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.common.exception.enums.GlobalErrorCodeConstants;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.framework.security.core.service.SecurityFrameworkService;
import cn.iocoder.yudao.module.channel.dal.dataobject.quickreply.ChannelQuickReplyCategoryDO;
import cn.iocoder.yudao.module.channel.dal.dataobject.quickreply.ChannelQuickReplyDO;
import cn.iocoder.yudao.module.channel.dal.mysql.quickreply.ChannelQuickReplyCategoryMapper;
import cn.iocoder.yudao.module.channel.dal.mysql.quickreply.ChannelQuickReplyMapper;
import cn.iocoder.yudao.module.channel.service.file.ChannelFileHelper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.util.*;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.channel.enums.ErrorCodeConstants.AI_LLM_FAIL;

/**
 * 话术库（原快捷回复）：支持分类组织、正文变量与多附件配套，分全员可用（管理员维护）与个人可用（仅本人可见）
 */
@Service
public class ChannelQuickReplyService {

    public static final String PERMISSION_MANAGE = "channel:quick-reply:manage";
    public static final int MAX_ATTACHMENTS = 5;
    private static final Set<String> BLOCKED_EXTS = Set.of(
            "exe", "bat", "cmd", "com", "scr", "msi", "vbs", "js", "ps1", "sh", "jar");
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final TypeReference<List<ChannelQuickReplyDO.Attachment>> ATT_LIST_TYPE = new TypeReference<>() {
    };

    @Resource
    private ChannelQuickReplyMapper channelQuickReplyMapper;

    @Resource
    private ChannelFileHelper channelFileHelper;
    @Resource
    private cn.iocoder.yudao.module.channel.dal.mysql.whatsapp.ChannelWaMessageMapper channelWaMessageMapper;
    @Resource
    private cn.iocoder.yudao.module.channel.dal.mysql.mail.ChannelMailAttachmentMapper channelMailAttachmentMapper;
    @Resource
    private ChannelQuickReplyCategoryMapper categoryMapper;
    @Resource
    private SecurityFrameworkService securityFrameworkService;
    @Resource
    private cn.iocoder.yudao.module.channel.dal.mysql.ai.ChannelAiConfigMapper channelAiConfigMapper;

    // ==================== 话术分类 ====================

    public Map<String, Object> listCategoriesSummary(Long userId) {
        List<ChannelQuickReplyCategoryDO> categories = categoryMapper.selectOrdered();
        List<ChannelQuickReplyDO> visible = channelQuickReplyMapper.selectVisible(userId, null);
        Set<Long> validCatIds = new HashSet<>();
        for (ChannelQuickReplyCategoryDO c : categories) {
            validCatIds.add(c.getId());
        }
        Map<Long, Integer> countByCat = new HashMap<>();
        int uncategorized = 0;
        for (ChannelQuickReplyDO item : visible) {
            Long cid = item.getCategoryId();
            if (cid == null || cid <= 0 || !validCatIds.contains(cid)) {
                uncategorized++;
            } else {
                countByCat.merge(cid, 1, Integer::sum);
            }
        }
        for (ChannelQuickReplyCategoryDO c : categories) {
            c.setCount(countByCat.getOrDefault(c.getId(), 0));
        }
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("categories", categories);
        res.put("totalCount", visible.size());
        res.put("uncategorizedCount", uncategorized);
        return res;
    }

    public Long saveCategory(Long userId, ChannelQuickReplyCategoryDO req) {
        String name = StrUtil.trim(req == null ? null : req.getName());
        if (StrUtil.isBlank(name)) {
            throw exception(AI_LLM_FAIL, "请填写分类名称");
        }
        name = StrUtil.maxLength(name, 100);
        String desc = StrUtil.maxLength(StrUtil.trimToEmpty(req.getDescription()), 250);
        int sort = req.getSort() == null ? 0 : req.getSort();

        ChannelQuickReplyCategoryDO same = categoryMapper.selectByName(name);
        if (same != null && !Objects.equals(same.getId(), req.getId())) {
            throw exception(AI_LLM_FAIL, "分类名称「" + name + "」已存在");
        }
        if (req.getId() == null) {
            ChannelQuickReplyCategoryDO created = ChannelQuickReplyCategoryDO.builder()
                    .name(name).description(desc).sort(sort).build();
            categoryMapper.insert(created);
            return created.getId();
        }
        ChannelQuickReplyCategoryDO old = categoryMapper.selectById(req.getId());
        if (old == null) {
            throw exception(AI_LLM_FAIL, "分类不存在");
        }
        if (!securityFrameworkService.hasPermission(PERMISSION_MANAGE)
                && !Objects.equals(String.valueOf(userId), old.getCreator())) {
            throw exception(GlobalErrorCodeConstants.FORBIDDEN);
        }
        categoryMapper.update(null, new LambdaUpdateWrapper<ChannelQuickReplyCategoryDO>()
                .eq(ChannelQuickReplyCategoryDO::getId, req.getId())
                .set(ChannelQuickReplyCategoryDO::getName, name)
                .set(ChannelQuickReplyCategoryDO::getDescription, desc)
                .set(ChannelQuickReplyCategoryDO::getSort, sort));
        return req.getId();
    }

    @Transactional(rollbackFor = Exception.class)
    public void deleteCategory(Long userId, Long id) {
        ChannelQuickReplyCategoryDO old = id == null ? null : categoryMapper.selectById(id);
        if (old == null) {
            throw exception(AI_LLM_FAIL, "分类不存在");
        }
        if (!securityFrameworkService.hasPermission(PERMISSION_MANAGE)) {
            long entCount = channelQuickReplyMapper.selectCount(new LambdaQueryWrapperX<ChannelQuickReplyDO>()
                    .eq(ChannelQuickReplyDO::getCategoryId, id)
                    .eq(ChannelQuickReplyDO::getScope, ChannelQuickReplyDO.SCOPE_ENTERPRISE));
            if (entCount > 0 || !Objects.equals(String.valueOf(userId), old.getCreator())) {
                throw exception(GlobalErrorCodeConstants.FORBIDDEN);
            }
        }
        // 删除分类后，原分类下模板自动归入「未分类」，不丢失任何话术
        channelQuickReplyMapper.update(null, new LambdaUpdateWrapper<ChannelQuickReplyDO>()
                .eq(ChannelQuickReplyDO::getCategoryId, id)
                .set(ChannelQuickReplyDO::getCategoryId, null));
        categoryMapper.deleteById(id);
    }

    // ==================== 话术模板 ====================

    public List<ChannelQuickReplyDO> list(Long userId, String keyword) {
        return list(userId, null, false, keyword);
    }

    public List<ChannelQuickReplyDO> list(Long userId, Long categoryId, boolean uncategorized, String keyword) {
        List<ChannelQuickReplyDO> list = channelQuickReplyMapper.selectVisible(
                userId, categoryId, uncategorized, StrUtil.trimToNull(keyword));
        if (uncategorized) {
            // 若分类已被删除但残留旧 categoryId，也一并归入未分类视图
            Set<Long> validCatIds = new HashSet<>();
            categoryMapper.selectOrdered().forEach(c -> validCatIds.add(c.getId()));
            List<ChannelQuickReplyDO> all = channelQuickReplyMapper.selectVisible(userId, null, false, StrUtil.trimToNull(keyword));
            list = all.stream().filter(r -> r.getCategoryId() == null || r.getCategoryId() <= 0 || !validCatIds.contains(r.getCategoryId())).toList();
        }
        list.forEach(this::hydrateAttachments);
        return list;
    }

    private void hydrateAttachments(ChannelQuickReplyDO r) {
        if (r == null) {
            return;
        }
        r.setAttachments(parseAttachments(r.getAttachmentsJson()));
    }

    public static List<ChannelQuickReplyDO.Attachment> parseAttachments(String json) {
        if (StrUtil.isBlank(json)) {
            return Collections.emptyList();
        }
        try {
            List<ChannelQuickReplyDO.Attachment> parsed = JSON.readValue(json, ATT_LIST_TYPE);
            return parsed == null ? Collections.emptyList() : parsed;
        } catch (Exception ignore) {
            return Collections.emptyList();
        }
    }

    private static String serializeAttachments(List<ChannelQuickReplyDO.Attachment> list) {
        if (list == null || list.isEmpty()) {
            return null;
        }
        if (list.size() > MAX_ATTACHMENTS) {
            throw exception(AI_LLM_FAIL, "单条话术最多添加 " + MAX_ATTACHMENTS + " 个附件");
        }
        List<ChannelQuickReplyDO.Attachment> cleaned = new ArrayList<>();
        for (ChannelQuickReplyDO.Attachment a : list) {
            if (a == null || StrUtil.isBlank(a.getUrl())) {
                continue;
            }
            cleaned.add(ChannelQuickReplyDO.Attachment.builder()
                    .name(StrUtil.maxLength(StrUtil.blankToDefault(StrUtil.trim(a.getName()), "附件"), 200))
                    .url(StrUtil.trim(a.getUrl()))
                    .size(a.getSize() == null || a.getSize() < 0 ? 0L : a.getSize())
                    .mimeType(StrUtil.maxLength(StrUtil.blankToDefault(StrUtil.trim(a.getMimeType()), "application/octet-stream"), 120))
                    .build());
        }
        if (cleaned.isEmpty()) {
            return null;
        }
        try {
            return JSON.writeValueAsString(cleaned);
        } catch (Exception e) {
            throw exception(AI_LLM_FAIL, "附件信息保存失败");
        }
    }

    private ChannelQuickReplyDO getEditable(Long userId, Long id) {
        ChannelQuickReplyDO r = id == null ? null : channelQuickReplyMapper.selectById(id);
        boolean mine = r != null && ChannelQuickReplyDO.SCOPE_PERSONAL.equals(r.getScope()) && Objects.equals(r.getOwnerUserId(), userId);
        boolean shared = r != null && ChannelQuickReplyDO.SCOPE_ENTERPRISE.equals(r.getScope());
        if (!mine && !shared) {
            throw exception(AI_LLM_FAIL, "话术不存在");
        }
        if (shared) {
            checkManage();
        }
        return r;
    }

    private void checkManage() {
        if (!securityFrameworkService.hasPermission(PERMISSION_MANAGE)) {
            throw exception(GlobalErrorCodeConstants.FORBIDDEN);
        }
    }

    public Long save(Long userId, ChannelQuickReplyDO req) {
        if (req == null || StrUtil.isBlank(req.getTitle()) || StrUtil.isBlank(req.getContent())) {
            throw exception(AI_LLM_FAIL, "请填写标题和话术内容");
        }
        String scope = ChannelQuickReplyDO.SCOPE_ENTERPRISE.equals(req.getScope()) ? ChannelQuickReplyDO.SCOPE_ENTERPRISE
                : ChannelQuickReplyDO.SCOPE_PERSONAL;
        if (ChannelQuickReplyDO.SCOPE_ENTERPRISE.equals(scope)) {
            checkManage();
        }
        Long categoryId = req.getCategoryId() != null && req.getCategoryId() > 0 ? req.getCategoryId() : null;
        if (categoryId != null && categoryMapper.selectById(categoryId) == null) {
            throw exception(AI_LLM_FAIL, "所选话术分类不存在");
        }
        String attJson = serializeAttachments(req.getAttachments());
        Long ownerUserId = ChannelQuickReplyDO.SCOPE_PERSONAL.equals(scope) ? userId : null;
        String title = StrUtil.maxLength(req.getTitle().trim(), 100);
        String content = StrUtil.maxLength(req.getContent().trim(), 4000);
        int sort = req.getSort() == null ? 0 : req.getSort();

        // 同归属范围下重复话术标题检测
        LambdaQueryWrapperX<ChannelQuickReplyDO> dupQ = new LambdaQueryWrapperX<ChannelQuickReplyDO>()
                .eq(ChannelQuickReplyDO::getScope, scope)
                .eq(ChannelQuickReplyDO::getTitle, title)
                .neIfPresent(ChannelQuickReplyDO::getId, req.getId());
        if (ChannelQuickReplyDO.SCOPE_PERSONAL.equals(scope)) {
            dupQ.eq(ChannelQuickReplyDO::getOwnerUserId, userId);
        }
        ChannelQuickReplyDO dup = channelQuickReplyMapper.selectOne(dupQ.last("LIMIT 1"));
        if (dup != null) {
            throw exception(AI_LLM_FAIL, "话术标题「" + title + "」已存在，请修改标题或直接编辑原话术");
        }
        // 同归属范围下重复纯文本话术正文检测（避免同一条聊天消息被重复收藏入库）
        if (StrUtil.isBlank(attJson)) {
            LambdaQueryWrapperX<ChannelQuickReplyDO> dupContentQ = new LambdaQueryWrapperX<ChannelQuickReplyDO>()
                    .eq(ChannelQuickReplyDO::getScope, scope)
                    .eq(ChannelQuickReplyDO::getContent, content)
                    .neIfPresent(ChannelQuickReplyDO::getId, req.getId());
            if (ChannelQuickReplyDO.SCOPE_PERSONAL.equals(scope)) {
                dupContentQ.eq(ChannelQuickReplyDO::getOwnerUserId, userId);
            }
            ChannelQuickReplyDO dupContent = channelQuickReplyMapper.selectOne(dupContentQ.last("LIMIT 1"));
            if (dupContent != null) {
                throw exception(AI_LLM_FAIL, "话术库中已存在相同正文的话术「" + dupContent.getTitle() + "」，请勿重复添加");
            }
        }

        if (req.getId() == null) {
            ChannelQuickReplyDO r = ChannelQuickReplyDO.builder()
                    .categoryId(categoryId)
                    .scope(scope)
                    .ownerUserId(ownerUserId)
                    .title(title)
                    .content(content)
                    .attachmentsJson(attJson)
                    .sort(sort)
                    .useCount(0)
                    .build();
            channelQuickReplyMapper.insert(r);
            return r.getId();
        } else {
            ChannelQuickReplyDO old = getEditable(userId, req.getId());
            String oldAttJson = old.getAttachmentsJson();
            channelQuickReplyMapper.update(null, new LambdaUpdateWrapper<ChannelQuickReplyDO>()
                    .eq(ChannelQuickReplyDO::getId, req.getId())
                    .set(ChannelQuickReplyDO::getCategoryId, categoryId)
                    .set(ChannelQuickReplyDO::getScope, scope)
                    .set(ChannelQuickReplyDO::getOwnerUserId, ownerUserId)
                    .set(ChannelQuickReplyDO::getTitle, title)
                    .set(ChannelQuickReplyDO::getContent, content)
                    .set(ChannelQuickReplyDO::getAttachmentsJson, attJson)
                    .set(ChannelQuickReplyDO::getSort, sort));
            // 编辑时移掉的附件也要回收（仍被其它话术引用的保留）
            cleanupOrphanAttachments(oldAttJson, req.getId());
            return req.getId();
        }
    }

    @Transactional(rollbackFor = Exception.class)
    public void moveCategory(Long userId, List<Long> ids, Long categoryId) {
        if (ids == null || ids.isEmpty()) {
            return;
        }
        Long targetCatId = categoryId != null && categoryId > 0 ? categoryId : null;
        if (targetCatId != null && categoryMapper.selectById(targetCatId) == null) {
            throw exception(AI_LLM_FAIL, "目标分类不存在");
        }
        for (Long id : ids) {
            getEditable(userId, id);
        }
        channelQuickReplyMapper.update(null, new LambdaUpdateWrapper<ChannelQuickReplyDO>()
                .in(ChannelQuickReplyDO::getId, ids)
                .set(ChannelQuickReplyDO::getCategoryId, targetCatId));
    }

    public ChannelQuickReplyDO.Attachment uploadAttachment(Long userId, MultipartFile file) throws Exception {
        if (file == null || file.isEmpty()) {
            throw exception(AI_LLM_FAIL, "请选择要上传的附件文件");
        }
        byte[] bytes = file.getBytes();
        if (bytes.length == 0) {
            throw exception(AI_LLM_FAIL, "上传的文件内容为空");
        }
        if (bytes.length > ChannelFileHelper.MAX_BYTES) {
            throw exception(AI_LLM_FAIL, "单个附件不能超过 25MB");
        }
        String rawName = StrUtil.blankToDefault(FileUtil.getName(StrUtil.nullToEmpty(file.getOriginalFilename())), "attachment");
        String ext = StrUtil.nullToEmpty(FileUtil.extName(rawName)).toLowerCase();
        if (BLOCKED_EXTS.contains(ext)) {
            throw exception(AI_LLM_FAIL, "不支持上传可执行脚本文件（." + ext + "）");
        }
        String mimeType = StrUtil.blankToDefault(file.getContentType(), "application/octet-stream");
        String url = channelFileHelper.save(bytes, rawName, "quick-reply", mimeType);
        return ChannelQuickReplyDO.Attachment.builder()
                .name(StrUtil.maxLength(rawName, 200))
                .url(url)
                .size((long) bytes.length)
                .mimeType(StrUtil.maxLength(mimeType, 120))
                .build();
    }

    public boolean isAttachmentUrlAllowed(Long userId, String url) {
        if (StrUtil.isBlank(url)) {
            return false;
        }
        String target = url.trim();
        for (ChannelQuickReplyDO r : channelQuickReplyMapper.selectVisible(userId, null)) {
            for (ChannelQuickReplyDO.Attachment a : parseAttachments(r.getAttachmentsJson())) {
                if (target.equals(a.getUrl())) {
                    return true;
                }
            }
        }
        return false;
    }

    @Transactional(rollbackFor = Exception.class)
    public void delete(Long userId, Long id) {
        ChannelQuickReplyDO old = getEditable(userId, id);
        String oldAttJson = old.getAttachmentsJson();
        channelQuickReplyMapper.deleteById(id);
        // 删除话术后回收它上传的附件，避免文件服务里残留无人引用的文件
        cleanupOrphanAttachments(oldAttJson, null);
    }

    /** 文件是否仍被已发送的会话消息或邮件附件引用 */
    private boolean referencedByMessages(String url) {
        long waCount = channelWaMessageMapper.selectCount(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<cn.iocoder.yudao.module.channel.dal.dataobject.whatsapp.ChannelWaMessageDO>()
                        .eq(cn.iocoder.yudao.module.channel.dal.dataobject.whatsapp.ChannelWaMessageDO::getFileUrl, url));
        if (waCount > 0) {
            return true;
        }
        long mailCount = channelMailAttachmentMapper.selectCount(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<cn.iocoder.yudao.module.channel.dal.dataobject.mail.ChannelMailAttachmentDO>()
                        .eq(cn.iocoder.yudao.module.channel.dal.dataobject.mail.ChannelMailAttachmentDO::getFileUrl, url));
        return mailCount > 0;
    }

    /**
     * 回收附件文件：同一 URL 仍被其它话术引用时保留，否则删除。
     *
     * @param attJson   待检查的附件 JSON
     * @param excludeId 排除的话术编号（更新场景传当前 id，删除后传 null）
     */
    private void cleanupOrphanAttachments(String attJson, Long excludeId) {
        for (ChannelQuickReplyDO.Attachment a : parseAttachments(attJson)) {
            String url = a.getUrl();
            if (StrUtil.isBlank(url)) {
                continue;
            }
            com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<ChannelQuickReplyDO> used =
                    new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<ChannelQuickReplyDO>()
                            .like(ChannelQuickReplyDO::getAttachmentsJson, url);
            if (excludeId != null) {
                used.ne(ChannelQuickReplyDO::getId, excludeId);
            }
            if (channelQuickReplyMapper.selectCount(used) > 0) {
                continue;
            }
            // 附件可能已经随消息发出去了：会话消息 / 邮件附件里还引用的文件不能删，
            // 否则历史聊天记录里的图片、文件会变成 404
            if (referencedByMessages(url)) {
                continue;
            }
            channelFileHelper.deleteByUrl(url);
        }
    }

    /** 业务员用了一次：计数，常用的排在前面 */
    public void used(Long userId, Long id) {
        ChannelQuickReplyDO r = id == null ? null : channelQuickReplyMapper.selectById(id);
        if (r != null && (ChannelQuickReplyDO.SCOPE_ENTERPRISE.equals(r.getScope()) || Objects.equals(r.getOwnerUserId(), userId))) {
            channelQuickReplyMapper.incrementUse(id);
        }
    }

    /**
     * 聊天消息一键加入话术库：AI 自动生成话术标题、推荐已有分类、识别客户姓名/公司/产品并替换为通用变量。
     * 未配置大模型或超时自动降级为规则提炼，绝不阻塞业务员收藏操作。
     */
    public Map<String, Object> aiExtractFromMessage(String text, String context,
                                                    String customerName, String companyName, String productName) {
        String raw = StrUtil.trimToEmpty(text);
        List<ChannelQuickReplyCategoryDO> categories = categoryMapper.selectOrdered();

        // 1. 规则兜底：先准备默认标题与通用变量替换
        String fallbackTitle = buildFallbackTitle(raw);
        List<Map<String, String>> fallbackVars = new ArrayList<>();
        String fallbackContent = replaceKnownVariables(raw, customerName, companyName, productName, fallbackVars);
        Long fallbackCatId = matchCategoryByKeyword(raw + " " + StrUtil.nullToEmpty(context), categories);

        cn.iocoder.yudao.module.channel.dal.dataobject.ai.ChannelAiConfigDO cfg = channelAiConfigMapper.selectCurrent();
        if (cfg != null && !StrUtil.hasBlank(cfg.getLlmBaseUrl(), cfg.getLlmApiKey(), cfg.getLlmModel()) && StrUtil.isNotBlank(raw)) {
            try {
                String catListStr = categories.isEmpty() ? "（暂无已有分类）"
                        : categories.stream().map(c -> c.getId() + ":" + c.getName()).reduce((a, b) -> a + "；" + b).orElse("");
                String sys = "你是外贸 B2B 话术沉淀助手。请根据给定的聊天消息与上下文，返回严格合法的 JSON 对象（不要用 markdown 代码块）：\n"
                        + "{\"title\": \"4~14字简明中文话术标题\", \"categoryId\": 匹配到的已有分类数字ID或null, "
                        + "\"replacedContent\": \"保留原话术语言与语气，仅把其中具体客户姓名替换为{name}、客户公司名替换为{company}、具体型号/产品名替换为{product}后的正文\", "
                        + "\"variables\": [{\"original\": \"被替换原词\", \"placeholder\": \"{name}/{company}/{product}\", \"label\": \"客户姓名/公司名称/产品名称\"}]}";
                StringBuilder usr = new StringBuilder();
                usr.append("已有话术分类：").append(catListStr).append("\n");
                if (StrUtil.isNotBlank(customerName)) usr.append("当前客户姓名：").append(customerName.trim()).append("\n");
                if (StrUtil.isNotBlank(companyName)) usr.append("当前客户公司：").append(companyName.trim()).append("\n");
                if (StrUtil.isNotBlank(productName)) usr.append("客户需求产品：").append(productName.trim()).append("\n");
                if (StrUtil.isNotBlank(context)) usr.append("近期聊天上下文：\n").append(StrUtil.maxLength(context.trim(), 800)).append("\n");
                usr.append("待收藏的优质消息正文：\n").append(StrUtil.maxLength(raw, 2000));

                cn.iocoder.yudao.module.channel.service.ai.LlmClient.Result res =
                        cn.iocoder.yudao.module.channel.service.ai.LlmClient.chatJson(
                                cfg.getLlmBaseUrl(), cfg.getLlmApiKey(), cfg.getLlmModel(),
                                List.of(cn.iocoder.yudao.module.channel.service.ai.LlmClient.Message.system(sys),
                                        cn.iocoder.yudao.module.channel.service.ai.LlmClient.Message.user(usr.toString())),
                                0.2);
                com.fasterxml.jackson.databind.JsonNode node = JSON.readTree(
                        res.content().replaceAll("^```(?:json)?\\s*", "").replaceAll("\\s*```$", "").trim());
                String aiTitle = StrUtil.maxLength(StrUtil.trim(node.path("title").asText("")), 60);
                String aiContent = StrUtil.trim(node.path("replacedContent").asText(""));
                Long aiCatId = node.path("categoryId").isNumber() ? node.path("categoryId").asLong() : null;
                boolean validCat = aiCatId != null && categories.stream().anyMatch(c -> Objects.equals(c.getId(), aiCatId));

                List<Map<String, String>> aiVars = new ArrayList<>();
                if (node.path("variables").isArray()) {
                    for (com.fasterxml.jackson.databind.JsonNode v : node.path("variables")) {
                        String orig = StrUtil.trim(v.path("original").asText(""));
                        String ph = StrUtil.trim(v.path("placeholder").asText(""));
                        String lbl = StrUtil.blankToDefault(StrUtil.trim(v.path("label").asText("")), "通用变量");
                        if (StrUtil.isNotBlank(orig) && StrUtil.isNotBlank(ph)) {
                            aiVars.add(Map.of("original", orig, "placeholder", ph, "label", lbl));
                        }
                    }
                }
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("title", StrUtil.blankToDefault(aiTitle, fallbackTitle));
                out.put("categoryId", validCat ? aiCatId : fallbackCatId);
                out.put("replacedContent", StrUtil.blankToDefault(aiContent, fallbackContent));
                out.put("variables", aiVars.isEmpty() ? fallbackVars : aiVars);
                return out;
            } catch (Exception ignored) {
                // 大模型不可用时静默走规则兜底
            }
        }

        Map<String, Object> fallback = new LinkedHashMap<>();
        fallback.put("title", fallbackTitle);
        fallback.put("categoryId", fallbackCatId);
        fallback.put("replacedContent", fallbackContent);
        fallback.put("variables", fallbackVars);
        return fallback;
    }

    private static String buildFallbackTitle(String raw) {
        if (StrUtil.isBlank(raw)) {
            return "快捷话术";
        }
        String firstLine = raw.split("[\\r\\n。.!?！？]+")[0].trim();
        return StrUtil.maxLength(StrUtil.blankToDefault(firstLine, "快捷话术"), 20);
    }

    private static String replaceKnownVariables(String raw, String customerName, String companyName, String productName,
                                                List<Map<String, String>> outVars) {
        String out = raw;
        if (StrUtil.isNotBlank(customerName) && customerName.trim().length() >= 2
                && StrUtil.containsIgnoreCase(out, customerName.trim())) {
            out = out.replaceAll("(?i)" + java.util.regex.Pattern.quote(customerName.trim()), "{name}");
            outVars.add(Map.of("original", customerName.trim(), "placeholder", "{name}", "label", "客户姓名"));
        }
        if (StrUtil.isNotBlank(companyName) && companyName.trim().length() >= 2
                && StrUtil.containsIgnoreCase(out, companyName.trim())) {
            out = out.replaceAll("(?i)" + java.util.regex.Pattern.quote(companyName.trim()), "{company}");
            outVars.add(Map.of("original", companyName.trim(), "placeholder", "{company}", "label", "客户公司"));
        }
        if (StrUtil.isNotBlank(productName) && productName.trim().length() >= 2
                && StrUtil.containsIgnoreCase(out, productName.trim())) {
            out = out.replaceAll("(?i)" + java.util.regex.Pattern.quote(productName.trim()), "{product}");
            outVars.add(Map.of("original", productName.trim(), "placeholder", "{product}", "label", "需求产品"));
        }
        return out;
    }

    private static Long matchCategoryByKeyword(String text, List<ChannelQuickReplyCategoryDO> categories) {
        if (StrUtil.isBlank(text) || categories == null || categories.isEmpty()) {
            return null;
        }
        String lower = text.toLowerCase(Locale.ROOT);
        for (ChannelQuickReplyCategoryDO c : categories) {
            if (StrUtil.isNotBlank(c.getName()) && lower.contains(c.getName().trim().toLowerCase(Locale.ROOT))) {
                return c.getId();
            }
        }
        return null;
    }

}
