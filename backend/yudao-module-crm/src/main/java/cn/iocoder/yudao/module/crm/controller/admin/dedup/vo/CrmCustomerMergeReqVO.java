package cn.iocoder.yudao.module.crm.controller.admin.dedup.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.util.List;

@Schema(description = "管理后台 - 合并重复客户 Request VO")
@Data
public class CrmCustomerMergeReqVO {

    @Schema(description = "保留的主客户编号", requiredMode = Schema.RequiredMode.REQUIRED)
    @NotNull(message = "主客户编号不能为空")
    private Long masterId;

    @Schema(description = "被合并的重复客户编号列表", requiredMode = Schema.RequiredMode.REQUIRED)
    @NotEmpty(message = "待合并客户列表不能为空")
    private List<Long> duplicateIds;

}
