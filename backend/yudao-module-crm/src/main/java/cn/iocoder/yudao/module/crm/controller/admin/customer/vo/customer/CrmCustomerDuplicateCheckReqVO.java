package cn.iocoder.yudao.module.crm.controller.admin.customer.vo.customer;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 客户工作台 - 查重提示 Request VO（POST /crm/customer/check-duplicate）
 * 查重只做提示，不阻断保存。
 */
@Schema(description = "管理后台 - CRM 客户查重提示 Request VO")
@Data
public class CrmCustomerDuplicateCheckReqVO {

    @Schema(description = "客户名称（精确匹配）", example = "John Smith")
    @Size(max = 255, message = "客户名称不能超过 255 个字符")
    private String name;

    @Schema(description = "公司名称（精确匹配）", example = "Acme Trading LLC")
    @Size(max = 255, message = "公司名称不能超过 255 个字符")
    private String companyName;

    @Schema(description = "邮箱（忽略大小写精确匹配）", example = "john@acme.example")
    @Size(max = 255, message = "邮箱不能超过 255 个字符")
    private String email;

    @Schema(description = "WhatsApp（去非数字后与 wa_digits / mobile_digits / 电话数字匹配）", example = "+14155550100")
    @Size(max = 255, message = "WhatsApp 不能超过 255 个字符")
    private String whatsapp;

    @Schema(description = "排除的客户编号（编辑当前客户时排除自己）", example = "1024")
    private Long excludeId;

}
