package cn.iocoder.yudao.module.crm.controller.admin.customer.vo.customer;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.util.Map;

@Schema(description = "管理后台 - 客户列表列设置保存 Request VO")
@Data
public class CrmCustomerListPrefSaveReqVO {

    @Schema(description = "列设置：order 字段顺序、hidden 隐藏字段、widths 列宽", example = "{\"order\":[\"buyer\",\"country\"],\"hidden\":[\"research\"],\"widths\":{\"buyer\":235}}")
    private Map<String, Object> config;

}
