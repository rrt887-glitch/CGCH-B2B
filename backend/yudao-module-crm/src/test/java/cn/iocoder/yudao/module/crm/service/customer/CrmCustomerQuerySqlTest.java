package cn.iocoder.yudao.module.crm.service.customer;

import cn.iocoder.yudao.framework.common.pojo.PageResult;
import cn.iocoder.yudao.framework.common.biz.system.permission.PermissionCommonApi;
import cn.iocoder.yudao.framework.mybatis.core.query.MPJLambdaWrapperX;
import cn.iocoder.yudao.framework.test.core.ut.BaseDbUnitTest;
import cn.iocoder.yudao.module.crm.controller.admin.customer.vo.customer.CrmCustomerDuplicateCheckReqVO;
import cn.iocoder.yudao.module.crm.controller.admin.customer.vo.customer.CrmCustomerPageReqVO;
import cn.iocoder.yudao.module.crm.dal.dataobject.customer.CrmCustomerDO;
import cn.iocoder.yudao.module.crm.dal.mysql.customer.CrmCustomerMapper;
import cn.iocoder.yudao.module.system.api.user.AdminUserApi;
import cn.iocoder.yudao.module.system.api.user.dto.AdminUserRespDTO;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import jakarta.annotation.Resource;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

/**
 * 用 H2（MySQL 模式）跑通客户工作台列表/统计共用的 SQL 条件构造：
 * priority 的 CASE 排序 + 分页 count、followDue、archived、keyword OR 组、派生列显式回写。
 */
@TestPropertySource(properties =
        "spring.sql.init.schema-locations=classpath:/sql/crm-customer-query-test-schema.sql")
class CrmCustomerQuerySqlTest extends BaseDbUnitTest {

    @Resource
    private CrmCustomerMapper customerMapper;

    /** 让 sceneType 不传时的权限判断走「非管理员 → 只看自己」分支 */
    @MockitoBean
    private PermissionCommonApi permissionCommonApi;
    /** 关键词按负责人昵称解析时使用；测试里查不到即可（不应影响客户字段匹配） */
    @MockitoBean
    private AdminUserApi adminUserApi;

    private Long insertRow(String name, Long ownerUserId, Integer stage, Boolean archived, Boolean starred,
                           LocalDateTime contactNextTime, LocalDate clearedDate,
                           BigDecimal dealAmount, String dealCurrency,
                           String remark, LocalDateTime updateTime) {
        CrmCustomerDO customer = new CrmCustomerDO();
        customer.setName(name);
        customer.setOwnerUserId(ownerUserId);
        customer.setStage(stage);
        customer.setArchived(archived);
        customer.setStarred(starred);
        customer.setContactNextTime(contactNextTime);
        customer.setRemindClearedDate(clearedDate);
        customer.setDealAmount(dealAmount);
        customer.setDealCurrency(dealCurrency);
        customer.setRemark(remark);
        customer.setCreateTime(updateTime);
        customer.setUpdateTime(updateTime);
        customerMapper.insert(customer);
        return customer.getId();
    }

    private void prepareRows() {
        LocalDate today = LocalDate.now();
        // 逾期 + 星标：优先级 120
        insertRow("Overdue", 1L, 2, false, true, today.minusDays(1).atTime(10, 0), null,
                new BigDecimal("100.50"), "USD", "逾期客户", LocalDateTime.of(2026, 1, 1, 10, 0));
        // 今日到期：优先级 50
        insertRow("DueToday", 1L, 3, false, false, today.atTime(9, 0), null,
                new BigDecimal("200"), "CNY", "今日到期", LocalDateTime.of(2026, 1, 2, 10, 0));
        // 已暂缓 + 星标：优先级 20（星标仍计分，与旧前端一致）
        insertRow("ArchivedStar", 1L, 1, true, true, today.minusDays(2).atTime(10, 0), null,
                new BigDecimal("300"), "USD", "[商务黑板] 归档:1", LocalDateTime.of(2026, 1, 3, 10, 0));
        // 同日已免提醒：不算到期，优先级 0
        insertRow("ClearedToday", 1L, 4, false, false, today.atTime(9, 0), today,
                null, null, "[商务黑板] 免提醒:" + today, LocalDateTime.of(2026, 1, 4, 10, 0));
        // 其他负责人：sceneType=1 时看不到
        insertRow("OtherOwner", 2L, 1, false, true, today.minusDays(1).atTime(10, 0), null,
                null, null, "别人的客户", LocalDateTime.of(2026, 1, 5, 10, 0));
    }

