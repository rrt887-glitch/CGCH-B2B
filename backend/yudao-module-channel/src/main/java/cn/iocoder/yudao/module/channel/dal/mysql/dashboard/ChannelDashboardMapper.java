package cn.iocoder.yudao.module.channel.dal.mysql.dashboard;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * 数据看板的聚合查询。多租户插件会自动给每张表加上 tenant_id 条件；逻辑删除需手动过滤。
 * accountIds / userIds 为 null 表示不限（可看全部数据）；非 null 时只统计这些账号 / 业务员。
 */
@Mapper
public interface ChannelDashboardMapper {

    String ACCOUNTS = "<if test='accountIds != null'> AND account_id IN "
            + "<foreach collection='accountIds' item='x' open='(' separator=',' close=')'>#{x}</foreach></if>";

    @Select("<script>SELECT DATE_FORMAT(sent_time, '%Y-%m-%d') AS d, account_id AS a, "
            + "SUM(direction = 1) AS inbound, SUM(direction = 1 AND replied = 1) AS replied, "
            + "SUM(direction = 2) AS outbound, SUM(direction = 2 AND ai_generated = 1) AS ai "
            + "FROM channel_mail_message WHERE deleted = 0 AND folder &lt;&gt; 'DRAFT' "
            + "AND sent_time &gt;= #{start} AND sent_time &lt; #{end}" + ACCOUNTS + " GROUP BY d, a</script>")
    List<Map<String, Object>> mailStats(@Param("start") LocalDateTime start, @Param("end") LocalDateTime end,
                                        @Param("accountIds") Collection<Long> accountIds);

    @Select("<script>SELECT DATE_FORMAT(message_time, '%Y-%m-%d') AS d, account_id AS a, "
            + "SUM(direction = 1) AS inbound, SUM(direction = 2) AS outbound, SUM(direction = 2 AND ai_generated = 1) AS ai "
            + "FROM channel_wa_message WHERE deleted = 0 AND message_time &gt;= #{start} AND message_time &lt; #{end}"
            + ACCOUNTS + " GROUP BY d, a</script>")
    List<Map<String, Object>> waStats(@Param("start") LocalDateTime start, @Param("end") LocalDateTime end,
                                      @Param("accountIds") Collection<Long> accountIds);

    /** 每个有来信的会话：首条来信时间、最后一条回复时间、归属账号，用于计算询盘数和回复率（不含 WhatsApp 群聊） */
    @Select("<script>SELECT conversation_id AS c, MAX(account_id) AS a, MIN(CASE WHEN direction = 1 THEN message_time END) AS first_in, "
            + "MAX(CASE WHEN direction = 2 THEN message_time END) AS last_out "
            + "FROM channel_wa_message WHERE deleted = 0 AND message_time &gt;= #{start} AND message_time &lt; #{end}"
            + " AND conversation_id NOT IN (SELECT g.id FROM channel_wa_conversation g WHERE g.wa_id LIKE '%@g.us')"
            + ACCOUNTS + " GROUP BY conversation_id HAVING first_in IS NOT NULL</script>")
    List<Map<String, Object>> waConversations(@Param("start") LocalDateTime start, @Param("end") LocalDateTime end,
                                              @Param("accountIds") Collection<Long> accountIds);

    /** 即时消息正文（用于挖需求占比与报价率识别，排除群聊） */
    @Select("<script>SELECT m.conversation_id AS c, m.account_id AS a, m.direction AS d, "
            + "LEFT(IFNULL(m.text_body, ''), 400) AS txt, m.file_name AS fn, m.message_time AS t, "
            + "conv.customer_id AS cid, conv.profile_name AS pname, conv.wa_id AS wid, IFNULL(conv.platform, 'whatsapp') AS p "
            + "FROM channel_wa_message m "
            + "JOIN channel_wa_conversation conv ON conv.id = m.conversation_id AND conv.deleted = 0 "
            + "WHERE m.deleted = 0 AND (conv.wa_id IS NULL OR conv.wa_id NOT LIKE '%@g.us') "
            + "AND m.message_time &gt;= #{start} AND m.message_time &lt; #{end}"
            + "<if test='accountIds != null'> AND m.account_id IN "
            + "<foreach collection='accountIds' item='x' open='(' separator=',' close=')'>#{x}</foreach></if> "
            + "ORDER BY m.message_time ASC LIMIT 8000</script>")
    List<Map<String, Object>> waSignalMessages(@Param("start") LocalDateTime start, @Param("end") LocalDateTime end,
                                               @Param("accountIds") Collection<Long> accountIds);

