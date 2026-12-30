package cn.iocoder.yudao.module.channel.controller.admin.ai;

import cn.iocoder.yudao.framework.common.exception.enums.GlobalErrorCodeConstants;
import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.security.core.LoginUser;
import cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils;
import cn.iocoder.yudao.module.channel.service.ai.ChannelAiSalesPolicyService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.Objects;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception0;
import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;
import static cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils.getLoginUserId;

@Tag(name = "管理后台 - 平台级 AI 出厂话术配置（仅平台超管）")
@RestController
@RequestMapping("/channel/ai/platform-policy")
@Validated
public class ChannelAiSalesPolicyController {

    @Resource
    private ChannelAiSalesPolicyService policyService;

    /** 纵深防御：仅允许归属平台主租户（tenantId=1）的运营账号访问；且在「进入客户后台」查看状态下禁止修改或发布全平台策略 */
    private static void assertPlatformScope(boolean writeOperation) {
        LoginUser user = SecurityFrameworkUtils.getLoginUser();
        if (user == null || !Objects.equals(user.getTenantId(), 1L)) {
            throw exception0(GlobalErrorCodeConstants.FORBIDDEN.getCode(), "仅平台超级管理员可访问 AI 出厂话术配置");
        }
        if (writeOperation && user.getVisitTenantId() != null && !Objects.equals(user.getVisitTenantId(), 1L)) {
            throw exception0(GlobalErrorCodeConstants.FORBIDDEN.getCode(),
                    "当前正处于「进入客户后台」状态，请先退出客户后台再修改或发布全平台出厂话术");
        }
    }

    @GetMapping("/overview")
    @Operation(summary = "获取当前生效策略、草稿区及历史版本列表")
    @PreAuthorize("@ss.hasRole('super_admin') or @ss.hasPermission('system:tenant:query')")
    public CommonResult<Map<String, Object>> overview() {
        assertPlatformScope(false);
        return success(policyService.getConsoleOverview());
    }

    @GetMapping("/version-detail")
    @Operation(summary = "查看指定版本的完整基础指令与规则列表")
    @PreAuthorize("@ss.hasRole('super_admin') or @ss.hasPermission('system:tenant:query')")
    public CommonResult<Map<String, Object>> versionDetail(@RequestParam("id") Long id) {
        assertPlatformScope(false);
        return success(policyService.getVersionDetail(id));
    }

    @PostMapping("/draft/reset")
    @Operation(summary = "基于当前生效版本（active）或出厂默认（factory）创建/重置工作草稿")
    @PreAuthorize("@ss.hasRole('super_admin') or @ss.hasPermission('system:tenant:update')")
    public CommonResult<Map<String, Object>> resetDraft(@RequestParam(value = "source", defaultValue = "active") String source) {
        assertPlatformScope(true);
        return success(policyService.resetDraft(source));
    }

    @PutMapping("/draft/save")
    @Operation(summary = "保存草稿（基础指令与结构化销售话术规则）")
    @PreAuthorize("@ss.hasRole('super_admin') or @ss.hasPermission('system:tenant:update')")
    public CommonResult<Map<String, Object>> saveDraft(@RequestBody ChannelAiSalesPolicyService.DraftSaveReq req) {
        assertPlatformScope(true);
        return success(policyService.saveDraft(req));
    }

    @PostMapping("/draft/publish")
    @Operation(summary = "审核并发布草稿为全平台正式生效版本")
    @PreAuthorize("@ss.hasRole('super_admin') or @ss.hasPermission('system:tenant:update')")
    public CommonResult<Map<String, Object>> publishDraft(@RequestBody(required = false) ChannelAiSalesPolicyService.PublishReq req) {
        assertPlatformScope(true);
        return success(policyService.publishDraft(getLoginUserId(), req));
    }

    @PostMapping("/rollback")
    @Operation(summary = "一键回滚至指定历史已发布版本")
    @PreAuthorize("@ss.hasRole('super_admin') or @ss.hasPermission('system:tenant:update')")
    public CommonResult<Map<String, Object>> rollback(@RequestBody ChannelAiSalesPolicyService.RollbackReq req) {
        assertPlatformScope(true);
        return success(policyService.rollbackToVersion(getLoginUserId(), req));
    }

    @PostMapping("/dry-run")
    @Operation(summary = "模拟客户对话试跑（不外发、不记待办、不入话术库）")
    @PreAuthorize("@ss.hasRole('super_admin') or @ss.hasPermission('system:tenant:query')")
    public CommonResult<Map<String, Object>> dryRun(@RequestBody ChannelAiSalesPolicyService.DryRunReq req) {
        assertPlatformScope(false);
        return success(policyService.simulateDryRun(req));
    }

}
