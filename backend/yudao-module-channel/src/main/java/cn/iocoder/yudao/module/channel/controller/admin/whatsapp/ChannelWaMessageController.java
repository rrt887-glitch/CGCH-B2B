package cn.iocoder.yudao.module.channel.controller.admin.whatsapp;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.common.pojo.PageResult;
import cn.iocoder.yudao.module.channel.controller.admin.whatsapp.vo.*;
import cn.iocoder.yudao.module.channel.service.whatsapp.ChannelWhatsAppService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;
import static cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils.getLoginUserId;

@Tag(name = "管理后台 - 渠道：WhatsApp 会话与消息")
@RestController
@RequestMapping("/channel/wa")
@Validated
public class ChannelWaMessageController {

    @Resource
    private ChannelWhatsAppService whatsAppService;
    @Resource
    private cn.iocoder.yudao.module.channel.service.lead.ChannelLeadService channelLeadService;

    @GetMapping("/conversation/page")
    @Operation(summary = "会话列表，按最后消息时间倒序")
    @PreAuthorize("@ss.hasPermission('channel:wa-message:query')")
    public CommonResult<PageResult<ChannelWaConversationRespVO>> conversationPage(@Valid ChannelWaConversationPageReqVO req) {
        return success(whatsAppService.getConversationPage(getLoginUserId(), req));
    }

    @GetMapping("/conversation/get")
    @Operation(summary = "会话详情（含 24 小时窗口状态）")
    @Parameter(name = "id", required = true)
    @PreAuthorize("@ss.hasPermission('channel:wa-message:query')")
    public CommonResult<ChannelWaConversationRespVO> conversation(@RequestParam("id") Long id) {
        return success(whatsAppService.getConversation(getLoginUserId(), id));
    }

    @PostMapping("/conversation/capture-customer")
    @Operation(summary = "从当前会话聊天内容智能提取买家资料并一键收录为正式客户")
    @PreAuthorize("@ss.hasPermission('channel:wa-message:query')")
    public CommonResult<Long> captureCustomer(@RequestParam("id") Long id) {
        whatsAppService.getConversation(getLoginUserId(), id);
        return success(channelLeadService.captureConversationNow(id));
    }

    @PutMapping("/conversation/archive")
    @Operation(summary = "归档 / 取消归档；客户再发消息时自动取消归档")
    @PreAuthorize("@ss.hasPermission('channel:wa-message:query')")
    public CommonResult<Boolean> archive(@RequestParam("id") Long id, @RequestParam("archived") Boolean archived) {
        whatsAppService.archiveConversation(getLoginUserId(), id, Boolean.TRUE.equals(archived));
        return success(true);
    }

    @PutMapping("/conversation/group-ai")
    @Operation(summary = "群聊的 AI 自动回复开关（群聊默认关闭）")
    @PreAuthorize("@ss.hasPermission('channel:wa-message:send')")
    public CommonResult<Boolean> groupAi(@RequestParam("id") Long id, @RequestParam("enabled") Boolean enabled) {
        whatsAppService.setGroupAiEnabled(getLoginUserId(), id, Boolean.TRUE.equals(enabled));
        return success(true);
    }

    @PutMapping("/conversation/private-ai")
    @Operation(summary = "WhatsApp 私聊的 AI 自动回复开关")
    @PreAuthorize("@ss.hasPermission('channel:wa-message:send')")
    public CommonResult<Boolean> privateAi(@RequestParam("id") Long id, @RequestParam("enabled") Boolean enabled) {
        whatsAppService.setPrivateAiEnabled(getLoginUserId(), id, Boolean.TRUE.equals(enabled));
        return success(true);
    }

    @GetMapping("/conversation/batch-ai-status")
    @Operation(summary = "获取当前范围内所有对话的 AI 托管汇总状态")
    @PreAuthorize("@ss.hasPermission('channel:wa-message:query')")
    public CommonResult<java.util.Map<String, Object>> batchAiStatus(
            @RequestParam(value = "accountId", required = false) Long accountId) {
        return success(whatsAppService.getBatchAiStatus(getLoginUserId(), accountId));
    }

    @PutMapping("/conversation/batch-ai")
    @Operation(summary = "一键开启/关闭所有对话的 AI 托管")
    @PreAuthorize("@ss.hasPermission('channel:wa-message:send')")
    public CommonResult<java.util.Map<String, Object>> batchAi(
            @RequestParam("enabled") Boolean enabled,
            @RequestParam(value = "accountId", required = false) Long accountId) {
        return success(whatsAppService.setBatchAiEnabled(getLoginUserId(), accountId, Boolean.TRUE.equals(enabled)));
    }

