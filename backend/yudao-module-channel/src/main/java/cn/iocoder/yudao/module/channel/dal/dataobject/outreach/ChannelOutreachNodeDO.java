package cn.iocoder.yudao.module.channel.dal.dataobject.outreach;

import cn.iocoder.yudao.framework.tenant.core.db.TenantBaseDO;
import com.baomidou.mybatisplus.annotation.KeySequence;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.*;

@TableName("channel_outreach_node")
@KeySequence("channel_outreach_node_seq")
@Data
@EqualsAndHashCode(callSuper = true)
@ToString(callSuper = true)
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ChannelOutreachNodeDO extends TenantBaseDO {

    public static final String STRATEGY_NEW_INQUIRY_NO_REPLY = "new_inquiry_no_reply";
    public static final String EXEC_MANUAL = "manual";
    public static final String EXEC_AI_ASSIST = "ai_assist";
    public static final String EXEC_AUTO = "auto";

    @TableId
    private Long id;
    private String strategyCode;
    private Integer stepNo;
    private String name;
    private Integer offsetHours;
    private String purpose;
    private String templateContent;
    /** 多语言话术 JSON：{ "en": "...", "es": "..." } */
    private String langTemplates;
    /** 备选话术 JSON 数组 */
    private String altTemplates;
    /** 推荐素材/附件 JSON 数组 */
    private String attachments;
    private String assetHint;
    private String productScope;
    private String customerType;
    private String channelScope;
    private String execMode;
    private Boolean enabled;
    private Integer sort;

}