    private static List<String> names(PageResult<CrmCustomerDO> page) {
        return page.getList().stream().map(CrmCustomerDO::getName).toList();
    }

    private static List<String> namesOf(List<CrmCustomerDO> list) {
        return list.stream().map(CrmCustomerDO::getName).toList();
    }

    @Test
    void priority排序_分页count与id兜底都可用() {
        prepareRows();
        CrmCustomerPageReqVO req = new CrmCustomerPageReqVO();
        req.setSceneType(1);
        req.setSort(CrmCustomerQueryBuilder.SORT_PRIORITY);
        req.setPageNo(1);
        req.setPageSize(2);

        PageResult<CrmCustomerDO> page1 = customerMapper.selectPage(req, 1L);
        assertEquals(4L, page1.getTotal(), "COUNT 应剔除其他负责人；CASE 排序不应影响 count SQL");
        assertEquals(List.of("Overdue", "DueToday"), names(page1));

        req.setPageNo(2);
        PageResult<CrmCustomerDO> page2 = customerMapper.selectPage(req, 1L);
        assertEquals(4L, page2.getTotal());
        assertEquals(List.of("ArchivedStar", "ClearedToday"), names(page2));
    }

    @Test
    void archived过滤与followDue() {
        prepareRows();
        CrmCustomerPageReqVO archived = new CrmCustomerPageReqVO();
        archived.setSceneType(1);
        archived.setArchived(true);
        archived.setPageSize(50);
        PageResult<CrmCustomerDO> archivedPage = customerMapper.selectPage(archived, 1L);
        assertEquals(1L, archivedPage.getTotal());
        assertEquals(List.of("ArchivedStar"), names(archivedPage));

        CrmCustomerPageReqVO active = new CrmCustomerPageReqVO();
        active.setSceneType(1);
        active.setArchived(false);
        active.setPageSize(50);
        assertEquals(3L, customerMapper.selectPage(active, 1L).getTotal());

        CrmCustomerPageReqVO due = new CrmCustomerPageReqVO();
        due.setSceneType(1);
        due.setFollowDue(true);
        due.setSort(CrmCustomerQueryBuilder.SORT_PRIORITY);
        due.setPageSize(50);
        PageResult<CrmCustomerDO> duePage = customerMapper.selectPage(due, 1L);
        assertEquals(2L, duePage.getTotal(), "只应有 逾期 + 今日到期；已暂缓与同日已免提醒不算");
        assertEquals(List.of("Overdue", "DueToday"), names(duePage));
    }

    @Test
    void 默认更新时间倒序且同时间按id倒序兜底() {
        LocalDateTime same = LocalDateTime.of(2026, 2, 1, 10, 0);
        insertRow("A", 1L, 1, false, false, null, null, null, null, "a", same);
        insertRow("B", 1L, 1, false, false, null, null, null, null, "b", same);
        insertRow("C", 1L, 1, false, false, null, null, null, null, "c", same.plusDays(1));

        CrmCustomerPageReqVO req = new CrmCustomerPageReqVO();
        req.setSceneType(1);
        req.setPageNo(1);
        req.setPageSize(10);
        PageResult<CrmCustomerDO> page = customerMapper.selectPage(req, 1L);
        assertEquals(3L, page.getTotal());
        // C 更新时间最新；A、B 同一时间，B 的 id 更大排前
        assertEquals(List.of("C", "B", "A"), names(page));

        // createTimeDesc：A/B 创建时间早于 C，且 A、B 同时间按 id 倒序
        req.setSort(CrmCustomerQueryBuilder.SORT_CREATE_TIME_DESC);
        assertEquals(List.of("C", "B", "A"), names(customerMapper.selectPage(req, 1L)));
    }