    /** 邮件摘要（用于挖需求占比、报价率与回复明细识别） */
    @Select("<script>SELECT id AS id, account_id AS a, direction AS d, (replied = 1) AS rep, "
            + "IFNULL(thread_key, CONCAT('m-', id)) AS tk, "
            + "LEFT(IFNULL(subject, ''), 200) AS subj, LEFT(IFNULL(snippet, ''), 300) AS snip, "
            + "sent_time AS t, customer_id AS cid, from_name AS fname, from_address AS faddr, "
            + "LEFT(IFNULL(to_addresses, ''), 200) AS taddr, has_attachments AS hatt "
            + "FROM channel_mail_message WHERE deleted = 0 AND folder &lt;&gt; 'DRAFT' "
            + "AND sent_time &gt;= #{start} AND sent_time &lt; #{end}" + ACCOUNTS
            + " ORDER BY sent_time ASC LIMIT 8000</script>")
    List<Map<String, Object>> mailSignalMessages(@Param("start") LocalDateTime start, @Param("end") LocalDateTime end,
                                                 @Param("accountIds") Collection<Long> accountIds);

    /** 不限范围时直接按草稿表统计 */
    @Select("SELECT status AS s, reason AS r, COUNT(*) AS n FROM channel_ai_draft "
            + "WHERE deleted = 0 AND create_time >= #{start} AND create_time < #{end} GROUP BY status, reason")
    List<Map<String, Object>> drafts(@Param("start") LocalDateTime start, @Param("end") LocalDateTime end);

    /** 限定账号时：邮件草稿经邮件找到账号 */
    @Select("<script>SELECT d.status AS s, d.reason AS r, COUNT(*) AS n FROM channel_ai_draft d "
            + "JOIN channel_mail_message m ON m.id = d.ref_id AND m.deleted = 0 "
            + "WHERE d.deleted = 0 AND d.channel = 'mail' AND d.create_time &gt;= #{start} AND d.create_time &lt; #{end} "
            + "AND m.account_id IN <foreach collection='accountIds' item='x' open='(' separator=',' close=')'>#{x}</foreach> "
            + "GROUP BY d.status, d.reason</script>")
    List<Map<String, Object>> mailDrafts(@Param("start") LocalDateTime start, @Param("end") LocalDateTime end,
                                         @Param("accountIds") Collection<Long> accountIds);

    /** 限定账号时：WhatsApp 草稿经会话找到账号 */
    @Select("<script>SELECT d.status AS s, d.reason AS r, COUNT(*) AS n FROM channel_ai_draft d "
            + "JOIN channel_wa_conversation c ON c.id = d.ref_id AND c.deleted = 0 "
            + "WHERE d.deleted = 0 AND d.channel = 'whatsapp' AND d.create_time &gt;= #{start} AND d.create_time &lt; #{end} "
            + "AND c.account_id IN <foreach collection='accountIds' item='x' open='(' separator=',' close=')'>#{x}</foreach> "
            + "GROUP BY d.status, d.reason</script>")
    List<Map<String, Object>> waDrafts(@Param("start") LocalDateTime start, @Param("end") LocalDateTime end,
                                       @Param("accountIds") Collection<Long> accountIds);

    @Select("<script>SELECT source AS s, COUNT(*) AS n, SUM(transform_status = 1) AS converted FROM crm_clue "
            + "WHERE deleted = 0 AND create_time &gt;= #{start} AND create_time &lt; #{end}"
            + "<if test='userIds != null'> AND owner_user_id IN "
            + "<foreach collection='userIds' item='x' open='(' separator=',' close=')'>#{x}</foreach></if> GROUP BY source</script>")
    List<Map<String, Object>> clues(@Param("start") LocalDateTime start, @Param("end") LocalDateTime end,
                                    @Param("userIds") Collection<Long> userIds);

    @Select("<script>SELECT COUNT(*) FROM crm_customer WHERE deleted = 0 AND create_time &gt;= #{start} AND create_time &lt; #{end}"
            + "<if test='userIds != null'> AND owner_user_id IN "
            + "<foreach collection='userIds' item='x' open='(' separator=',' close=')'>#{x}</foreach></if></script>")
    Long customers(@Param("start") LocalDateTime start, @Param("end") LocalDateTime end,
                   @Param("userIds") Collection<Long> userIds);

