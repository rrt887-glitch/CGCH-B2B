package cn.iocoder.yudao.module.channel.job;

import cn.iocoder.yudao.module.channel.service.outreach.ChannelOutreachService;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 智能触达定时兜底（间隔 cgch.outreach.tick-ms，默认 10 分钟）：
 * 1) 给「首轮已回复、客户之后一直没回」的新询盘/明确需求客户补建 7 轮计划（发送成功的事件监听是主路径，这里兜底 + 补齐存量，
 *    已过期节点会跳过、不集中补发）；
 * 2) 给有到期/逾期触达待办的负责人发一次站内通知（每天每人最多一条），不用自己天天翻看板。
 */
@Component
@Slf4j
public class ChannelOutreachScheduler {

    @Resource
    private ChannelOutreachService channelOutreachService;

    @Scheduled(initialDelayString = "${cgch.outreach.tick-ms:600000}", fixedDelayString = "${cgch.outreach.tick-ms:600000}")
    public void run() {
        try {
            int created = channelOutreachService.ensurePlansForAllTenants();
            if (created > 0) {
                log.info("[run][智能触达兜底补建计划 {} 个]", created);
            }
        } catch (Exception e) {
            log.warn("[run][智能触达兜底补建计划失败] {}", e.getMessage());
        }
        try {
            int migrated = channelOutreachService.migrateLegacyWindowPlansForAllTenants();
            if (migrated > 0) {
                log.info("[run][旧 7 轮受限渠道计划迁移为窗口内提醒 {} 个]", migrated);
            }
        } catch (Exception e) {
            log.warn("[run][迁移旧受限渠道计划失败] {}", e.getMessage());
        }
        try {
            int closed = channelOutreachService.expireClosedWindowRemindersForAllTenants();
            if (closed > 0) {
                log.info("[run][收尾窗口已关闭的渠道提醒 {} 个]", closed);
            }
        } catch (Exception e) {
            log.warn("[run][收尾窗口已关闭的渠道提醒失败] {}", e.getMessage());
        }
        try {
            channelOutreachService.notifyDueTasks();
        } catch (Exception e) {
            log.warn("[run][智能触达到期通知失败] {}", e.getMessage());
        }
    }
}
