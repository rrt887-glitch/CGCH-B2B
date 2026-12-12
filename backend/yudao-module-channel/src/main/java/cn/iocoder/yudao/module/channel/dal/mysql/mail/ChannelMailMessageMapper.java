package cn.iocoder.yudao.module.channel.dal.mysql.mail;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.common.pojo.PageResult;
import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.channel.controller.admin.mail.vo.ChannelMailMessagePageReqVO;
import cn.iocoder.yudao.module.channel.dal.dataobject.mail.ChannelMailMessageDO;
import org.apache.ibatis.annotations.Mapper;

import java.util.Collection;
import cn.iocoder.yudao.module.channel.service.mail.MailSenderNoise;
import cn.iocoder.yudao.module.channel.util.SqlLikeUtils;
import cn.iocoder.yudao.module.channel.util.SqlRegexpUtils;

@Mapper
public interface ChannelMailMessageMapper extends BaseMapperX<ChannelMailMessageDO> {

    /** 列表视图：inbox 收件箱、unreplied 未回复、sent 已发送、draft 草稿、trash 已删除 */
    default PageResult<ChannelMailMessageDO> selectPage(ChannelMailMessagePageReqVO req, Collection<Long> accountIds) {
        LambdaQueryWrapperX<ChannelMailMessageDO> q = new LambdaQueryWrapperX<ChannelMailMessageDO>()
                .in(ChannelMailMessageDO::getAccountId, accountIds)
                .eqIfPresent(ChannelMailMessageDO::getCustomerId, req.getCustomerId());
        String view = StrUtil.blankToDefault(req.getView(), "inbox");
        switch (view) {
            case "unreplied" -> q.eq(ChannelMailMessageDO::getFolder, ChannelMailMessageDO.FOLDER_INBOX)
                    .eq(ChannelMailMessageDO::getReplied, false);
            case "sent" -> q.eq(ChannelMailMessageDO::getFolder, ChannelMailMessageDO.FOLDER_SENT);
            case "draft" -> q.eq(ChannelMailMessageDO::getFolder, ChannelMailMessageDO.FOLDER_DRAFT);
            case "trash" -> q.eq(ChannelMailMessageDO::getFolder, ChannelMailMessageDO.FOLDER_TRASH);
            case "archive" -> q.eq(ChannelMailMessageDO::getFolder, ChannelMailMessageDO.FOLDER_ARCHIVE);
            default -> q.eq(ChannelMailMessageDO::getFolder, ChannelMailMessageDO.FOLDER_INBOX);
        }
        // MAIL-01：只看客户邮件，过滤营销 / 平台通知发件人
        if (Boolean.TRUE.equals(req.getOnlyCustomer())) {
            q.apply("NOT (LOWER(from_address) REGEXP {0})", MailSenderNoise.sqlDomainPattern());
            q.apply("NOT (LOWER(SUBSTRING_INDEX(from_address, '@', 1)) REGEXP {0})", MailSenderNoise.sqlLocalPattern());
        }
        if (StrUtil.isNotBlank(req.getKeyword())) {
            String raw = req.getKeyword().trim();
            if (SqlRegexpUtils.isAsciiWord(raw)) {
                // MAIL-06：ASCII 单词按词边界匹配，搜 NDA 不再命中 Monday
                String re = SqlRegexpUtils.wordRegexp(raw);
                q.apply("(LOWER(subject) REGEXP {0} OR LOWER(from_address) REGEXP {0} "
                        + "OR LOWER(from_name) REGEXP {0} OR LOWER(to_addresses) REGEXP {0})", re);
            } else {
                String kw = SqlLikeUtils.escape(raw);
                q.and(w -> w.like(ChannelMailMessageDO::getSubject, kw).or()
                        .like(ChannelMailMessageDO::getFromAddress, kw).or()
                        .like(ChannelMailMessageDO::getFromName, kw).or()
                        .like(ChannelMailMessageDO::getToAddresses, kw));
            }
        }
        q.orderByDesc(ChannelMailMessageDO::getSentTime).orderByDesc(ChannelMailMessageDO::getId);
        // 列表不返回正文：SQL 层就不查 text_body / html_body（mediumtext，单封可达几 MB），避免白读一堆正文
        q.select(ChannelMailMessageDO.class, info -> !"text_body".equals(info.getColumn())
                && !"html_body".equals(info.getColumn()));
        return selectPage(req, q);
    }

    default ChannelMailMessageDO selectByAccountIdAndMessageId(Long accountId, String messageId) {
        return selectOne(ChannelMailMessageDO::getAccountId, accountId, ChannelMailMessageDO::getMessageId, messageId);
    }

    default ChannelMailMessageDO selectByImapUid(Long accountId, Long uidValidity, Long imapUid) {
        return selectOne(new LambdaQueryWrapperX<ChannelMailMessageDO>()
                .eq(ChannelMailMessageDO::getAccountId, accountId)
                .eq(ChannelMailMessageDO::getImapUidValidity, uidValidity)
                .eq(ChannelMailMessageDO::getImapUid, imapUid));
    }

    default Long selectUnrepliedCount(Collection<Long> accountIds) {
        return selectCount(new LambdaQueryWrapperX<ChannelMailMessageDO>()
                .in(ChannelMailMessageDO::getAccountId, accountIds)
                .eq(ChannelMailMessageDO::getFolder, ChannelMailMessageDO.FOLDER_INBOX)
                .eq(ChannelMailMessageDO::getReplied, false));
    }

    /**
     * 一次分组查询拿到多个邮箱各自的「未回复」数量，代替按账号逐个 COUNT 的 N+1。
     * 邮箱数多、邮件量大时，逐个 COUNT 会让首屏（账号列表）慢到十几秒。
     */
    default java.util.Map<Long, Long> selectUnrepliedCounts(Collection<Long> accountIds) {
        java.util.Map<Long, Long> out = new java.util.LinkedHashMap<>();
        if (accountIds == null || accountIds.isEmpty()) {
            return out;
        }
        for (java.util.Map<String, Object> row : selectMaps(
                new com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<ChannelMailMessageDO>()
                        .select("account_id AS accountId", "COUNT(*) AS cnt")
                        .in("account_id", accountIds)
                        .eq("folder", ChannelMailMessageDO.FOLDER_INBOX)
                        .eq("replied", false)
                        .groupBy("account_id"))) {
            Object id = row.get("accountId");
            Object cnt = row.get("cnt");
            if (id instanceof Number n) {
                out.put(n.longValue(), cnt == null ? 0L : ((Number) cnt).longValue());
            }
        }
        return out;
    }

}