    @PutMapping("/conversation/team-public")
    @Operation(summary = "公开给团队 / 取消公开：开启后本公司全部成员可在「团队」里查看（负责人或管理员操作）")
    @PreAuthorize("@ss.hasPermission('channel:wa-message:query')")
    public CommonResult<Boolean> teamPublic(@RequestParam("id") Long id, @RequestParam("enabled") Boolean enabled) {
        whatsAppService.setTeamPublic(getLoginUserId(), id, Boolean.TRUE.equals(enabled));
        return success(true);
    }

    @PutMapping("/conversation/star")
    @Operation(summary = "收藏 / 取消收藏")
    @PreAuthorize("@ss.hasPermission('channel:wa-message:query')")
    public CommonResult<Boolean> star(@RequestParam("id") Long id, @RequestParam("starred") Boolean starred) {
        whatsAppService.starConversation(getLoginUserId(), id, Boolean.TRUE.equals(starred));
        return success(true);
    }

    @PostMapping("/conversation/create")
    @Operation(summary = "发起私聊：只创建会话，不发送消息，返回会话编号")
    @PreAuthorize("@ss.hasPermission('channel:wa-message:send')")
    public CommonResult<Long> createConversation(@RequestParam("accountId") Long accountId,
            @RequestParam("to") String to) {
        return success(whatsAppService.createConversation(getLoginUserId(), accountId, to));
    }

    @PostMapping("/number/verify")
    @Operation(summary = "校验客户号码是否已注册 WhatsApp（仅扫码接入的号码可预检；官方账号返回 unsupported）")
    @PreAuthorize("@ss.hasPermission('channel:wa-message:send')")
    public CommonResult<ChannelWaNumberVerifyRespVO> verifyNumber(@RequestBody ChannelWaNumberVerifyReqVO req) {
        return success(whatsAppService.verifyNumber(getLoginUserId(), req.getAccountId(), req.getPhone()));
    }

    @PostMapping("/conversation/group")
    @Operation(summary = "新建 WhatsApp 群聊（扫码接入的号码），返回会话编号")
    @PreAuthorize("@ss.hasPermission('channel:wa-message:send')")
    public CommonResult<Long> createGroup(
            @Valid @RequestBody cn.iocoder.yudao.module.channel.controller.admin.whatsapp.vo.ChannelWaGroupCreateReqVO req) {
        return success(whatsAppService.createGroup(getLoginUserId(), req));
    }

    @PostMapping("/conversation/merge")
    @Operation(summary = "合并两个重复会话（把 source 的消息并到 target）")
    @PreAuthorize("@ss.hasPermission('channel:wa-message:send')")
    public CommonResult<Long> merge(@RequestParam("sourceId") Long sourceId,
                                    @RequestParam("targetId") Long targetId) {
        return success(whatsAppService.mergeConversations(getLoginUserId(), sourceId, targetId));
    }

    @PutMapping("/conversation/remark")
    @Operation(summary = "设置备注名（空表示清除）")
    @PreAuthorize("@ss.hasPermission('channel:wa-message:query')")
    public CommonResult<Boolean> remark(
            @RequestParam(value = "id", required = false) Long id,
            @RequestParam(value = "name", required = false) String name,
            @RequestBody(required = false) java.util.Map<String, Object> body) {
        Long targetId = id != null ? id : (body != null && body.get("id") != null ? Long.valueOf(String.valueOf(body.get("id"))) : null);
        String targetName = body != null && body.containsKey("name")
                ? (body.get("name") == null ? null : String.valueOf(body.get("name")))
                : name;
        whatsAppService.renameConversation(getLoginUserId(), targetId, targetName);
        return success(true);
    }

    @PutMapping("/conversation/transfer")
    @Operation(summary = "转交给同事处理")
    @PreAuthorize("@ss.hasPermission('channel:wa-message:send')")
    public CommonResult<Boolean> transfer(@RequestParam("id") Long id, @RequestParam("userId") Long userId) {
        whatsAppService.transferConversation(getLoginUserId(), id, userId);
        return success(true);
    }

    @PutMapping("/conversation/status")
    @Operation(summary = "改会话状态：open 进行中、pending 待处理、resolved 已解决")
    @PreAuthorize("@ss.hasPermission('channel:wa-message:query')")
    public CommonResult<Boolean> status(@RequestParam("id") Long id, @RequestParam("status") String status) {
        whatsAppService.updateConversationStatus(getLoginUserId(), id, status);
        return success(true);
    }

    @PutMapping("/conversation/priority")
    @Operation(summary = "改会话优先级：0 无、1 低、2 中、3 高、4 紧急")
    @PreAuthorize("@ss.hasPermission('channel:wa-message:query')")
    public CommonResult<Boolean> priority(@RequestParam("id") Long id, @RequestParam("priority") Integer priority) {
        whatsAppService.updateConversationPriority(getLoginUserId(), id, priority);
        return success(true);
    }

