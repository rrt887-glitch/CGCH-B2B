package cn.iocoder.yudao.module.channel.service.outreach;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.module.channel.dal.dataobject.outreach.ChannelOutreachPlanDO;
import cn.iocoder.yudao.module.channel.dal.dataobject.outreach.ChannelOutreachTaskDO;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 智能触达纯规则引擎：
 * 1. 动态变量渲染（禁止发出未替换占位符）
 * 2. 自动回执过滤（Out of Office / Auto-Reply 不停止计划）
 * 3. 双日期提醒优先级（手动提醒绝对优先，手动日期前暂缓系统触达）
 * 4. 统一七段进度条状态与配色计算（供管理客户、会话右侧、全景档案三处一致展示）
 */
public final class OutreachTemplateRenderer {

    /** 逾期宽限期：节点到期后超过 24 小时未完成标红 */
    public static final int OVERDUE_GRACE_HOURS = 24;
    /** 归因窗口：触达后 7 天内回复归因、30 天内成交归因 */
    public static final int REPLY_ATTRIBUTION_DAYS = 7;
    public static final int DEAL_ATTRIBUTION_DAYS = 30;

    private static final Pattern VAR_PATTERN = Pattern.compile("\\{\\s*([a-zA-Z0-9_]+)\\s*\\}");
    private static final Pattern AUTO_REPLY_PATTERN = Pattern.compile(
            "(?i)(out\\s+of\\s+office|auto[-\\s]?reply|automatic\\s+reply|mailer-daemon|delivery\\s+status\\s+notification|undeliverable|vacation\\s+reply|自动回复|离开办公室|休假回复)");

    private OutreachTemplateRenderer() {
    }

    public record ReminderView(String source, LocalDateTime primaryTime, boolean overdue, long overdueHours,
                               LocalDateTime deferredSystemTime) {
    }

    public record Segment(int stepNo, String name, String purpose, String status, String color,
                          LocalDateTime dueTime, LocalDateTime executedTime, Long taskId) {
    }

    public record ProgressView(Long planId, String status, String label, String tone,
                               int completedSteps, int totalSteps, int currentStep,
                               boolean overdue, long silenceHours,
                               LocalDateTime anchorTime, LocalDateTime nextDueTime, LocalDateTime lastTouchTime,
                               List<Segment> segments) {
    }

