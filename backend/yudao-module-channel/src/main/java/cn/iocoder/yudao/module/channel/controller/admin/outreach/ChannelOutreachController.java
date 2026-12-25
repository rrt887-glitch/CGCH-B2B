package cn.iocoder.yudao.module.channel.controller.admin.outreach;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.module.channel.dal.dataobject.outreach.ChannelOutreachNodeDO;
import cn.iocoder.yudao.module.channel.service.outreach.ChannelOutreachService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;
import static cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils.getLoginUserId;

@Tag(name = "管理后台 - CRM 智能跟进与 7 轮客户触达")
@RestController
@RequestMapping("/channel/outreach")
@Validated
public class ChannelOutreachController {

    @Resource
    private ChannelOutreachService outreachService;

    @GetMapping("/nodes")
    @Operation(summary = "查询智能触达 7 轮节点配置")
    @PreAuthorize("@ss.hasAnyPermissions('channel:quick-reply:manage', 'crm:customer:query', 'channel:wa-message:query')")
    public CommonResult<List<ChannelOutreachNodeDO>> listNodes(
            @RequestParam(value = "strategyCode", defaultValue = "new_inquiry_no_reply") String strategyCode) {
        return success(outreachService.listNodes(strategyCode));
    }

    @PostMapping("/node/save")
    @Operation(summary = "新增或编辑触达节点（不改写历史发送记录）")
    @PreAuthorize("@ss.hasAnyPermissions('channel:quick-reply:manage', 'channel:ai:config')")
    public CommonResult<Long> saveNode(@RequestBody ChannelOutreachNodeDO req) {
        return success(outreachService.saveNode(req));
    }

    @PutMapping("/node/toggle")
    @Operation(summary = "启用或停用触达节点")
    @PreAuthorize("@ss.hasAnyPermissions('channel:quick-reply:manage', 'channel:ai:config')")
    public CommonResult<Boolean> toggleNode(@RequestParam("id") Long id, @RequestParam("enabled") Boolean enabled) {
        outreachService.toggleNode(id, Boolean.TRUE.equals(enabled));
        return success(true);
    }

    @DeleteMapping("/node/delete")
    @Operation(summary = "删除触达节点")
    @PreAuthorize("@ss.hasAnyPermissions('channel:quick-reply:manage', 'channel:ai:config')")
    public CommonResult<Boolean> deleteNode(@RequestParam("id") Long id) {
        outreachService.deleteNode(id);
        return success(true);
    }

    @PostMapping("/plan/bootstrap")
    @Operation(summary = "为存量新询盘老客户一键初始化 7 轮触达计划（跳过已过期节点，不集中补发）")
    @PreAuthorize("@ss.hasAnyPermissions('crm:customer:query', 'channel:wa-message:query')")
    public CommonResult<Map<String, Integer>> bootstrap() {
        return success(outreachService.bootstrapExistingCustomers(getLoginUserId()));
    }

    @PostMapping("/plan/ensure")
    @Operation(summary = "为单个客户手动补建 7 轮触达计划（客户抽屉「暂无计划」时用）")
    @PreAuthorize("@ss.hasAnyPermissions('crm:customer:query', 'channel:wa-message:query')")
    public CommonResult<Map<String, Object>> ensure(@RequestParam("customerId") Long customerId) {
        return success(outreachService.ensurePlanForCustomer(getLoginUserId(), customerId));
    }

    @GetMapping("/plan/by-customers")
    @Operation(summary = "批量查询客户触达进度与有效提醒（供客户列表展示）")
    @PreAuthorize("@ss.hasAnyPermissions('crm:customer:query', 'channel:wa-message:query')")
    public CommonResult<Map<Long, Map<String, Object>>> byCustomers(@RequestParam("customerIds") List<Long> customerIds) {
        return success(outreachService.batchProgressByCustomers(getLoginUserId(), customerIds));
    }

    @GetMapping("/plan/detail")
    @Operation(summary = "查询单个客户完整触达进度与 7 轮发送记录（供会话右侧与全景档案展示）")
    @PreAuthorize("@ss.hasAnyPermissions('crm:customer:query', 'channel:wa-message:query')")
    public CommonResult<Map<String, Object>> detail(@RequestParam("customerId") Long customerId) {
        return success(outreachService.getCustomerOutreachDetail(getLoginUserId(), customerId));
    }

    @PostMapping("/plan/pause")
    @Operation(summary = "暂停客户触达计划")
    @PreAuthorize("@ss.hasAnyPermissions('crm:customer:update', 'channel:wa-message:send')")
    public CommonResult<Boolean> pause(@RequestParam("customerId") Long customerId,
                                       @RequestParam(value = "reason", required = false) String reason) {
        outreachService.pausePlan(getLoginUserId(), customerId, reason);
        return success(true);
    }

