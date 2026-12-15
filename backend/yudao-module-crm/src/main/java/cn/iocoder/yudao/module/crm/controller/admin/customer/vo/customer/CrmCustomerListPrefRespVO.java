package cn.iocoder.yudao.module.crm.controller.admin.customer.vo.customer;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Map;

@Schema(description = "管理后台 - 客户列表列设置 Response VO")
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CrmCustomerListPrefRespVO {

    @Schema(description = "列设置：order 字段顺序、hidden 隐藏字段、widths 列宽；没有保存过时为空对象")
    private Map<String, Object> config;

}
