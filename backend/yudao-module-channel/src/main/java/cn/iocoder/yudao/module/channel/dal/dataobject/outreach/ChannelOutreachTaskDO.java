package cn.iocoder.yudao.module.channel.dal.dataobject.outreach;

import cn.iocoder.yudao.framework.tenant.core.db.TenantBaseDO;
import com.baomidou.mybatisplus.annotation.KeySequence;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@TableName("channel_outreach_task")
@KeySequence("channel_outreach_task_seq")
@Data
@EqualsAndHashCode(callSuper = true)
@ToString(callSuper = true)
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ChannelOutreachTaskDO extends TenantBaseDO {

    public static final String STATUS_PENDING = "pending";
    public static final String STATUS_DRAFT_READY = "draft_ready";
    public static final String STATUS_SENT = "sent";
    public static final String STATUS_SKIPPED = "skipped";
    public static final String STATUS_CANCELLED = "cancelled";
    public static final String STATUS_FAILED = "failed";

    @TableId
    private Long id;
    private Long planId;
    private Long customerId;
    private Long ownerUserId;
    private Long nodeId;
    private Integer stepNo;
    private String stepName;
    private String purpose;
    private LocalDateTime dueTime;
    private String status;
    private String execMode;
    private String channel;
    private Long conversationId;
    private String draftContent;
    private String sentContent;
    private String attachments;
    private Long executedBy;
    private LocalDateTime executedTime;
    private String sendMode;
    private String failReason;
    private Boolean repliedAfter;
    private LocalDateTime repliedTime;
    private Long convertedOrderId;
    private BigDecimal convertedAmount;

}
