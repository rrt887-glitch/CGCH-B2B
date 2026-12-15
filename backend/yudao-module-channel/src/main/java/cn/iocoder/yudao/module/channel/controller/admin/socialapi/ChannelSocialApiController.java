package cn.iocoder.yudao.module.channel.controller.admin.socialapi;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.tenant.core.aop.TenantIgnore;
import cn.iocoder.yudao.module.channel.framework.socialapi.ChannelSocialApiProperties;
import cn.iocoder.yudao.module.channel.service.socialapi.ChannelSocialApiService;
import cn.iocoder.yudao.module.channel.service.socialapi.SocialApiClient;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import jakarta.annotation.security.PermitAll;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;
import static cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils.getLoginUserId;

/**
 * SocialAPI（官方 Meta 托管连接器）：连接 Facebook Page、接收 webhook、授权回调。
 */
@Tag(name = "管理后台 - SocialAPI 渠道")
@RestController
@RequestMapping("/channel/socialapi")
@Slf4j
public class ChannelSocialApiController {

    @Resource
    private ChannelSocialApiService channelSocialApiService;
    @Resource
    private cn.iocoder.yudao.module.channel.service.tenant.ChannelTenantCleanupService channelTenantCleanupService;
    @Resource
    private ChannelSocialApiProperties props;

    @PostMapping("/connect")
    @Operation(summary = "发起连接（facebook / instagram），返回授权地址")
    @PreAuthorize("@ss.hasPermission('channel:wa-account:create')")
    public CommonResult<Map<String, Object>> connect(
            @RequestParam(value = "platform", required = false, defaultValue = "facebook") String platform) {
        return success(channelSocialApiService.startConnect(getLoginUserId(), platform));
    }

    @GetMapping(value = "/callback", produces = "text/html;charset=UTF-8")
    @PermitAll
    @TenantIgnore
    @Operation(summary = "Facebook 授权回调")
    public String callback(@RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "account_id", required = false) String accountId,
            @RequestParam(value = "connection_id", required = false) String connectionId,
            @RequestParam(value = "state", required = false) String state,
            @RequestParam(value = "error", required = false) String error,
            @RequestParam(value = "error_description", required = false) String errorDescription) {
        String title;
        String detail;
        if (error != null) {
            title = "连接失败";
            detail = error + (errorDescription == null ? "" : "：" + errorDescription);
        } else {
            try {
                Long acc = channelSocialApiService.handleCallback(status, accountId, connectionId, state);
                title = "Facebook 已连接";
                detail = "账号编号 " + acc + "，可以回到渠道页查看";
            } catch (Exception e) {
                title = "连接失败";
                detail = e.getMessage();
            }
        }
        // error / error_description 来自未认证 query 参数，必须转义后再拼 HTML，避免反射型 XSS
        String safeTitle = org.springframework.web.util.HtmlUtils.htmlEscape(title == null ? "" : title);
        String safeDetail = org.springframework.web.util.HtmlUtils.htmlEscape(detail == null ? "" : detail);
        return "<!doctype html><html lang=\"zh\"><head><meta charset=\"utf-8\"><title>" + safeTitle
                + "</title></head><body style=\"font-family:-apple-system,BlinkMacSystemFont,'Segoe UI',sans-serif;padding:48px;text-align:center\">"
                + "<h2>" + safeTitle + "</h2><p style=\"color:#6e6e73\">" + safeDetail + "</p>"
                + "<p><a href=\"/v3/channel\">返回渠道页</a></p>"
                + "<script>setTimeout(function(){location.href='/v3/channel'},2500)</script>"
                + "</body></html>";
    }

    @PostMapping("/webhook")
    @PermitAll
    @TenantIgnore
    @Operation(summary = "SocialAPI 事件回调（验签后入会话）")
    public String webhook(HttpServletRequest request) {
        String raw;
        try {
            raw = new String(request.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "bad request";
        }
        String ts = request.getHeader("X-SocialAPI-Timestamp");
        String sig = request.getHeader("X-SocialAPI-Signature-V2");
        if (!SocialApiClient.verifySignature(props.getWebhookSecret(), ts, sig, raw)) {
            log.warn("[webhook][SocialAPI 验签失败] ts={} sig={}", ts, sig);
            return "invalid signature";
        }
        try {
            channelSocialApiService.handleWebhook(raw);
        } catch (Exception e) {
            log.warn("[webhook][SocialAPI 处理失败：{}]", e.getMessage());
        }
        return "ok";
    }

    @PostMapping("/bind")
    @Operation(summary = "手动绑定一个 SocialAPI 账号（仅平台超管调试用）")
    @PreAuthorize("@ss.hasRole('super_admin')")
    public CommonResult<Long> bind(@RequestParam("accountId") String accountId) {
        return success(channelSocialApiService.bindAccount(accountId, getLoginUserId()));
    }

    @PostMapping("/release-tenant")
    @Operation(summary = "手动释放指定租户的 SocialAPI（账号/品牌）与 Evolution 实例资源（平台售后/停服回收）")
    @PreAuthorize("@ss.hasPermission('system:tenant:update')")
    public CommonResult<cn.iocoder.yudao.module.channel.service.tenant.ChannelTenantCleanupService.CleanupResult> releaseTenant(
            @RequestParam("tenantId") Long tenantId) {
        return success(channelTenantCleanupService.releaseTenantChannels(tenantId));
    }
}
