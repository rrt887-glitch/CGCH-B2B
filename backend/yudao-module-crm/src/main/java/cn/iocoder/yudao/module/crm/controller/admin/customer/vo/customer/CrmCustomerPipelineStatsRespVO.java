package cn.iocoder.yudao.module.crm.controller.admin.customer.vo.customer;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 客户工作台 - 管道统计 Response VO（GET /crm/customer/pipeline-stats）
 */
@Schema(description = "管理后台 - CRM 客户管道统计 Response VO")
@Data
public class CrmCustomerPipelineStatsRespVO {

    @Schema(description = "当前范围统计：仅权限 + sceneType（非公海），忽略 keyword 与所有筛选")
    private Stats scope = new Stats();

    @Schema(description = "筛选后统计：scope + keyword + 所有筛选（忽略 stage 与 archived，始终同时统计活跃与暂缓）")
    private Stats filtered = new Stats();

    @Schema(description = "筛选项候选")
    private Facets facets = new Facets();

    @Schema(description = "当前登录用户可用的范围按钮")
    private ScopeOptions scopeOptions = new ScopeOptions();

    @Data
    public static class Stats {

        @Schema(description = "总数 = activeTotal + archivedTotal")
        private long total;

        @Schema(description = "未暂缓客户数")
        private long activeTotal;

        @Schema(description = "已暂缓客户数")
        private long archivedTotal;

        @Schema(description = "未暂缓客户的各阶段计数，key 为阶段数字字符串")
        private Map<String, Long> stages = new LinkedHashMap<>();

        @Schema(description = "未暂缓客户中的快捷筛选计数")
        private Chips chips = new Chips();

        @Schema(description = "未暂缓且 deal_amount 非空的金额，按阶段、按币种分组求和，最多 2 位小数")
        private Map<String, Map<String, BigDecimal>> amountsByStage = new LinkedHashMap<>();

        @Schema(description = "未暂缓且 deal_amount 非空的金额，按币种求和，最多 2 位小数")
        private Map<String, BigDecimal> amountsTotal = new LinkedHashMap<>();
    }

    @Data
    public static class Chips {

        @Schema(description = "未暂缓且星标的客户数")
        private long starred;

        @Schema(description = "未暂缓且今日需跟进/已逾期的客户数")
        private long due;
    }

    @Data
    public static class Facets {

        @Schema(description = "scope 内非空 form_source 去重（最多 80 个，按字符串升序稳定排序）")
        private List<String> formSources = new ArrayList<>();
    }

    @Data
    public static class ScopeOptions {

        @Schema(description = "当前登录用户能否查看全公司范围")
        private boolean all;

        @Schema(description = "当前登录用户能否查看下属团队范围")
        private boolean sub;

        @Schema(description = "当前登录用户的下属用户编号（用于「下属团队」范围内的负责人筛选联动；无下属为空）")
        private List<Long> subordinateUserIds = new ArrayList<>();
    }

}
