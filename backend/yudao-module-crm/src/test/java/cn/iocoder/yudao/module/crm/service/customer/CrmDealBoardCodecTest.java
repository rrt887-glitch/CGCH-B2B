package cn.iocoder.yudao.module.crm.service.customer;

import cn.iocoder.yudao.module.crm.dal.dataobject.customer.CrmCustomerDO;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 商务黑板派生列解析：与前端 deal-meta.ts parseDealBoard / analyzeCustomerHealth 口径对齐。
 */
class CrmDealBoardCodecTest {

    private static void assertAmount(String expected, BigDecimal actual) {
        assertNotNull(actual, "金额不应为空");
        assertEquals(0, new BigDecimal(expected).compareTo(actual), "金额不一致: " + actual);
    }

    @Test
    void 无商务黑板时返回空派生信息() {
        for (String remark : new String[]{null, "", "普通备注", "[AI初筛报告] 结论:询盘 | 分类:正常", "需求：吹风机，数量 500 pcs"}) {
            CrmDealBoardCodec.Board board = CrmDealBoardCodec.parse(remark);
            assertFalse(board.archived(), "remark=" + remark);
            assertNull(board.archivedReason(), "remark=" + remark);
            assertNull(board.remindClearedDate(), "remark=" + remark);
            assertNull(board.dealAmount(), "remark=" + remark);
            assertNull(board.dealCurrency(), "remark=" + remark);
        }
    }

    @Test
    void 预估带币种() {
        CrmDealBoardCodec.Board board = CrmDealBoardCodec.parse("[商务黑板] 预估:USD 1234.5 | 产品:生发帽 | 报价:FOB 12.5");
        assertAmount("1234.5", board.dealAmount());
        assertEquals("USD", board.dealCurrency());
        assertFalse(board.archived());
        assertNull(board.archivedReason());
        assertNull(board.remindClearedDate());
    }

    @Test
    void 金额别名与币种字段() {
        // 金额 = 预估的别名；币种单独给出；前缀大小写不敏感
        CrmDealBoardCodec.Board board = CrmDealBoardCodec.parse("[商务黑板] 币种:cny | 金额:99.9 | 产品:面罩");
        assertAmount("99.9", board.dealAmount());
        assertEquals("CNY", board.dealCurrency());

        CrmDealBoardCodec.Board byPrefix = CrmDealBoardCodec.parse("[商务黑板] 预估:eur 12.00");
        assertAmount("12.00", byPrefix.dealAmount());
        assertEquals("EUR", byPrefix.dealCurrency());

        // 仅币种：金额为空
        CrmDealBoardCodec.Board currencyOnly = CrmDealBoardCodec.parse("[商务黑板] 币种:GBP");
        assertNull(currencyOnly.dealAmount());
        assertEquals("GBP", currencyOnly.dealCurrency());
    }

    @Test
    void 归档暂缓原因() {
        CrmDealBoardCodec.Board board = CrmDealBoardCodec.parse("[商务黑板] 归档:暂缓(价格高) | 免提醒:2026-12-31");
        assertTrue(board.archived());
        assertEquals("价格高", board.archivedReason());
        assertEquals(LocalDate.of(2026, 12, 31), board.remindClearedDate());
    }

    @Test
    void 归档为1或true() {
        CrmDealBoardCodec.Board one = CrmDealBoardCodec.parse("[商务黑板] 归档:1");
        assertTrue(one.archived());
        assertNull(one.archivedReason());

        CrmDealBoardCodec.Board tru = CrmDealBoardCodec.parse("[商务黑板] 归档:true");
        assertTrue(tru.archived());

        CrmDealBoardCodec.Board shou = CrmDealBoardCodec.parse("[商务黑板] 归档:暂缓");
        assertTrue(shou.archived());
        assertNull(shou.archivedReason());

        // 0 / 其它值不算归档
        assertFalse(CrmDealBoardCodec.parse("[商务黑板] 归档:0").archived());
        assertFalse(CrmDealBoardCodec.parse("[商务黑板] 归档:false").archived());
        assertFalse(CrmDealBoardCodec.parse("[商务黑板] 归档:").archived());
    }

    @Test
    void 原因字段单独给出() {
        CrmDealBoardCodec.Board board = CrmDealBoardCodec.parse("[商务黑板] 原因:预算不足 | 产品:面罩");
        assertFalse(board.archived());
        assertEquals("预算不足", board.archivedReason());
    }

    @Test
    void 免提醒严格日期() {
        CrmDealBoardCodec.Board board = CrmDealBoardCodec.parse("[商务黑板] 免提醒:2026-12-31");
        assertEquals(LocalDate.of(2026, 12, 31), board.remindClearedDate());
        assertNull(board.dealAmount());
    }

