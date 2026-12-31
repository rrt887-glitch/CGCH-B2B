package cn.iocoder.yudao.module.crm.service.customer;

import cn.iocoder.yudao.module.crm.controller.admin.customer.vo.customer.CrmCustomerPipelineStatsRespVO;
import cn.iocoder.yudao.module.crm.dal.dataobject.customer.CrmCustomerDO;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 工作台管道统计口径（scope/filtered 共用聚合逻辑）：活跃/暂缓、阶段、星标、到期、按币种金额、facets。
 */
class CrmCustomerPipelineStatsAggregationTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 31);

    private static CrmCustomerDO row(Integer stage, Boolean archived, Boolean starred, LocalDateTime next,
                                     LocalDate cleared, BigDecimal amount, String currency, String formSource) {
        CrmCustomerDO row = new CrmCustomerDO();
        row.setStage(stage);
        row.setArchived(archived);
        row.setStarred(starred);
        row.setContactNextTime(next);
        row.setRemindClearedDate(cleared);
        row.setDealAmount(amount);
        row.setDealCurrency(currency);
        row.setFormSource(formSource);
        return row;
    }

    @Test
    void 空数据返回空对象而不是null() {
        CrmCustomerPipelineStatsRespVO.Stats stats = CrmCustomerServiceImpl.aggregatePipelineStats(List.of(), TODAY);
        assertEquals(0L, stats.getTotal());
        assertEquals(0L, stats.getActiveTotal());
        assertEquals(0L, stats.getArchivedTotal());
        assertTrue(stats.getStages().isEmpty());
        assertEquals(0L, stats.getChips().getStarred());
        assertEquals(0L, stats.getChips().getDue());
        assertTrue(stats.getAmountsByStage().isEmpty());
        assertTrue(stats.getAmountsTotal().isEmpty());

        CrmCustomerPipelineStatsRespVO.Facets facets = CrmCustomerServiceImpl.buildPipelineFacets(List.of());
        assertTrue(facets.getFormSources().isEmpty());
    }

    @Test
    void 活跃与暂缓_阶段_星标_到期_按币种金额() {
        List<CrmCustomerDO> rows = new ArrayList<>();
        // 阶段1 星标 今日到期，USD 100.50
        rows.add(row(1, false, true, TODAY.atTime(9, 0), null, new BigDecimal("100.50"), "USD", "独立站"));
        // 阶段7 逾期，币种为空 → 按 USD，金额 50
        rows.add(row(7, false, false, TODAY.minusDays(2).atTime(9, 0), null, new BigDecimal("50"), null, "展会"));
        // 阶段3 今日到期但已「同日免提醒」→ 不算 due；金额 10.005 四舍五入到 10.01
        rows.add(row(3, false, false, TODAY.atTime(9, 0), TODAY, new BigDecimal("10.005"), "EUR", null));
        // 阶段1 星标 无下次联系时间
        rows.add(row(1, false, true, null, null, null, null, " 独立站 "));
        // 已暂缓：不计入活跃/阶段/星标/到期/金额
        rows.add(row(2, true, true, TODAY.minusDays(1).atTime(9, 0), null, new BigDecimal("999"), "USD", "展会"));
        // 空阶段按前端默认归到阶段1；今日到期，USD 1
        rows.add(row(null, false, false, TODAY.atTime(9, 0), null, new BigDecimal("1"), "USD", null));

        CrmCustomerPipelineStatsRespVO.Stats stats = CrmCustomerServiceImpl.aggregatePipelineStats(rows, TODAY);
        assertEquals(6L, stats.getTotal());
        assertEquals(5L, stats.getActiveTotal());
        assertEquals(1L, stats.getArchivedTotal());
        // 阶段按键数值升序输出；空阶段归到 1
        assertEquals(List.of("1", "3", "7"), new ArrayList<>(stats.getStages().keySet()));
        assertEquals(3L, stats.getStages().get("1"));
        assertEquals(1L, stats.getStages().get("3"));
        assertEquals(1L, stats.getStages().get("7"));
        // 星标只在未暂缓中统计（第 1、4 行）；已暂缓星标不计
        assertEquals(2L, stats.getChips().getStarred());
        // 到期：第 1 行（今日）、第 2 行（逾期）、第 6 行（今日）；第 3 行已免提醒、第 4 行无时间、第 5 行已暂缓均不计
        assertEquals(3L, stats.getChips().getDue());
        // 金额：仅未暂缓且 deal_amount 非空；币种为空按 USD
        assertEquals(new BigDecimal("101.5"), stats.getAmountsByStage().get("1").get("USD"));
        assertEquals(new BigDecimal("50"), stats.getAmountsByStage().get("7").get("USD"));
        assertEquals(new BigDecimal("10.01"), stats.getAmountsByStage().get("3").get("EUR"));
        assertEquals(new BigDecimal("151.5"), stats.getAmountsTotal().get("USD"));
        assertEquals(new BigDecimal("10.01"), stats.getAmountsTotal().get("EUR"));
        assertEquals(2, stats.getAmountsTotal().size());
    }

    @Test
    void 币种统一大写() {
        List<CrmCustomerDO> rows = List.of(
                row(1, false, false, null, null, new BigDecimal("10"), "cny", null),
                row(1, false, false, null, null, new BigDecimal("5.5"), " cny ", null));
        CrmCustomerPipelineStatsRespVO.Stats stats = CrmCustomerServiceImpl.aggregatePipelineStats(rows, TODAY);
        assertEquals(new BigDecimal("15.5"), stats.getAmountsTotal().get("CNY"));
    }

    @Test
    void facets取scope去重并稳定排序() {
        List<CrmCustomerDO> rows = new ArrayList<>();
        rows.add(row(1, false, false, null, null, null, null, " 展会 "));
        rows.add(row(1, false, false, null, null, null, null, "独立站"));
        rows.add(row(1, true, false, null, null, null, null, "展会"));
        rows.add(row(1, false, false, null, null, null, null, "   "));
        rows.add(row(1, false, false, null, null, null, null, null));
        CrmCustomerPipelineStatsRespVO.Facets facets = CrmCustomerServiceImpl.buildPipelineFacets(rows);
        // 去重、去空白；按字符串自然序稳定排序；已暂缓客户也参与 facets（scope 口径）
        assertEquals(List.of("展会", "独立站"), facets.getFormSources());
        assertTrue(facets.getFormSources().stream().noneMatch(String::isBlank));
    }

    @Test
    void facets最多80个() {
        List<CrmCustomerDO> rows = new ArrayList<>();
        for (int i = 0; i < 90; i++) {
            rows.add(row(1, false, false, null, null, null, null, String.format("来源%03d", i)));
        }
        CrmCustomerPipelineStatsRespVO.Facets facets = CrmCustomerServiceImpl.buildPipelineFacets(rows);
        assertEquals(80, facets.getFormSources().size());
        List<String> sorted = new ArrayList<>(facets.getFormSources());
        List<String> copy = new ArrayList<>(sorted);
        copy.sort(String::compareTo);
        assertEquals(copy, sorted);
        assertEquals("来源000", facets.getFormSources().get(0));
        assertEquals("来源079", facets.getFormSources().get(79));
    }

}
