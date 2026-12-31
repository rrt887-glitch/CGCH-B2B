package cn.iocoder.yudao.module.channel.controller.admin.whatsapp.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

@Schema(description = "管理后台 - 校验客户号码是否已注册 WhatsApp Request VO")
@Data
public class ChannelWaNumberVerifyReqVO {

    @Schema(description = "发送号码编号（必须是 WhatsApp 号码）", example = "1")
    private Long accountId;

    @Schema(description = "客户号码，含国家/地区码（支持 +、00 前缀与空格、-、括号）", example = "+8618675095407")
    private String phone;

}
