package cn.iocoder.yudao.module.channel.controller.admin.whatsapp.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 号码注册状态校验结果。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ChannelWaNumberVerifyRespVO {

    /**
     * registered 已注册、unregistered 未注册、unknown 暂时无法验证、
     * unsupported 官方 Cloud API 不支持发送前预检、existing 已有会话
     */
    private String status;

    /** E.164 格式：+ 开头 + 纯数字国际号码 */
    private String normalizedPhone;

    /** 发送号码编号 */
    private Long accountId;

    /** status=existing 时返回已有会话编号，前端直接打开，不再新建 */
    private Long existingConversationId;

    /** 无法验证 / 不支持预检时的原因：SERVICE_DISABLED、ACCOUNT_OFFLINE、PROVIDER_ERROR、CLOUD_NO_PRECHECK */
    private String reason;

}
