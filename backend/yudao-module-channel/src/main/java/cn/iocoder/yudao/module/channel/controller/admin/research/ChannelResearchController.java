package cn.iocoder.yudao.module.channel.controller.admin.research;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.common.pojo.PageParam;
import cn.iocoder.yudao.framework.common.pojo.PageResult;
import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import cn.iocoder.yudao.module.channel.dal.dataobject.research.ChannelResearchDO;
import cn.iocoder.yudao.module.channel.service.research.ChannelResearchService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;
import static cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils.getLoginUserId;

@Tag(name = "管理后台 - 深度背调")
@RestController
@RequestMapping("/channel/research")
@Validated
public class ChannelResearchController {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    @Resource
    private ChannelResearchService channelResearchService;

    @PostMapping("/create")
    @Operation(summary = "发起背调（支持官网、公司名、邮箱、电话/WhatsApp、社媒主页、任意碎片线索或客户/线索），后台执行，返回编号")
    @PreAuthorize("@ss.hasPermission('channel:research')")
    public CommonResult<Long> create(@RequestBody Map<String, Object> req) {
        return success(channelResearchService.create(
                getLoginUserId(),
                (String) req.get("website"),
                (String) req.get("companyName"),
                (String) req.get("facebookUrl"),
                (String) req.get("linkedinUrl"),
                (String) req.get("email"),
                (String) req.get("phone"),
                (String) req.get("rawQuery"),
                toLong(req.get("customerId")),
                toLong(req.get("clueId")),
                Boolean.TRUE.equals(req.get("force"))));
    }

    @GetMapping("/page")
    @Operation(summary = "背调记录")
    @PreAuthorize("@ss.hasPermission('channel:research')")
    public CommonResult<PageResult<Map<String, Object>>> page(@Valid PageParam req,
                                                             @RequestParam(value = "customerId", required = false) Long customerId,
                                                             @RequestParam(value = "clueId", required = false) Long clueId,
                                                             @RequestParam(value = "onlyCustomer", required = false) Boolean onlyCustomer) {
        PageResult<ChannelResearchDO> p = channelResearchService.page(req, customerId, clueId, Boolean.TRUE.equals(onlyCustomer));
        return success(new PageResult<>(p.getList().stream().map(r -> vo(r, false)).toList(), p.getTotal()));
    }

    @GetMapping("/latest-by-customers")
    @Operation(summary = "每个客户最近一次背调的状态与概况")
    @PreAuthorize("@ss.hasPermission('channel:research')")
    public CommonResult<List<Map<String, Object>>> latestByCustomers(@RequestParam("customerIds") List<Long> customerIds) {
        return success(channelResearchService.latestByCustomers(customerIds.stream().limit(200).toList()).stream().map(r -> {
            Map<String, Object> m = new java.util.LinkedHashMap<>();
            m.put("id", r.getId());
            m.put("customerId", r.getCustomerId());
            m.put("status", r.getStatus());
            m.put("createTime", r.getCreateTime());
            Object report = vo(r, true).get("report");
            m.put("summary", report instanceof Map<?, ?> rep ? rep.get("summary") : null);
            m.put("confidence", report instanceof Map<?, ?> rep ? rep.get("confidence") : null);
            return m;
        }).toList());
    }

    @GetMapping("/get")
    @Operation(summary = "背调报告")
    @PreAuthorize("@ss.hasPermission('channel:research')")
    public CommonResult<Map<String, Object>> get(@RequestParam("id") Long id) {
        return success(vo(channelResearchService.get(id), true));
    }

    @PostMapping("/apply")
    @Operation(summary = "把公司名、官网、国家补到关联客户 / 线索的空字段，并把概况追加到备注；返回更新的字段")
    @PreAuthorize("@ss.hasPermission('channel:research')")
    public CommonResult<List<String>> apply(@RequestParam("id") Long id) {
        return success(channelResearchService.apply(id));
    }

    @DeleteMapping("/delete")
    @Operation(summary = "删除背调记录")
    @PreAuthorize("@ss.hasPermission('channel:research')")
    public CommonResult<Boolean> delete(@RequestParam("id") Long id) {
        channelResearchService.delete(id);
        return success(true);
    }

    /** 历史失败记录里可能残留 Java 异常或英文上游错误原文：统一翻译成可读可操作的原因，技术细节留在日志里（ZHISHU-05） */
    static String friendlyReason(String detail) {
        if (detail == null || detail.isBlank()) {
            return detail;
        }
        String d = detail;
        String lower = d.toLowerCase(java.util.Locale.ROOT);
        if (lower.contains("timed out") || lower.contains("timeout")) {
            return "大模型或网络响应超时，请稍后点击「重新背调」重试";
        }
        if (lower.contains("http 401") || lower.contains("http 403") || lower.contains("invalid_api_key")
                || lower.contains("incorrect api key") || lower.contains("authentication") || lower.contains("unauthorized")) {
            return "大模型 API Key 无效或已失效，请在「AI 助手 → 左下角引擎配置」检查密钥";
        }
        if (lower.contains("http 402") || lower.contains("insufficient") || lower.contains("quota")
                || lower.contains("balance") || lower.contains("billing") || lower.contains("arrears")) {
            return "大模型服务商账户余额或配额不足，请检查大模型平台额度";
        }
        if (lower.contains("http 429") || lower.contains("rate limit") || lower.contains("ratelimit")
                || lower.contains("too many requests")) {
            return "大模型接口请求过于频繁触发限流，请稍等片刻后重试";
        }
        if (lower.contains("http 404") || lower.contains("model_not_found") || lower.contains("does not exist")) {
            return "所配置的大模型名称不可用或不存在，请在「AI 助手 → 左下角引擎配置」核对模型名称";
        }
        if (lower.contains("http 500") || lower.contains("http 502") || lower.contains("http 503")
                || lower.contains("http 504") || lower.contains("bad gateway")
                || lower.contains("service unavailable") || lower.contains("overloaded")) {
            return "大模型上游服务暂时繁忙，请稍后点击「重新背调」重试";
        }
        if (lower.contains("connection refused") || lower.contains("unknownhost") || lower.contains("connect failed")) {
            return "无法连接所配置的大模型接口地址，请检查「AI 助手 → 引擎配置」中的 Base URL";
        }
        if (d.contains("out of bounds") || d.contains("Index ") || d.contains("NullPointer")
                || d.contains("java.") || d.contains("Exception") || d.contains("Error")) {
            return "背调处理出现技术异常（已记录日志），请稍后重试或更换官网/线索";
        }
        return d;
    }

    private static Long toLong(Object o) {
        return o == null || String.valueOf(o).isBlank() ? null : Long.valueOf(String.valueOf(o));
    }

    private static Map<String, Object> vo(ChannelResearchDO r, boolean full) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", r.getId());
        m.put("companyName", r.getCompanyName());
        m.put("website", r.getWebsite());
        m.put("facebookUrl", r.getFacebookUrl());
        m.put("linkedinUrl", r.getLinkedinUrl());
        m.put("customerId", r.getCustomerId());
        m.put("clueId", r.getClueId());
        m.put("status", r.getStatus());
        m.put("reasonDetail", friendlyReason(r.getReasonDetail()));
        m.put("userId", r.getUserId());
        m.put("createTime", r.getCreateTime() == null ? null : r.getCreateTime().format(TIME));
        if (full) {
            m.put("report", ChannelResearchService.parseStoredReportAsMap(r.getReport()));
            m.put("sources", r.getSources() == null ? List.of() : JsonUtils.parseArray(r.getSources(), Map.class));
        }
        return m;
    }

}
