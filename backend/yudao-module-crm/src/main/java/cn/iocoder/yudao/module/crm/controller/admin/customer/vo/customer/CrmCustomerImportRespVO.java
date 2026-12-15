package cn.iocoder.yudao.module.crm.controller.admin.customer.vo.customer;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Builder;
import lombok.Data;

import java.util.List;
import java.util.Map;

@Schema(description = "管理后台 - 客户导入 Response VO")
@Data
@Builder
public class CrmCustomerImportRespVO {

    @Schema(description = "创建成功的客户名数组", requiredMode = Schema.RequiredMode.REQUIRED)
    private List<String> createCustomerNames;

    @Schema(description = "更新成功的客户名数组（重复客户现在禁止导入，保留字段兼容）", requiredMode = Schema.RequiredMode.REQUIRED)
    private List<String> updateCustomerNames;

    @Schema(description = "导入失败的客户集合，key 为客户名（重名时带行号），value 为失败原因", requiredMode = Schema.RequiredMode.REQUIRED)
    private Map<String, String> failureCustomerNames;

    @Schema(description = "导入失败明细（按原始 Excel 行号顺序，含重复/格式错误原因）")
    private List<CrmCustomerImportFailureVO> failures;

    @Schema(description = "本次上传的数据行数（不含表头与空行）")
    private Integer totalCount;

    @Schema(description = "成功导入条数")
    private Integer successCount;

    @Schema(description = "重复客户条数（禁止导入）")
    private Integer duplicateCount;

    @Schema(description = "格式/负责人等其它错误条数")
    private Integer formatErrorCount;

}
