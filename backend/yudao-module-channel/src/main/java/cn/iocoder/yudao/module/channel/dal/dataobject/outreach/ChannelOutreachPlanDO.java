package cn.iocoder.yudao.module.channel.dal.dataobject.outreach;

import cn.iocoder.yudao.framework.tenant.core.db.TenantBaseDO;
import com.baomidou.mybatisplus.annotation.KeySequence;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.*;

import java.time.LocalDateTime;

@TableName("channel_outreach_plan")
@KeySequence("channel_outreach_plan_seq")
@Data
@EqualsAndHashCode(callSuper = true)
@ToString(callSuper = true)
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ChannelOutreachPlanDO extends TenantBaseDO {

    public static final String STATUS_ACTIVE = "active";
    public static final String STATUS_REPLIED = "replied";
    public static final String STATUS_PAUSED = "paused";
    public static final String STATUS_DO_NOT_CONTACT = "do_not_contact";
    public static final String STATUS_STOPPED_STAGE = "stopped_stage";
    public static final String STATUS_COMPLETED_DORMANT = "completed_dormant";

    @TableId
    private Long id;
    private Long customerId;
    private Long ownerUserId;
    private String strategyCode;
    private LocalDateTime anchorTime;
    private String status;
    private Integer totalSteps;
    private Integer completedSteps;
    private Integer currentStep;
    private LocalDateTime nextDueTime;
    private LocalDateTime lastTouchTime;
    private LocalDateTime lastInboundTime;
    private LocalDateTime repliedTime;
    private Integer repliedStep;
    private Boolean dormant;
    private String stopReason;
    private String channel;
    private Long conversationId;

}