    @Test
    void 多行备注与黑板() {
        String remark = "[AI初筛报告] 结论:询盘 | 分类:正常\n"
                + "[商务黑板] 预估:EUR 500 | 产品:xxx | 归档:暂缓(交期太长) | 免提醒:2026-12-31\n"
                + "[同企防撞单] 域名 acme.example 已存在客户\n"
                + "由WhatsApp自动建档\n需求：吹风机，数量 500 pcs";
        CrmDealBoardCodec.Board board = CrmDealBoardCodec.parse(remark);
        assertAmount("500", board.dealAmount());
        assertEquals("EUR", board.dealCurrency());
        assertTrue(board.archived());
        assertEquals("交期太长", board.archivedReason());
        assertEquals(LocalDate.of(2026, 12, 31), board.remindClearedDate());
    }

    @Test
    void 非法金额与日期被忽略不抛错() {
        // 金额非数字：忽略金额；预估里写了 USD 前缀时币种仍可识别（与前端一致）
        CrmDealBoardCodec.Board badText = CrmDealBoardCodec.parse("[商务黑板] 预估:abc | 免提醒:2026-13-40");
        assertNull(badText.dealAmount());
        assertNull(badText.dealCurrency());
        assertNull(badText.remindClearedDate());

        CrmDealBoardCodec.Board badNumber = CrmDealBoardCodec.parse("[商务黑板] 预估:USD 1.2.3");
        assertNull(badNumber.dealAmount());
        assertEquals("USD", badNumber.dealCurrency());

        // 不支持的币种：忽略（不落币种、不落金额）
        CrmDealBoardCodec.Board badCurrency = CrmDealBoardCodec.parse("[商务黑板] 预估:JPY 100 | 币种:JPY");
        assertNull(badCurrency.dealAmount());
        assertNull(badCurrency.dealCurrency());

        // 免提醒只接受严格 YYYY-MM-DD；带时间/非两位月日/非法日期都忽略
        assertNull(CrmDealBoardCodec.parse("[商务黑板] 免提醒:2026-12-31T00:00:00").remindClearedDate());
        assertNull(CrmDealBoardCodec.parse("[商务黑板] 免提醒:2026-2-3").remindClearedDate());
        assertNull(CrmDealBoardCodec.parse("[商务黑板] 免提醒:2026-02-30").remindClearedDate());
        assertNull(CrmDealBoardCodec.parse("[商务黑板] 免提醒:not-a-date").remindClearedDate());

        // 超出 decimal(18,2) 的金额忽略
        assertNull(CrmDealBoardCodec.parse("[商务黑板] 预估:USD 99999999999999999999").dealAmount());

        // 无效归档值不置归档
        assertFalse(CrmDealBoardCodec.parse("[商务黑板] 归档:随便").archived());
    }

    @Test
    void 实际样本() {
        String remark = "[商务黑板] 预估:USD 1234.5 | 产品:xxx | 归档:暂缓(价格高) | 免提醒:2026-12-31";
        CrmDealBoardCodec.Board board = CrmDealBoardCodec.parse(remark);
        assertAmount("1234.5", board.dealAmount());
        assertEquals("USD", board.dealCurrency());
        assertTrue(board.archived());
        assertEquals("价格高", board.archivedReason());
        assertEquals(LocalDate.of(2026, 12, 31), board.remindClearedDate());
    }

    @Test
    void 多条黑板行按出现顺序后写覆盖() {
        CrmDealBoardCodec.Board board = CrmDealBoardCodec.parse(
                "[商务黑板] 预估:USD 100 | 产品:A\n[商务黑板] 预估:EUR 200 | 归档:1");
        assertAmount("200", board.dealAmount());
        assertEquals("EUR", board.dealCurrency());
        assertTrue(board.archived());
    }

    @Test
    void applyTo写入实体并在备注清空时重置旧列() {
        CrmCustomerDO customer = new CrmCustomerDO()
                .setRemark("[商务黑板] 预估:USD 1234.5 | 归档:暂缓(价格高) | 免提醒:2026-12-31");
        CrmDealBoardCodec.applyTo(customer);
        assertTrue(customer.getArchived());
        assertEquals("价格高", customer.getArchivedReason());
        assertEquals(LocalDate.of(2026, 12, 31), customer.getRemindClearedDate());
        assertAmount("1234.5", customer.getDealAmount());
        assertEquals("USD", customer.getDealCurrency());

        // 清空 remark / 黑板字段消失：必须重置旧列（不能只靠 updateById 忽略 null）
        customer.setRemark("只剩普通备注");
        CrmDealBoardCodec.applyTo(customer);
        assertFalse(customer.getArchived());
        assertNull(customer.getArchivedReason());
        assertNull(customer.getRemindClearedDate());
        assertNull(customer.getDealAmount());
        assertNull(customer.getDealCurrency());

        customer.setRemark(null);
        CrmDealBoardCodec.applyTo(customer);
        assertFalse(customer.getArchived());
        assertNull(customer.getDealAmount());
    }

}
