package cn.iocoder.yudao.module.crm.controller.admin.dedup.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.List;

@Schema(description = "管理后台 - 重复客户分组 Response VO")
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CrmDuplicateGroupRespVO {

    @Schema(description = "重复命中字段（如：客户名称、客户邮箱、联系电话）")
    private List<String> reasons;

    @Schema(description = "系统推荐保留的主客户编号")
    private Long recommendedMasterId;

    @Schema(description = "同组重复客户列表")
    private List<Item> customers;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Item {
        private Long id;
        private String name;
        private String companyName;
        private String email;
        private String whatsapp;
        private String mobile;
        private String telephone;
        private String demandProduct;
        private Integer source;
        private Integer stage;
        private Boolean dealStatus;
        private Long ownerUserId;
        private String ownerUserName;
        private String remark;
        private LocalDateTime createTime;
    }

}