    @Test
    void keyword跨字段模糊与负责人昵称解析失败不影响查询() {
        insertRow("Alpha", 1L, 1, false, false, null, null, null, null, "普通备注", LocalDateTime.of(2026, 1, 1, 10, 0));
        insertRow("Beta", 1L, 1, false, false, null, null, null, null, "remark 含 needle 关键词", LocalDateTime.of(2026, 1, 2, 10, 0));
        // H2 的 LIKE 区分大小写；生产 MySQL 使用 utf8mb4_unicode_ci（不区分大小写）。这里统一用小写命中
        insertRow("needle Co", 1L, 1, false, false, null, null, null, null, "x", LocalDateTime.of(2026, 1, 3, 10, 0));

        CrmCustomerPageReqVO req = new CrmCustomerPageReqVO();
        req.setSceneType(1);
        req.setKeyword("needle");
        req.setPageSize(50);
        PageResult<CrmCustomerDO> page = customerMapper.selectPage(req, 1L);
        assertEquals(2L, page.getTotal());
        assertEquals(List.of("needle Co", "Beta"), names(page));

        // 负责人昵称：通过 AdminUserApi 解析成 ownerUserId 列表后 OR 进关键词条件
        insertRow("OwnerNickMatch", 1L, 1, false, false, null, null, null, null, "no keyword", LocalDateTime.of(2026, 1, 4, 10, 0));
        AdminUserRespDTO owner = new AdminUserRespDTO();
        owner.setId(1L);
        owner.setNickname("alice");
        when(adminUserApi.getUserListByNickname("alice")).thenReturn(List.of(owner));
        req.setKeyword("alice");
        PageResult<CrmCustomerDO> ownerPage = customerMapper.selectPage(req, 1L);
        // 该负责人（owner=1）名下全部客户都命中；这些客户文本字段均不含 alice，证明走的是 owner OR 分支
        assertEquals(4L, ownerPage.getTotal());
        assertEquals(List.of("OwnerNickMatch", "needle Co", "Beta", "Alpha"), names(ownerPage));
    }

    @Test
    void stage为1时同时兼容历史stage为空的行() {
        LocalDateTime base = LocalDateTime.of(2026, 4, 1, 10, 0);
        Long nullStageId = insertRow("StageNull", 1L, 1, false, false, null, null, null, null, "x", base);
        // 表默认 stage=1，这里显式造一条历史 stage IS NULL 的行
        customerMapper.update(null, new LambdaUpdateWrapper<CrmCustomerDO>()
                .eq(CrmCustomerDO::getId, nullStageId).set(CrmCustomerDO::getStage, null));
        insertRow("StageOne", 1L, 1, false, false, null, null, null, null, "x", base.plusMinutes(1));
        insertRow("StageTwo", 1L, 2, false, false, null, null, null, null, "x", base.plusMinutes(2));

        CrmCustomerPageReqVO req = new CrmCustomerPageReqVO();
        req.setSceneType(1);
        req.setArchived(false);
        req.setStage(1);
        req.setPageSize(50);
        // 按更新时间倒序：StageOne 在前；stage=null 的历史客户按「1 新询盘」一起返回
        assertEquals(List.of("StageOne", "StageNull"), names(customerMapper.selectPage(req, 1L)));

        req.setStage(2);
        assertEquals(List.of("StageTwo"), names(customerMapper.selectPage(req, 1L)));

        // 其它筛选也带 stage=1（如看板列）时同样兼容 null
        req.setStage(1);
        req.setStarred(false);
        assertEquals(2L, customerMapper.selectPage(req, 1L).getTotal());
    }

    @Test
    void 统计查询只选需要的列并能正确映射派生列() {
        prepareRows();
        MPJLambdaWrapperX<CrmCustomerDO> query = CrmCustomerQueryBuilder.buildNonPoolScopeQuery(1L, 1);
        query.select(CrmCustomerDO::getStage, CrmCustomerDO::getArchived, CrmCustomerDO::getStarred,
                CrmCustomerDO::getContactNextTime, CrmCustomerDO::getRemindClearedDate,
                CrmCustomerDO::getDealAmount, CrmCustomerDO::getDealCurrency, CrmCustomerDO::getFormSource);
        List<CrmCustomerDO> rows = customerMapper.selectJoinList(CrmCustomerDO.class, query);
        assertEquals(4, rows.size());
        // 注意：这里没有 select name，说明 select 列表按需裁剪后只映射选中的列
        CrmCustomerDO archived = rows.stream().filter(r -> Boolean.TRUE.equals(r.getArchived())).findFirst().orElseThrow();
        assertTrue(Boolean.TRUE.equals(archived.getArchived()));
        assertEquals(new BigDecimal("300.00"), archived.getDealAmount());
        assertEquals("USD", archived.getDealCurrency());
        CrmCustomerDO cleared = rows.stream().filter(r -> Boolean.TRUE.equals(r.getArchived()) == Boolean.FALSE
                && r.getRemindClearedDate() != null).findFirst().orElseThrow();
        assertEquals(LocalDate.now(), cleared.getRemindClearedDate());
    }