    @PostMapping("/plan/resume")
    @Operation(summary = "恢复客户触达计划（自动跳过暂停期间过期节点）")
    @PreAuthorize("@ss.hasAnyPermissions('crm:customer:update', 'channel:wa-message:send')")
    public CommonResult<Boolean> resume(@RequestParam("customerId") Long customerId) {
        outreachService.resumePlan(getLoginUserId(), customerId);
        return success(true);
    }

    @PostMapping("/plan/do-not-contact")
    @Operation(summary = "标记禁止触达（客户明确拒绝联系）")
    @PreAuthorize("@ss.hasAnyPermissions('crm:customer:update', 'channel:wa-message:send')")
    public CommonResult<Boolean> doNotContact(@RequestParam("customerId") Long customerId,
                                              @RequestParam(value = "reason", required = false) String reason) {
        outreachService.markDoNotContact(getLoginUserId(), customerId, reason);
        return success(true);
    }

    @GetMapping("/today")
    @Operation(summary = "今天工作台智能触达待办（手动提醒优先 + 7 轮节点分组）")
    @PreAuthorize("@ss.hasAnyPermissions('crm:customer:query', 'channel:wa-message:query', 'channel:dashboard:query')")
    public CommonResult<Map<String, Object>> today() {
        return success(outreachService.getTodayWorkbench(getLoginUserId()));
    }

    @PostMapping("/task/draft")
    @Operation(summary = "AI 个性化起草单条触达话术")
    @PreAuthorize("@ss.hasAnyPermissions('channel:wa-message:send', 'channel:mail-message:send', 'crm:customer:query')")
    public CommonResult<Map<String, Object>> draft(@RequestParam("taskId") Long taskId) {
        return success(outreachService.generateTaskDraft(getLoginUserId(), taskId));
    }

    @PostMapping("/task/batch-draft")
    @Operation(summary = "批量起草待触达话术")
    @PreAuthorize("@ss.hasAnyPermissions('channel:wa-message:send', 'channel:mail-message:send', 'crm:customer:query')")
    public CommonResult<List<Map<String, Object>>> batchDraft(@RequestBody Map<String, List<Long>> req) {
        return success(outreachService.batchGenerateDrafts(getLoginUserId(), req == null ? List.of() : req.get("taskIds")));
    }

    @PostMapping("/task/send")
    @Operation(summary = "人工审核确认并发送单轮触达（带发前二次校验与幂等防重发）")
    @PreAuthorize("@ss.hasAnyPermissions('channel:wa-message:send', 'channel:mail-message:send')")
    public CommonResult<Map<String, Object>> send(@RequestBody Map<String, Object> req) {
        Long taskId = Long.valueOf(String.valueOf(req.get("taskId")));
        String content = req.get("content") == null ? "" : String.valueOf(req.get("content"));
        String channel = req.get("channel") == null ? null : String.valueOf(req.get("channel"));
        String sendMode = req.get("sendMode") == null ? "ai_assist" : String.valueOf(req.get("sendMode"));
        return success(outreachService.executeTaskSend(getLoginUserId(), taskId, content, channel, sendMode));
    }

    @PostMapping("/task/skip")
    @Operation(summary = "跳过本轮触达（不计入完成数）")
    @PreAuthorize("@ss.hasAnyPermissions('crm:customer:update', 'channel:wa-message:send')")
    public CommonResult<Boolean> skip(@RequestParam("taskId") Long taskId,
                                      @RequestParam(value = "reason", required = false) String reason) {
        outreachService.skipTask(getLoginUserId(), taskId, reason);
        return success(true);
    }

    @PostMapping("/task/defer")
    @Operation(summary = "延期本轮触达")
    @PreAuthorize("@ss.hasAnyPermissions('crm:customer:update', 'channel:wa-message:send')")
    public CommonResult<Boolean> defer(@RequestParam("taskId") Long taskId,
                                       @RequestParam(value = "days", defaultValue = "2") Integer days) {
        outreachService.deferTask(getLoginUserId(), taskId, days == null ? 2 : days);
        return success(true);
    }

    @GetMapping("/analytics")
    @Operation(summary = "经营分析 · 智能触达效果分析（与全体询盘指标独立分母）")
    @PreAuthorize("@ss.hasPermission('channel:dashboard:query')")
    public CommonResult<Map<String, Object>> analytics(
            @RequestParam(value = "days", defaultValue = "30") Integer days,
            @RequestParam(value = "userId", required = false) Long userId,
            @RequestParam(value = "channel", required = false) String channel,
            @RequestParam(value = "stepNo", required = false) Integer stepNo) {
        return success(outreachService.getAnalytics(getLoginUserId(), days, userId, channel, stepNo));
    }

}