    /** 渲染话术模板：已知变量替换；缺失变量移除占位符并清理多余空白，绝不发出 {xxx} */
    public static String render(String template, Map<String, String> vars) {
        if (StrUtil.isBlank(template)) {
            return "";
        }
        Map<String, String> safeVars = vars == null ? Map.of() : vars;
        Matcher m = VAR_PATTERN.matcher(template);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String key = m.group(1);
            String val = StrUtil.trimToEmpty(safeVars.get(key));
            m.appendReplacement(sb, Matcher.quoteReplacement(val));
        }
        m.appendTail(sb);
        // 清理因缺失变量产生的多余空格与连续标点
        return sb.toString()
                .replaceAll("[ \\t]{2,}", " ")
                .replaceAll(" ([,.?!，。？！])", "$1")
                .trim();
    }

    /** 检查是否仍残留未替换的占位符 */
    public static boolean hasUnresolvedPlaceholder(String text) {
        return StrUtil.isNotBlank(text) && VAR_PATTERN.matcher(text).find();
    }

    /** 是否为自动回执/退信（自动回执不算客户有效回复，不停止触达计划） */
    public static boolean isAutoReply(String subject, String body) {
        String combined = StrUtil.nullToEmpty(subject) + " " + StrUtil.nullToEmpty(body);
        if (StrUtil.isBlank(combined)) {
            return true;
        }
        return AUTO_REPLY_PATTERN.matcher(combined).find();
    }

    /** 双日期提醒优先级：存在未完成手动提醒时优先展示手动日期（即使晚于系统日期） */
    public static ReminderView resolveEffectiveReminder(LocalDateTime manualNextTime,
                                                        LocalDateTime systemNextTime,
                                                        LocalDateTime now) {
        LocalDateTime ref = now == null ? LocalDateTime.now() : now;
        if (manualNextTime != null) {
            boolean overdue = manualNextTime.isBefore(ref);
            long hours = overdue ? Math.max(1, Duration.between(manualNextTime, ref).toHours()) : 0;
            return new ReminderView("manual", manualNextTime, overdue, hours, systemNextTime);
        }
        if (systemNextTime != null) {
            boolean overdue = systemNextTime.plusHours(OVERDUE_GRACE_HOURS).isBefore(ref);
            long hours = overdue ? Math.max(1, Duration.between(systemNextTime, ref).toHours()) : 0;
            return new ReminderView("system", systemNextTime, overdue, hours, null);
        }
        return new ReminderView("none", null, false, 0, null);
    }

    /** 计算统一七段进度条（管理客户 / 会话右侧 / 全景档案共用同一份输出） */
    public static ProgressView buildProgress(ChannelOutreachPlanDO plan,
                                             List<ChannelOutreachTaskDO> tasks,
                                             LocalDateTime now) {
        if (plan == null) {
            return null;
        }
        LocalDateTime ref = now == null ? LocalDateTime.now() : now;
        List<ChannelOutreachTaskDO> ordered = tasks == null ? List.of() : tasks.stream()
                .sorted(Comparator.comparingInt(t -> t.getStepNo() == null ? 0 : t.getStepNo()))
                .toList();
        int total = Math.max(plan.getTotalSteps() == null ? 7 : plan.getTotalSteps(), ordered.size());
        int completed = (int) ordered.stream()
                .filter(t -> ChannelOutreachTaskDO.STATUS_SENT.equals(t.getStatus()))
                .count();

        // 找出当前活跃待办轮次（首个 pending / draft_ready / failed）
        ChannelOutreachTaskDO activeTask = ordered.stream()
                .filter(t -> ChannelOutreachTaskDO.STATUS_PENDING.equals(t.getStatus())
                        || ChannelOutreachTaskDO.STATUS_DRAFT_READY.equals(t.getStatus())
                        || ChannelOutreachTaskDO.STATUS_FAILED.equals(t.getStatus()))
                .findFirst()
                .orElse(null);

        boolean planActive = ChannelOutreachPlanDO.STATUS_ACTIVE.equals(plan.getStatus());
        boolean isOverdue = planActive && activeTask != null && activeTask.getDueTime() != null
                && activeTask.getDueTime().plusHours(OVERDUE_GRACE_HOURS).isBefore(ref);
        int currentStep = activeTask != null && activeTask.getStepNo() != null
                ? activeTask.getStepNo()
                : Math.min(total, completed + 1);

        List<Segment> segments = new ArrayList<>(total);
        for (int i = 1; i <= total; i++) {
            final int step = i;
            ChannelOutreachTaskDO t = ordered.stream().filter(x -> x.getStepNo() != null && x.getStepNo() == step).findFirst().orElse(null);
            String segStatus = t == null ? "upcoming" : t.getStatus();
            String color = "gray";
            if (ChannelOutreachTaskDO.STATUS_SENT.equals(segStatus)) {
                color = "green";
            } else if (planActive && activeTask != null && Objects.equals(activeTask.getStepNo(), step)) {
                color = isOverdue ? "red" : "blue";
            }
            segments.add(new Segment(
                    step,
                    t != null && StrUtil.isNotBlank(t.getStepName()) ? t.getStepName() : "第 " + step + " 轮",
                    t != null ? StrUtil.nullToEmpty(t.getPurpose()) : "",
                    segStatus,
                    color,
                    t == null ? null : t.getDueTime(),
                    t == null ? null : t.getExecutedTime(),
                    t == null ? null : t.getId()
            ));
        }

        String label;
        String tone;
        switch (StrUtil.nullToEmpty(plan.getStatus())) {
            case ChannelOutreachPlanDO.STATUS_REPLIED -> {
                label = "已回复 · 完成 " + completed + "/" + total;
                tone = "green";
            }
            case ChannelOutreachPlanDO.STATUS_PAUSED -> {
                label = "已暂停 · 完成 " + completed + "/" + total;
                tone = "orange";
            }
            case ChannelOutreachPlanDO.STATUS_DO_NOT_CONTACT -> {
                label = "禁止触达";
                tone = "orange";
            }
            case ChannelOutreachPlanDO.STATUS_STOPPED_STAGE -> {
                label = "已推进 · 完成 " + completed + "/" + total;
                tone = "green";
            }
            case ChannelOutreachPlanDO.STATUS_COMPLETED_DORMANT -> {
                label = "已结束 · 完成 " + completed + "/" + total;
                tone = completed == total ? "green" : "gray";
            }
            default -> {
                if (isOverdue) {
                    label = "已逾期 · 完成 " + completed + "/" + total;
                    tone = "red";
                } else if (completed == 0) {
                    label = "待触达 · 完成 0/" + total;
                    tone = "blue";
                } else {
                    label = "第 " + currentStep + " 轮 · 完成 " + completed + "/" + total;
                    tone = "blue";
                }
            }
        }

        LocalDateTime silenceBase = plan.getLastTouchTime() != null ? plan.getLastTouchTime() : plan.getAnchorTime();
        long silenceHours = silenceBase == null ? 0 : Math.max(0, Duration.between(silenceBase, ref).toHours());

        return new ProgressView(
                plan.getId(), plan.getStatus(), label, tone,
                completed, total, currentStep, isOverdue, silenceHours,
                plan.getAnchorTime(), plan.getNextDueTime(), plan.getLastTouchTime(),
                segments
        );
    }

}
