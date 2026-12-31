package cn.iocoder.yudao.module.crm.controller.admin.customer.vo.customer;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/**
 * 客户查重提示 Response VO（POST /crm/customer/check-duplicate）
 *
 * 查重口径与保存时完全一致（租户全库，含公海与其他同事负责的客户）；但预检只做提示，
 * 对当前登录人无权限查看的客户（其他同事负责）必须脱敏：只返回 masked=true 与占位名称，
 * 不返回 id / 公司 / 联系方式 / 负责人等敏感字段。
 */
@Schema(description = "管理后台 - CRM 客户查重提示 Response VO")
@Data
public class CrmCustomerDuplicateCheckRespVO {

    @Schema(description = "客户编号（脱敏命中时为空）", example = "1024")
    private Long id;

    @Schema(description = "客户名称（脱敏命中时为占位文案）", example = "John Smith")
    private String name;

    @Schema(description = "公司名称（脱敏命中时为空）", example = "Acme Trading LLC")
    private String companyName;

    @Schema(description = "邮箱（脱敏命中时为空）", example = "john@acme.example")
    private String email;

    @Schema(description = "WhatsApp（脱敏命中时为空）", example = "+14155550100")
    private String whatsapp;

    @Schema(description = "手机（脱敏命中时为空）", example = "+14155550100")
    private String mobile;

    @Schema(description = "电话（脱敏命中时为空）", example = "+14155550100")
    private String telephone;

    @Schema(description = "负责人编号（脱敏命中时为空；公海客户为空）", example = "1024")
    private Long ownerUserId;

    @Schema(description = "负责人昵称（脱敏命中时为空）", example = "张三")
    private String ownerUserName;

    @Schema(description = "是否脱敏：true 表示命中客户由其他同事负责且当前登录人无权查看，敏感字段已清空", example = "false")
    private Boolean masked;

}
