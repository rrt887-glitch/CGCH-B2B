package cn.iocoder.yudao.module.channel.service.ai;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * 租户自配大模型（BYOK）实时健康哨兵：
 * 自动捕获运行期 API Key 鉴权失效（401/403）或账户欠费/配额耗尽（402/insufficient_quota），
 * 供工作台顶部预警条提示管理员及时续费或更换密钥；一旦调用恢复正常或重新保存配置即自动解除告警。
 */
public final class ChannelAiHealthTracker {

    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private static final Pattern AUTH_ERR = Pattern.compile(
            "(?i)(invalid_api_key|incorrect\\s+api\\s+key|authentication\\s+fail|unauthorized|api[ _-]?key.*invalid|invalid.*token|鉴权失败|密钥无效)");

    private static final Pattern QUOTA_ERR = Pattern.compile(
            "(?i)(insufficient_quota|insufficient\\s+balance|arrears|overdue|account\\s+balance|quota\\s+exceeded|billing|余额不足|欠费|额度不足|账户已欠费)");

    private static final Map<Long, AlertState> ALERTS = new ConcurrentHashMap<>();
    private static final ThreadLocal<Boolean> UNTRACKED = new ThreadLocal<>();

    private ChannelAiHealthTracker() {
    }

    public record AlertState(
            String errorType,
            String title,
            String detail,
            String baseUrl,
            String time
    ) {
    }

    /** 在「测试连接」等探测场景下执行，避免把测试时故意填错的 Key 计入运行期熔断告警 */
    public static <T> T runUntracked(Supplier<T> action) {
        Boolean prev = UNTRACKED.get();
        UNTRACKED.set(Boolean.TRUE);
        try {
            return action.get();
        } finally {
            if (prev == null) {
                UNTRACKED.remove();
            } else {
                UNTRACKED.set(prev);
            }
        }
    }

    /** 任意一次真实大模型调用成功时自动清除当前租户的异常告警 */
    public static void recordSuccess() {
        if (Boolean.TRUE.equals(UNTRACKED.get())) {
            return;
        }
        Long tenantId = currentTenantId();
        if (tenantId != null) {
            ALERTS.remove(tenantId);
        }
    }

    /** 检查 HTTP 状态码与错误信息，命中鉴权失败或欠费配额耗尽时记录告警 */
    public static void recordHttpFailure(int statusCode, String message, String baseUrl) {
        if (Boolean.TRUE.equals(UNTRACKED.get())) {
            return;
        }
        Long tenantId = currentTenantId();
        if (tenantId == null) {
            return;
        }
        String msg = StrUtil.nullToEmpty(message).trim();
        if (statusCode == 402 || QUOTA_ERR.matcher(msg).find()) {
            ALERTS.put(tenantId, new AlertState(
                    "quota_error",
                    "租户大模型账户余额不足或配额耗尽",
                    StrUtil.maxLength(msg, 240),
                    StrUtil.nullToEmpty(baseUrl),
                    LocalDateTime.now().format(TIME_FMT)
            ));
            return;
        }
        if (statusCode == 401 || statusCode == 403 || AUTH_ERR.matcher(msg).find()) {
            ALERTS.put(tenantId, new AlertState(
                    "auth_error",
                    "租户大模型 API Key 鉴权失败或已失效",
                    StrUtil.maxLength(msg, 240),
                    StrUtil.nullToEmpty(baseUrl),
                    LocalDateTime.now().format(TIME_FMT)
            ));
        }
    }

    public static void clearCurrentTenant() {
        Long tenantId = currentTenantId();
        if (tenantId != null) {
            ALERTS.remove(tenantId);
        }
    }

    public static AlertState getCurrentAlert() {
        Long tenantId = currentTenantId();
        return tenantId == null ? null : ALERTS.get(tenantId);
    }

    public static Map<String, Object> buildStatusMap(boolean configured, String fastModel, String deepModel) {
        AlertState alert = getCurrentAlert();
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("configured", configured);
        res.put("model", StrUtil.nullToEmpty(fastModel));
        res.put("deepModel", StrUtil.nullToEmpty(deepModel));
        res.put("healthy", alert == null);
        if (alert != null) {
            res.put("errorType", alert.errorType());
            res.put("title", alert.title());
            res.put("detail", alert.detail());
            res.put("time", alert.time());
        }
        return res;
    }

    private static Long currentTenantId() {
        try {
            return TenantContextHolder.getTenantId();
        } catch (Exception e) {
            return null;
        }
    }

}
