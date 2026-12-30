package cn.iocoder.yudao.module.channel.dal.dataobject.ai;

import cn.iocoder.yudao.framework.mybatis.core.dataobject.BaseDO;
import cn.iocoder.yudao.framework.tenant.core.aop.TenantIgnore;
import com.baomidou.mybatisplus.annotation.KeySequence;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.*;

import java.time.LocalDateTime;

/**
 * 平台级 AI 出厂话术配置与版本表（跨租户全局共享，由平台 super_admin 统一维护）
 */
@TableName("channel_ai_sales_policy_version")
@KeySequence("channel_ai_sales_policy_version_seq")
@TenantIgnore
@Data
@EqualsAndHashCode(callSuper = true)
@ToString(callSuper = true)
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ChannelAiSalesPolicyVersionDO extends BaseDO {

    public static final String STATUS_DRAFT = "draft";
    public static final String STATUS_PUBLISHED = "published";
    public static final String STATUS_ROLLED_BACK = "rolled_back";

    @TableId
    private Long id;
    /**
     * 递增版本序号（草稿为 0）
     */
    private Integer versionNo;
    /**
     * 对外版本号，如 2.0、2.1
     */
    private String versionTag;
    /**
     * 状态：draft 草稿、published 已发布、rolled_back 已回滚归档
     */
    private String status;
    /**
     * 是否为当前全平台生效版本
     */
    private Boolean isActive;
    /**
     * 固定岗位名称（外贸工厂业务员）
     */
    private String roleName;
    /**
     * 平台默认基础指令与真人化沟通规则（TXT）
     */
    private String baseInstruction;
    /**
     * 结构化销售话术规则列表（JSON R01~R24+）
     */
    private String rulesJson;
    /**
     * 版本变更说明
     */
    private String remark;
    /**
     * 审核发布人用户编号
     */
    private Long publishedBy;
    /**
     * 发布生效时间
     */
    private LocalDateTime publishedTime;

}
