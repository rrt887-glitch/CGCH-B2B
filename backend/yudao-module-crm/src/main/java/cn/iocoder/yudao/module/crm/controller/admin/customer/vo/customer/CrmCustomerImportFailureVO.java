package cn.iocoder.yudao.module.crm.controller.admin.customer.vo.customer;

import cn.idev.excel.annotation.ExcelProperty;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 客户导入失败明细（同时用于接口返回与「失败明细 Excel」导出）。
 *
 * 需求：失败明细保留原始数据并增加失败原因；可定位到原始 Excel 行号。
 */
@Schema(description = "管理后台 - 客户导入失败明细 VO")
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CrmCustomerImportFailureVO {

    @Schema(description = "原始 Excel 行号（第 N 行，含表头行）")
    @ExcelProperty("Excel 行号")
    private Integer rowNo;

    @Schema(description = "客户名称")
    @ExcelProperty("客户名称")
    private String name;

    @Schema(description = "公司名称")
    @ExcelProperty("公司名称")
    private String companyName;

    @Schema(description = "手机")
    @ExcelProperty("手机")
    private String mobile;

    @Schema(description = "电话")
    @ExcelProperty("电话")
    private String telephone;

    @Schema(description = "WhatsApp")
    @ExcelProperty("WhatsApp")
    private String whatsapp;

    @Schema(description = "邮箱")
    @ExcelProperty("邮箱")
    private String email;

    @Schema(description = "导入状态：导入失败")
    @ExcelProperty("导入状态")
    private String status;

    @Schema(description = "失败原因：如 客户邮箱已存在 / 联系电话、邮箱均已存在 / 与本次导入文件第5行邮箱重复")
    @ExcelProperty("失败原因")
    private String reason;

    @Schema(description = "重复时命中的已有客户负责人（仅在有查看权限时返回）")
    @ExcelProperty("已有客户负责人")
    private String existingOwnerName;

    @Schema(description = "重复时命中的已有客户编号（仅在有查看权限时返回，用于跳转客户详情）")
    private Long existingCustomerId;

    @Schema(description = "重复时命中的已有客户名称（仅在有查看权限时返回）")
    private String existingCustomerName;

    @Schema(description = "是否为重复客户（false 表示格式/负责人等错误）")
    private Boolean duplicate;

}