    @Test
    void 派生列显式回写_清空时重置为false与null() {
        Long id = insertRow("Board", 1L, 2, true, true,
                LocalDateTime.now(), LocalDate.now().plusDays(1), new BigDecimal("88.00"), "EUR",
                "[商务黑板] 预估:EUR 88 | 归档:暂缓(价格高) | 免提醒:" + LocalDate.now().plusDays(1),
                LocalDateTime.of(2026, 1, 1, 10, 0));
        // 清空 remark：旧列必须被显式重置（不能依赖 updateById 的 null 忽略）
        customerMapper.syncDealBoardColumns(id, "");
        CrmCustomerDO afterClear = customerMapper.selectById(id);
        assertFalse(Boolean.TRUE.equals(afterClear.getArchived()));
        assertNull(afterClear.getArchivedReason());
        assertNull(afterClear.getRemindClearedDate());
        assertNull(afterClear.getDealAmount());
        assertNull(afterClear.getDealCurrency());
        // 派生列同步不应改写 update_time（生产表有 ON UPDATE CURRENT_TIMESTAMP，已显式 update_time = update_time）
        assertEquals(LocalDateTime.of(2026, 1, 1, 10, 0), afterClear.getUpdateTime());

        // 重新写入黑板：派生列同步
        customerMapper.syncDealBoardColumns(id,
                "[商务黑板] 预估:USD 1234.5 | 归档:暂缓(价格高) | 免提醒:2026-12-31");
        CrmCustomerDO afterSync = customerMapper.selectById(id);
        assertTrue(Boolean.TRUE.equals(afterSync.getArchived()));
        assertEquals("价格高", afterSync.getArchivedReason());
        assertEquals(LocalDate.of(2026, 12, 31), afterSync.getRemindClearedDate());
        assertEquals(new BigDecimal("1234.50"), afterSync.getDealAmount());
        assertEquals("USD", afterSync.getDealCurrency());
        assertEquals(LocalDateTime.of(2026, 1, 1, 10, 0), afterSync.getUpdateTime());
    }

