package cn.iocoder.yudao.module.channel.service.outreach;

import cn.iocoder.yudao.module.channel.dal.dataobject.outreach.ChannelOutreachPlanDO;
import cn.iocoder.yudao.module.channel.dal.dataobject.outreach.ChannelOutreachTaskDO;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 智能触达核心规则纯单测（覆盖验收清单 03/04/06/08）：
 * 1. 动态变量渲染与禁止未替换占位符
 * 2. 自动回执过滤
 * 3. 手动提醒优先于系统节点日期
 * 4. 统一七段进度条颜色与文案（含跳过节点不计完成、逾期 24h 变红）
 */
class OutreachEngineTest {

    @Test
    void 动态变量替换且绝不残留占位符() {
        String tpl = "Hi {customerName}, thanks for your inquiry on {product} from {source}.";
        String rendered = OutreachTemplateRenderer.render(tpl, Map.of(
                "customerName", "John",
                "product", "Cycling Glasses"
        ));
        assertFalse(OutreachTemplateRenderer.hasUnresolvedPlaceholder(rendered));
        assertTrue(rendered.contains("John"));
        assertTrue(rendered.contains("Cycling Glasses"));
    }

    @Test
    void 自动回执不判定为有效回复() {
        assertTrue(OutreachTemplateRenderer.isAutoReply("Out of Office: Re: Quote", "I am on vacation"));
        assertTrue(OutreachTemplateRenderer.isAutoReply("自动回复", "您好，我现在休假中"));
        assertFalse(OutreachTemplateRenderer.isAutoReply("Re: Cycling Glasses", "Thanks, please send MOQ for 500 pcs"));
    }

    @Test
    void 手动日期晚于系统日期时仍优先展示手动日期() {
        LocalDateTime now = LocalDateTime.of(2026, 12, 18, 10, 0);
        LocalDateTime systemDue = LocalDateTime.of(2026, 12, 20, 10, 0);
        LocalDateTime manualDue = LocalDateTime.of(2026, 12, 25, 10, 0);
        var view = OutreachTemplateRenderer.resolveEffectiveReminder(manualDue, systemDue, now);
        assertEquals("manual", view.source());
        assertEquals(manualDue, view.primaryTime());
        assertEquals(systemDue, view.deferredSystemTime());
        assertFalse(view.overdue());
    }

    @Test
    void 七段进度条严格区分已完成逾期与跳过节点() {
        LocalDateTime now = LocalDateTime.of(2026, 12, 10, 12, 0);
        ChannelOutreachPlanDO plan = ChannelOutreachPlanDO.builder()
                .id(1L).status(ChannelOutreachPlanDO.STATUS_ACTIVE).totalSteps(7)
                .anchorTime(LocalDateTime.of(2026, 12, 1, 10, 0)).build();
        List<ChannelOutreachTaskDO> tasks = List.of(
                ChannelOutreachTaskDO.builder().id(11L).stepNo(1).status(ChannelOutreachTaskDO.STATUS_SENT)
                        .dueTime(LocalDateTime.of(2026, 12, 2, 10, 0)).build(),
                ChannelOutreachTaskDO.builder().id(12L).stepNo(2).status(ChannelOutreachTaskDO.STATUS_SKIPPED)
                        .dueTime(LocalDateTime.of(2026, 12, 4, 10, 0)).build(),
                ChannelOutreachTaskDO.builder().id(13L).stepNo(3).status(ChannelOutreachTaskDO.STATUS_PENDING)
                        .dueTime(LocalDateTime.of(2026, 12, 8, 10, 0)).build()
        );
        var progress = OutreachTemplateRenderer.buildProgress(plan, tasks, now);
        assertNotNull(progress);
        assertEquals(1, progress.completedSteps()); // skipped 不计入完成
        assertTrue(progress.overdue()); // 12-08 10:00 + 24h < 12-10 12:00
        assertEquals("已逾期 · 完成 1/7", progress.label());
        assertEquals("green", progress.segments().get(0).color());
        assertEquals("gray", progress.segments().get(1).color()); // 跳过保持灰色
        assertEquals("red", progress.segments().get(2).color()); // 当前逾期变红
    }

    @Test
    void 客户回复后三处均显示已回复完成2_7且仅前两段绿色() {
        ChannelOutreachPlanDO plan = ChannelOutreachPlanDO.builder()
                .id(2L).status(ChannelOutreachPlanDO.STATUS_REPLIED).totalSteps(7).build();
        List<ChannelOutreachTaskDO> tasks = List.of(
                ChannelOutreachTaskDO.builder().id(21L).stepNo(1).status(ChannelOutreachTaskDO.STATUS_SENT).build(),
                ChannelOutreachTaskDO.builder().id(22L).stepNo(2).status(ChannelOutreachTaskDO.STATUS_SENT).build(),
                ChannelOutreachTaskDO.builder().id(23L).stepNo(3).status(ChannelOutreachTaskDO.STATUS_CANCELLED).build()
        );
        var progress = OutreachTemplateRenderer.buildProgress(plan, tasks, LocalDateTime.now());
        assertEquals("已回复 · 完成 2/7", progress.label());
        assertEquals("green", progress.segments().get(0).color());
        assertEquals("green", progress.segments().get(1).color());
        assertEquals("gray", progress.segments().get(2).color());
    }
}