    String OWNER_IN = "<if test='userIds != null'> AND owner_user_id IN "
            + "<foreach collection='userIds' item='x' open='(' separator=',' close=')'>#{x}</foreach></if>";
    String RANGE = " AND create_time &gt;= #{start} AND create_time &lt; #{end}";

    // ========== 经营分析 ==========

    /** 按负责人：新增线索数 */
    @Select("<script>SELECT owner_user_id AS u, COUNT(*) AS n FROM crm_clue WHERE deleted = 0" + RANGE + OWNER_IN
            + " GROUP BY owner_user_id</script>")
    List<Map<String, Object>> cluesByOwner(@Param("start") LocalDateTime start, @Param("end") LocalDateTime end,
                                           @Param("userIds") Collection<Long> userIds);

    /** 按负责人：新增客户数 */
    @Select("<script>SELECT owner_user_id AS u, COUNT(*) AS n FROM crm_customer WHERE deleted = 0" + RANGE + OWNER_IN
            + " GROUP BY owner_user_id</script>")
    List<Map<String, Object>> customersByOwner(@Param("start") LocalDateTime start, @Param("end") LocalDateTime end,
                                               @Param("userIds") Collection<Long> userIds);

    /** 按负责人：订单数和金额（按下单日期） */
    @Select("<script>SELECT owner_user_id AS u, COUNT(*) AS n, IFNULL(SUM(total_price), 0) AS amount FROM crm_contract "
            + "WHERE deleted = 0 AND order_date &gt;= #{start} AND order_date &lt; #{end}" + OWNER_IN
            + " GROUP BY owner_user_id</script>")
    List<Map<String, Object>> ordersByOwner(@Param("start") LocalDateTime start, @Param("end") LocalDateTime end,
                                            @Param("userIds") Collection<Long> userIds);

    /** 按记录人：写跟进的次数（creator 存的是用户编号） */
    @Select("<script>SELECT creator AS u, COUNT(*) AS n FROM crm_follow_up_record WHERE deleted = 0" + RANGE
            + "<if test='userIds != null'> AND creator IN "
            + "<foreach collection='userIds' item='x' open='(' separator=',' close=')'>#{x}</foreach></if>"
            + " GROUP BY creator</script>")
    List<Map<String, Object>> followUpsByCreator(@Param("start") LocalDateTime start, @Param("end") LocalDateTime end,
                                                 @Param("userIds") Collection<Long> userIds);

    /** 按平台：有客户来信的会话数（WhatsApp、Facebook、Instagram、官网客服等） */
    @Select("<script>SELECT IFNULL(c.platform, 'whatsapp') AS p, COUNT(DISTINCT m.conversation_id) AS n "
            + "FROM channel_wa_message m JOIN channel_wa_conversation c ON c.id = m.conversation_id AND c.deleted = 0 "
            + "WHERE m.deleted = 0 AND m.direction = 1 AND m.message_time &gt;= #{start} AND m.message_time &lt; #{end}"
            + "<if test='accountIds != null'> AND m.account_id IN "
            + "<foreach collection='accountIds' item='x' open='(' separator=',' close=')'>#{x}</foreach></if>"
            + " GROUP BY IFNULL(c.platform, 'whatsapp')</script>")
    List<Map<String, Object>> platformInquiries(@Param("start") LocalDateTime start, @Param("end") LocalDateTime end,
                                                @Param("accountIds") Collection<Long> accountIds);

    /** 按国家：新增线索 */
    @Select("<script>SELECT IFNULL(country_code, '') AS c, COUNT(*) AS n FROM crm_clue WHERE deleted = 0" + RANGE + OWNER_IN
            + " GROUP BY IFNULL(country_code, '')</script>")
    List<Map<String, Object>> cluesByCountry(@Param("start") LocalDateTime start, @Param("end") LocalDateTime end,
                                             @Param("userIds") Collection<Long> userIds);

    /** 按国家：新增客户、其中已成交的 */
    @Select("<script>SELECT IFNULL(country_code, '') AS c, COUNT(*) AS n, SUM(deal_status = 1) AS deal FROM crm_customer "
            + "WHERE deleted = 0" + RANGE + OWNER_IN + " GROUP BY IFNULL(country_code, '')</script>")
    List<Map<String, Object>> customersByCountry(@Param("start") LocalDateTime start, @Param("end") LocalDateTime end,
                                                 @Param("userIds") Collection<Long> userIds);

}
