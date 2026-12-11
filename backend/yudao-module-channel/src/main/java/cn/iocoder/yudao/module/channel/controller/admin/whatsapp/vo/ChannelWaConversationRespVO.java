package cn.iocoder.yudao.module.channel.controller.admin.whatsapp.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.time.LocalDateTime;

@Schema(description = "管理后台 - WhatsApp 会话 Response VO")
@Data
public class ChannelWaConversationRespVO {

    private Long id;
    @Schema(description = "平台：whatsapp、messenger、instagram")
    private String platform;

    private Long accountId;
    private String waId;
    private String profileName;
    @Schema(description = "会话状态：open 进行中、pending 待处理、resolved 已解决")
    private String status;
    @Schema(description = "优先级：0 无、1 低、2 中、3 高、4 紧急")
    private Integer priority;
    @Schema(description = "客户头像地址")
    private String avatarUrl;
    private Long customerId;
    private String customerName;
    private Long clueId;
    private String clueName;
    private LocalDateTime lastMessageTime;
    private LocalDateTime lastInboundTime;
    private String lastMessagePreview;
    private Integer unreadCount;
    private Boolean archived;
    private Boolean starred;
    @Schema(description = "负责人：转交后的处理人；为空表示号码所属业务员")
    private Long ownerUserId;
    @Schema(description = "备注名")
    private String remarkName;
    @Schema(description = "是否 WhatsApp 群聊")
    private Boolean group;
    @Schema(description = "WhatsApp 会话是否允许 AI 自动接待（群聊默认关闭，私聊默认允许）")
    private Boolean aiEnabled;
    @Schema(description = "是否已公开给团队（本公司全部成员可见）")
    private Boolean teamPublic;
    @Schema(description = "当前账号能否处理（回复、改状态、转交）；为 false 表示只是查看同事公开给团队的会话")
    private Boolean canHandle;
    @Schema(description = "当前处理人（转交后的负责人，否则为号码所属业务员）")
    private Long handlerUserId;
    @Schema(description = "当前处理人姓名")
    private String handlerName;
    @Schema(description = "客户等级（crm_customer_level 字典值）")
    private Integer customerLevel;

    @Schema(description = "WhatsApp 号码是否已在发送策略黑名单（拉黑后 AI 不自动回复、外发被拦截）")
    private Boolean suppressed;

    @Schema(description = "客户所在国家/地区 ISO 3166-1 二字码，例如 US、GB、DE")
    private String countryCode;

    @Schema(description = "24 小时客服窗口是否开启；关闭时只能发模板消息")
    private Boolean windowOpen;

    @Schema(description = "窗口关闭时间")
    private LocalDateTime windowExpireTime;

}