    @GetMapping("/conversation/counts")
    @Operation(summary = "收件箱数量：各状态会话数、每个号码的未读")
    @PreAuthorize("@ss.hasPermission('channel:wa-message:query')")
    public CommonResult<ChannelWaInboxCountsRespVO> counts() {
        return success(whatsAppService.getInboxCounts(getLoginUserId()));
    }

    @GetMapping("/conversation/events")
    @Operation(summary = "会话的内部备注和动态")
    @PreAuthorize("@ss.hasPermission('channel:wa-message:query')")
    public CommonResult<List<ChannelWaConversationEventRespVO>> events(@RequestParam("conversationId") Long conversationId) {
        return success(whatsAppService.getConversationEvents(getLoginUserId(), conversationId));
    }

    @PostMapping("/conversation/note")
    @Operation(summary = "写内部备注（客户看不到）")
    @PreAuthorize("@ss.hasPermission('channel:wa-message:query')")
    public CommonResult<ChannelWaConversationEventRespVO> note(
            @RequestParam(value = "conversationId", required = false) Long conversationId,
            @RequestParam(value = "content", required = false) String content,
            @RequestBody(required = false) java.util.Map<String, Object> body) {
        Long targetConvId = conversationId != null ? conversationId
                : (body != null && body.get("conversationId") != null ? Long.valueOf(String.valueOf(body.get("conversationId"))) : null);
        String targetContent = body != null && body.get("content") != null
                ? String.valueOf(body.get("content"))
                : content;
        return success(whatsAppService.addConversationNote(getLoginUserId(), targetConvId, targetContent));
    }

    @DeleteMapping("/conversation/note")
    @Operation(summary = "删除自己写的内部备注")
    @PreAuthorize("@ss.hasPermission('channel:wa-message:query')")
    public CommonResult<Boolean> deleteNote(@RequestParam("id") Long id) {
        whatsAppService.deleteConversationNote(getLoginUserId(), id);
        return success(true);
    }

    @GetMapping("/message/list")
    @Operation(summary = "会话消息，时间正序；不带 beforeId 时清零未读")
    @PreAuthorize("@ss.hasPermission('channel:wa-message:query')")
    public CommonResult<List<ChannelWaMessageRespVO>> messages(@RequestParam("conversationId") Long conversationId,
                                                               @RequestParam(value = "beforeId", required = false) Long beforeId,
                                                               @RequestParam(value = "limit", required = false) Integer limit) {
        return success(whatsAppService.getMessages(getLoginUserId(), conversationId, beforeId, limit));
    }

    @PostMapping("/message/send")
    @Operation(summary = "发送文本（24 小时窗口内）或模板消息")
    @PreAuthorize("@ss.hasPermission('channel:wa-message:send')")
    public CommonResult<ChannelWaMessageRespVO> send(@Valid @RequestBody ChannelWaSendReqVO req) {
        return success(whatsAppService.send(getLoginUserId(), req));
    }

    @GetMapping("/message/media")
    @Operation(summary = "取媒体文件地址；收到的媒体首次查看时从 Meta 下载并保存")
    @Parameter(name = "id", description = "消息编号", required = true)
    @PreAuthorize("@ss.hasPermission('channel:wa-message:query')")
    public CommonResult<ChannelWaMessageRespVO> media(@RequestParam("id") Long id,
                                                     @RequestParam(value = "force", required = false) Boolean force) {
        return success(whatsAppService.getMedia(getLoginUserId(), id, Boolean.TRUE.equals(force)));
    }

    @PostMapping("/message/send-media")
    @Operation(summary = "发送图片、视频、语音或文件（24 小时窗口内）")
    @PreAuthorize("@ss.hasPermission('channel:wa-message:send')")
    public CommonResult<ChannelWaMessageRespVO> sendMedia(@RequestParam("conversationId") Long conversationId,
                                                          @RequestParam("file") MultipartFile file,
                                                          @RequestParam(value = "caption", required = false) String caption) throws Exception {
        return success(whatsAppService.sendMedia(getLoginUserId(), conversationId, file, caption));
    }

    public record SendStoredMediaReq(Long conversationId, String fileUrl, String fileName, String mimeType, String caption) {
    }

    @PostMapping("/message/send-stored-media")
    @Operation(summary = "发送话术库已存储的附件（24 小时窗口内）")
    @PreAuthorize("@ss.hasPermission('channel:wa-message:send')")
    public CommonResult<ChannelWaMessageRespVO> sendStoredMedia(@RequestBody SendStoredMediaReq req) throws Exception {
        return success(whatsAppService.sendStoredMedia(
                getLoginUserId(), req.conversationId(), req.fileUrl(), req.fileName(), req.mimeType(), req.caption()));
    }

}