    @Test
    void 查重提示_邮箱忽略大小写_电话数字_名称公司精确_最多3条并排除自己() {
        LocalDateTime base = LocalDateTime.of(2026, 3, 1, 10, 0);
        Long a = insertRow("DupA", 1L, 1, false, false, null, null, null, null, "x", base);
        customerMapper.update(null, new LambdaUpdateWrapper<CrmCustomerDO>().eq(CrmCustomerDO::getId, a)
                .set(CrmCustomerDO::getEmail, "John@Acme.com")
                .set(CrmCustomerDO::getCompanyName, "Acme LLC")
                .set(CrmCustomerDO::getTelephone, "+1 (415) 555-0100"));
        Long b = insertRow("DupB", 1L, 1, false, false, null, null, null, null, "x", base.plusMinutes(1));
        customerMapper.update(null, new LambdaUpdateWrapper<CrmCustomerDO>().eq(CrmCustomerDO::getId, b)
                .set(CrmCustomerDO::getEmail, "other@example.com")
                .set(CrmCustomerDO::getTelephone, "1-415-555-0100"));
        Long c = insertRow("DupC", 1L, 1, false, false, null, null, null, null, "x", base.plusMinutes(2));
        customerMapper.update(null, new LambdaUpdateWrapper<CrmCustomerDO>().eq(CrmCustomerDO::getId, c)
                .set(CrmCustomerDO::getTelephone, "14155550100"));
        Long d = insertRow("DupD", 1L, 1, false, false, null, null, null, null, "x", base.plusMinutes(3));
        customerMapper.update(null, new LambdaUpdateWrapper<CrmCustomerDO>().eq(CrmCustomerDO::getId, d)
                .set(CrmCustomerDO::getTelephone, "+1 415 555 0100"));
        Long otherOwner = insertRow("OtherOwnerDup", 2L, 1, false, false, null, null, null, null, "x", base.plusMinutes(4));
        customerMapper.update(null, new LambdaUpdateWrapper<CrmCustomerDO>().eq(CrmCustomerDO::getId, otherOwner)
                .set(CrmCustomerDO::getEmail, "john@acme.com")
                .set(CrmCustomerDO::getTelephone, "14155550100"));

        // 1) 邮箱忽略大小写精确：只命中 DupA，且不命中其他负责人
        CrmCustomerDuplicateCheckReqVO emailReq = new CrmCustomerDuplicateCheckReqVO();
        emailReq.setEmail("  john@acme.com ");
        List<CrmCustomerDO> emailHits = customerMapper.selectJoinList(CrmCustomerDO.class,
                CrmCustomerQueryBuilder.buildDuplicateQuery(emailReq, 1L));
        assertEquals(1, emailHits.size());
        assertEquals(List.of("DupA"), namesOf(emailHits));
        assertEquals("John@Acme.com", emailHits.get(0).getEmail());

        // 2) whatsapp 去非数字后与电话字段数字匹配：DupA/B/C/D 共 4 条 → 最多 3 条（按更新时间倒序）
        CrmCustomerDuplicateCheckReqVO waReq = new CrmCustomerDuplicateCheckReqVO();
        waReq.setWhatsapp("+1 (415) 555-0100");
        List<CrmCustomerDO> waHits = customerMapper.selectJoinList(CrmCustomerDO.class,
                CrmCustomerQueryBuilder.buildDuplicateQuery(waReq, 1L));
        assertEquals(List.of("DupD", "DupC", "DupB"), namesOf(waHits));

        // 3) excludeId 排除当前客户
        waReq.setExcludeId(d);
        List<CrmCustomerDO> waHitsExcluded = customerMapper.selectJoinList(CrmCustomerDO.class,
                CrmCustomerQueryBuilder.buildDuplicateQuery(waReq, 1L));
        assertEquals(List.of("DupC", "DupB", "DupA"), namesOf(waHitsExcluded));

        // 3.1) 多个条件同时传（email apply + whatsapp apply 同一条 SQL）：A/B/C/D 都命中，仍最多 3 条
        CrmCustomerDuplicateCheckReqVO combinedReq = new CrmCustomerDuplicateCheckReqVO();
        combinedReq.setEmail("john@acme.com");
        combinedReq.setWhatsapp("+14155550100");
        combinedReq.setCompanyName("Acme LLC");
        assertEquals(List.of("DupD", "DupC", "DupB"), namesOf(customerMapper.selectJoinList(CrmCustomerDO.class,
                CrmCustomerQueryBuilder.buildDuplicateQuery(combinedReq, 1L))));

        // 4) name 精确（不是模糊）
        CrmCustomerDuplicateCheckReqVO nameReq = new CrmCustomerDuplicateCheckReqVO();
        nameReq.setName("DupA");
        assertEquals(List.of("DupA"), namesOf(customerMapper.selectJoinList(CrmCustomerDO.class,
                CrmCustomerQueryBuilder.buildDuplicateQuery(nameReq, 1L))));
        nameReq.setName("Dup");
        assertTrue(customerMapper.selectJoinList(CrmCustomerDO.class,
                CrmCustomerQueryBuilder.buildDuplicateQuery(nameReq, 1L)).isEmpty());

        // 5) companyName 精确
        CrmCustomerDuplicateCheckReqVO companyReq = new CrmCustomerDuplicateCheckReqVO();
        companyReq.setCompanyName("Acme LLC");
        assertEquals(List.of("DupA"), namesOf(customerMapper.selectJoinList(CrmCustomerDO.class,
                CrmCustomerQueryBuilder.buildDuplicateQuery(companyReq, 1L))));
        companyReq.setCompanyName("Acme");
        assertTrue(customerMapper.selectJoinList(CrmCustomerDO.class,
                CrmCustomerQueryBuilder.buildDuplicateQuery(companyReq, 1L)).isEmpty());

        // 6) 空条件返回空结果，不会退化成查全部
        CrmCustomerDuplicateCheckReqVO blankReq = new CrmCustomerDuplicateCheckReqVO();
        assertTrue(customerMapper.selectJoinList(CrmCustomerDO.class,
                CrmCustomerQueryBuilder.buildDuplicateQuery(blankReq, 1L)).isEmpty());
    }

}
