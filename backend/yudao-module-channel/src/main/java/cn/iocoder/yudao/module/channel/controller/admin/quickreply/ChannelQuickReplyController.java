package cn.iocoder.yudao.module.channel.controller.admin.quickreply;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.module.channel.dal.dataobject.quickreply.ChannelQuickReplyCategoryDO;
import cn.iocoder.yudao.module.channel.dal.dataobject.quickreply.ChannelQuickReplyDO;
import cn.iocoder.yudao.module.channel.service.quickreply.ChannelQuickReplyService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.Map;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;
import static cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils.getLoginUserId;

@Tag(name = "管理后台 - 话术库（快捷回复）")
@RestController
@RequestMapping("/channel/quick-reply")
@Validated
public class ChannelQuickReplyController {

    @Resource
    private ChannelQuickReplyService channelQuickReplyService;

    @GetMapping("/category/list")
    @Operation(summary = "话术分类列表及每类可见话术数量")
    @PreAuthorize("@ss.hasAnyPermissions('channel:wa-message:send', 'channel:mail-message:send', 'channel:quick-reply:manage')")
    public CommonResult<Map<String, Object>> categoryList() {
        return success(channelQuickReplyService.listCategoriesSummary(getLoginUserId()));
    }

    @PostMapping("/category/save")
    @Operation(summary = "新建或重命名话术分类")
    @PreAuthorize("@ss.hasAnyPermissions('channel:wa-message:send', 'channel:mail-message:send', 'channel:quick-reply:manage')")
    public CommonResult<Long> saveCategory(@RequestBody ChannelQuickReplyCategoryDO req) {
        return success(channelQuickReplyService.saveCategory(getLoginUserId(), req));
    }

    @DeleteMapping("/category/delete")
    @Operation(summary = "删除话术分类（原分类下话术自动归入未分类）")
    @PreAuthorize("@ss.hasAnyPermissions('channel:wa-message:send', 'channel:mail-message:send', 'channel:quick-reply:manage')")
    public CommonResult<Boolean> deleteCategory(@RequestParam("id") Long id) {
        channelQuickReplyService.deleteCategory(getLoginUserId(), id);
        return success(true);
    }

    public record MoveCategoryReq(List<Long> ids, Long categoryId) {
    }

    @PutMapping("/move-category")
    @Operation(summary = "将话术模板批量移动到指定分类（categoryId 为空表示移入未分类）")
    @PreAuthorize("@ss.hasAnyPermissions('channel:wa-message:send', 'channel:mail-message:send', 'channel:quick-reply:manage')")
    public CommonResult<Boolean> moveCategory(@RequestBody MoveCategoryReq req) {
        if (req != null) {
            channelQuickReplyService.moveCategory(getLoginUserId(), req.ids(), req.categoryId());
        }
        return success(true);
    }

    @PostMapping("/upload-attachment")
    @Operation(summary = "上传话术模板配套附件")
    @PreAuthorize("@ss.hasAnyPermissions('channel:wa-message:send', 'channel:mail-message:send', 'channel:quick-reply:manage')")
    public CommonResult<ChannelQuickReplyDO.Attachment> uploadAttachment(@RequestParam("file") MultipartFile file) throws Exception {
        return success(channelQuickReplyService.uploadAttachment(getLoginUserId(), file));
    }

    @GetMapping("/list")
    @Operation(summary = "我能用的话术模板（全员 + 个人，支持按分类和关键词筛选）")
    @PreAuthorize("@ss.hasAnyPermissions('channel:wa-message:send', 'channel:mail-message:send', 'channel:quick-reply:manage')")
    public CommonResult<List<ChannelQuickReplyDO>> list(
            @RequestParam(value = "categoryId", required = false) Long categoryId,
            @RequestParam(value = "uncategorized", required = false) Boolean uncategorized,
            @RequestParam(value = "keyword", required = false) String keyword) {
        return success(channelQuickReplyService.list(
                getLoginUserId(), categoryId, Boolean.TRUE.equals(uncategorized), keyword));
    }

    @PostMapping("/save")
    @Operation(summary = "新建或修改话术模板；全员话术需要维护权限")
    @PreAuthorize("@ss.hasAnyPermissions('channel:wa-message:send', 'channel:mail-message:send', 'channel:quick-reply:manage')")
    public CommonResult<Long> save(@RequestBody ChannelQuickReplyDO req) {
        return success(channelQuickReplyService.save(getLoginUserId(), req));
    }

    @DeleteMapping("/delete")
    @Operation(summary = "删除话术模板")
    @PreAuthorize("@ss.hasAnyPermissions('channel:wa-message:send', 'channel:mail-message:send', 'channel:quick-reply:manage')")
    public CommonResult<Boolean> delete(@RequestParam("id") Long id) {
        channelQuickReplyService.delete(getLoginUserId(), id);
        return success(true);
    }

    @PostMapping("/used")
    @Operation(summary = "记录一次使用")
    @PreAuthorize("@ss.hasAnyPermissions('channel:wa-message:send', 'channel:mail-message:send', 'channel:quick-reply:manage')")
    public CommonResult<Boolean> used(@RequestParam("id") Long id) {
        channelQuickReplyService.used(getLoginUserId(), id);
        return success(true);
    }

    public record AiExtractReq(String text, String context, String customerName, String companyName, String productName) {
    }

    @PostMapping("/ai-extract")
    @Operation(summary = "聊天消息一键加入话术库：AI 自动提炼标题、推荐已有分类并替换通用变量")
    @PreAuthorize("@ss.hasAnyPermissions('channel:wa-message:send', 'channel:mail-message:send', 'channel:quick-reply:manage')")
    public CommonResult<Map<String, Object>> aiExtract(@RequestBody AiExtractReq req) {
        return success(channelQuickReplyService.aiExtractFromMessage(
                req == null ? null : req.text(),
                req == null ? null : req.context(),
                req == null ? null : req.customerName(),
                req == null ? null : req.companyName(),
                req == null ? null : req.productName()));
    }

}
