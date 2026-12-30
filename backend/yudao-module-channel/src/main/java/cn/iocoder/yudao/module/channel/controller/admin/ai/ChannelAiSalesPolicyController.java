package cn.iocoder.yudao.module.channel.controller.admin.ai;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.module.channel.service.ai.ChannelAiSalesPolicyService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;
import static cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils.getLoginUserId;

@Tag(name = "管理后台 - 平台级 AI 出厂话术配置（仅平台超管）")
@RestController
@RequestMapping("/channel/ai/platform-policy")
@Validated
public class ChannelAiSalesPolicyController {

    @Resource
    private ChannelAiSalesPolicyService policyService;

    @GetMapping("/overview")
    @Operation(summary = "获取当前生效策略、草稿区及历史版本列表")
    @PreAuthorize("@ss.hasRole('super_admin') or @ss.hasPermission('system:tenant:query')")
    public CommonResult<Map<String, Object>> overview() {
        return success(policyService.getConsoleOverview());
    }

    @GetMapping("/version-detail")
    @Operation(summary = "查看指定版本的完整基础指令与规则列表")
    @PreAuthorize("@ss.hasRole('super_admin') or @ss.hasPermission('system:tenant:query')")
    public CommonResult<Map<String, Object>> versionDetail(@RequestParam("id") Long id) {
        return success(policyService.getVersionDetail(id));
    }

    @PostMapping("/draft/reset")
    @Operation(summary = "基于当前生效版本（active）或出厂默认（factory）创建/重置工作草稿")
    @PreAuthorize("@ss.hasRole('super_admin') or @ss.hasPermission('system:tenant:update')")
    public CommonResult<Map<String, Object>> resetDraft(@RequestParam(value = "source", defaultValue = "active") String source) {
        return success(policyService.resetDraft(source));
    }

    @PutMapping("/draft/save")
    @Operation(summary = "保存草稿（基础指令与结构化销售话术规则）")
    @PreAuthorize("@ss.hasRole('super_admin') or @ss.hasPermission('system:tenant:update')")
    public CommonResult<Map<String, Object>> saveDraft(@RequestBody ChannelAiSalesPolicyService.DraftSaveReq req) {
        return success(policyService.saveDraft(req));
    }

    @PostMapping("/draft/publish")
    @Operation(summary = "审核并发布草稿为全平台正式生效版本")
    @PreAuthorize("@ss.hasRole('super_admin') or @ss.hasPermission('system:tenant:update')")
    public CommonResult<Map<String, Object>> publishDraft(@RequestBody(required = false) ChannelAiSalesPolicyService.PublishReq req) {
        return success(policyService.publishDraft(getLoginUserId(), req));
    }

    @PostMapping("/rollback")
    @Operation(summary = "一键回滚至指定历史已发布版本")
    @PreAuthorize("@ss.hasRole('super_admin') or @ss.hasPermission('system:tenant:update')")
    public CommonResult<Map<String, Object>> rollback(@RequestBody ChannelAiSalesPolicyService.RollbackReq req) {
        return success(policyService.rollbackToVersion(getLoginUserId(), req));
    }

    @PostMapping("/dry-run")
    @Operation(summary = "模拟客户对话试跑（不外发、不记待办、不入话术库）")
    @PreAuthorize("@ss.hasRole('super_admin') or @ss.hasPermission('system:tenant:query')")
    public CommonResult<Map<String, Object>> dryRun(@RequestBody ChannelAiSalesPolicyService.DryRunReq req) {
        return success(policyService.simulateDryRun(req));
    }

}
