package cn.iocoder.yudao.module.crm.service.customer;

import cn.iocoder.yudao.framework.common.pojo.PageResult;
import cn.iocoder.yudao.framework.common.biz.system.permission.PermissionCommonApi;
import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.framework.mybatis.core.query.MPJLambdaWrapperX;
import cn.iocoder.yudao.framework.test.core.ut.BaseDbUnitTest;
import cn.iocoder.yudao.module.crm.controller.admin.customer.vo.customer.CrmCustomerDuplicateCheckReqVO;
import cn.iocoder.yudao.module.crm.controller.admin.customer.vo.customer.CrmCustomerPageReqVO;
import cn.iocoder.yudao.module.crm.controller.admin.customer.vo.customer.CrmCustomerSaveReqVO;
import cn.iocoder.yudao.module.crm.dal.dataobject.customer.CrmCustomerDO;
import cn.iocoder.yudao.module.crm.dal.dataobject.nature.CrmCustomerNatureDO;
import cn.iocoder.yudao.module.crm.dal.dataobject.tag.CrmTagDO;
import cn.iocoder.yudao.module.crm.dal.mysql.customer.CrmCustomerMapper;
import cn.iocoder.yudao.module.crm.dal.mysql.nature.CrmCustomerNatureMapper;
import cn.iocoder.yudao.module.crm.dal.mysql.tag.CrmTagMapper;
import cn.iocoder.yudao.module.crm.util.CrmPermissionUtils;
import cn.iocoder.yudao.module.system.api.user.AdminUserApi;
import cn.iocoder.yudao.module.system.api.user.dto.AdminUserRespDTO;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import jakarta.annotation.Resource;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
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
    void 查重提示复用保存口径_租户全库_合并去重_公司规则_00前缀() {
        LocalDateTime base = LocalDateTime.of(2026, 3, 1, 10, 0);
        // A：其他同事负责（owner=2），同名同公司；邮箱存小写（H2 LIKE 区分大小写，生产 MySQL 不区分）
        Long a = insertRow("John Smith", 2L, 1, false, false, null, null, null, null, "x", base);
        customerMapper.update(null, new LambdaUpdateWrapper<CrmCustomerDO>().eq(CrmCustomerDO::getId, a)
                .set(CrmCustomerDO::getCompanyName, "Acme LLC")
                .set(CrmCustomerDO::getEmail, "john@acme.com")
                .set(CrmCustomerDO::getWhatsapp, "+86 138 0013 8000"));
        // B：公海客户（owner=null），带 00 国际前缀的同号
        Long b = insertRow("Pool Buyer", null, 1, false, false, null, null, null, null, "x", base.plusMinutes(1));
        customerMapper.update(null, new LambdaUpdateWrapper<CrmCustomerDO>().eq(CrmCustomerDO::getId, b)
                .set(CrmCustomerDO::getCompanyName, "Beta Trading")
                .set(CrmCustomerDO::getWhatsapp, "0086 138 0013 8000"));
        // D：与 A 同名但公司不同（且电话/邮箱不同）→ 不应按名称判重
        Long d = insertRow("John Smith", 1L, 1, false, false, null, null, null, null, "x", base.plusMinutes(2));
        customerMapper.update(null, new LambdaUpdateWrapper<CrmCustomerDO>().eq(CrmCustomerDO::getId, d)
                .set(CrmCustomerDO::getCompanyName, "Other Co")
                .set(CrmCustomerDO::getEmail, "other@example.com")
                .set(CrmCustomerDO::getWhatsapp, "19900001111"));
        // E：同名且公司为空，与请求公司 Acme LLC 不算「双方都填写且不同」→ 名称应命中 E（最新 id 优先）
        Long e = insertRow("John Smith", 1L, 1, false, false, null, null, null, null, "x", base.plusMinutes(3));
        customerMapper.update(null, new LambdaUpdateWrapper<CrmCustomerDO>().eq(CrmCustomerDO::getId, e)
                .set(CrmCustomerDO::getWhatsapp, "18800002222"));
        // F/G：同名但公司都填写且不同 → 按名称不判重（F 公司 Acme LLC，G 公司 Other Co；G 的 id 更大）
        Long f = insertRow("Alice Wong", 2L, 1, false, false, null, null, null, null, "x", base.plusMinutes(4));
        customerMapper.update(null, new LambdaUpdateWrapper<CrmCustomerDO>().eq(CrmCustomerDO::getId, f)
                .set(CrmCustomerDO::getCompanyName, "Acme LLC"));
        Long g = insertRow("Alice Wong", 1L, 1, false, false, null, null, null, null, "x", base.plusMinutes(5));
        customerMapper.update(null, new LambdaUpdateWrapper<CrmCustomerDO>().eq(CrmCustomerDO::getId, g)
                .set(CrmCustomerDO::getCompanyName, "Other Co"));

        // 直接构造 Service（查重只依赖 customerMapper）：用 H2 验证与保存完全一致的 finder 判定
        CrmCustomerServiceImpl service = new CrmCustomerServiceImpl();
        ReflectionTestUtils.setField(service, "customerMapper", customerMapper);

        // 1) 复用保存查重：名称命中 E（同为公司空不算不同公司）、whatsapp 本地 11 位命中公海 B（兼容 00 前缀的 A/B）、
        //    邮箱忽略大小写命中 A；三类命中合并去重后按 name -> whatsapp -> email 顺序返回 [E, B, A]
        CrmCustomerDuplicateCheckReqVO req = new CrmCustomerDuplicateCheckReqVO();
        req.setName("John Smith");
        req.setCompanyName("Acme LLC");
        req.setWhatsapp("13800138000");
        req.setEmail(" JOHN@ACME.COM ");
        List<CrmCustomerDO> hits = service.checkDuplicateCustomers(req, 1L);
        assertEquals(List.of(e, b, a), hits.stream().map(CrmCustomerDO::getId).toList(),
                "名称/电话/邮箱三类命中合并去重，含公海与其他同事负责的客户");
        // 名称命中只 select 了部分列，也必须带回 ownerUserId，供 Controller 判断是否脱敏（不能误当公海客户）
        assertEquals(1L, hits.stream().filter(h -> h.getId().equals(e)).findFirst().orElseThrow().getOwnerUserId());
        // 预检不按当前登录人（1L）过滤：公海 B（owner=null）与其他同事 A（owner=2）都在结果中，脱敏交由 Controller
        assertNull(hits.stream().filter(h -> h.getId().equals(b)).findFirst().orElseThrow().getOwnerUserId());
        assertEquals(2L, hits.stream().filter(h -> h.getId().equals(a)).findFirst().orElseThrow().getOwnerUserId());

        // 2) excludeId 排除当前编辑客户：名称 finder 跳过被排除的 E 后继续命中 A（不会因排除自己而漏报其他同名重复），
        //    电话命中 B、邮箱命中 A，去重后按 name -> whatsapp -> email 顺序为 [A, B]
        req.setExcludeId(e);
        assertEquals(List.of(a, b), service.checkDuplicateCustomers(req, 1L).stream()
                .map(CrmCustomerDO::getId).toList());

        // 3) 同名但公司都填写且不同（Alice Wong：G 公司 Other Co、F 公司 Acme LLC；请求公司 Gamma）→ 不按名称判重
        CrmCustomerDuplicateCheckReqVO diffCompany = new CrmCustomerDuplicateCheckReqVO();
        diffCompany.setName("Alice Wong");
        diffCompany.setCompanyName("Gamma Ltd");
        assertTrue(service.checkDuplicateCustomers(diffCompany, 1L).isEmpty());
        // 而请求公司为 F 的 Acme LLC 时命中 F（G 因公司不同被跳过）
        diffCompany.setCompanyName("Acme LLC");
        assertEquals(List.of(f), service.checkDuplicateCustomers(diffCompany, 1L).stream()
                .map(CrmCustomerDO::getId).toList());
        // 同名且请求公司为空时，公司不同也不按名称判重：命中最新 G（保存口径：一方公司为空不算「都填写且不同」）
        CrmCustomerDuplicateCheckReqVO blankCompany = new CrmCustomerDuplicateCheckReqVO();
        blankCompany.setName("Alice Wong");
        assertEquals(List.of(g), service.checkDuplicateCustomers(blankCompany, 1L).stream()
                .map(CrmCustomerDO::getId).toList());

        // 4) 仅公司名相同不单独判重（保存口径不使用 companyName 单独命中）
        CrmCustomerDuplicateCheckReqVO companyOnly = new CrmCustomerDuplicateCheckReqVO();
        companyOnly.setCompanyName("Acme LLC");
        assertTrue(service.checkDuplicateCustomers(companyOnly, 1L).isEmpty());

        // 5) 带 +86 的号码可与存 00 前缀/带国码号码匹配（保存同一 extractPhoneKeys 判定），返回最新命中 B
        CrmCustomerDuplicateCheckReqVO intl = new CrmCustomerDuplicateCheckReqVO();
        intl.setWhatsapp("+86 138-0013-8000");
        assertEquals(List.of(b), service.checkDuplicateCustomers(intl, 1L).stream()
                .map(CrmCustomerDO::getId).toList());

        // 6) 空条件不查全库
        assertTrue(service.checkDuplicateCustomers(new CrmCustomerDuplicateCheckReqVO(), 1L).isEmpty());
        assertTrue(service.checkDuplicateCustomers(null, 1L).isEmpty());
    }

    @Test
    void 查重excludeId仅管理员本人公海可用_普通成员不能借此探测同事客户编号() {
        Long other = insertRow("Other Owner Customer", 2L, 1, false, false, null, null, null, null, "x",
                LocalDateTime.of(2026, 3, 2, 10, 0));
        Long mine = insertRow("My Customer", 1L, 1, false, false, null, null, null, null, "x",
                LocalDateTime.of(2026, 3, 2, 10, 1));
        customerMapper.updateById(new CrmCustomerDO().setId(other).setEmail("other@example.com"));
        customerMapper.updateById(new CrmCustomerDO().setId(mine).setEmail("mine@example.com"));
        CrmCustomerServiceImpl service = new CrmCustomerServiceImpl();
        ReflectionTestUtils.setField(service, "customerMapper", customerMapper);

        CrmCustomerDuplicateCheckReqVO probeOther = new CrmCustomerDuplicateCheckReqVO();
        probeOther.setEmail("other@example.com");
        probeOther.setExcludeId(other);
        try (MockedStatic<CrmPermissionUtils> permission = mockStatic(CrmPermissionUtils.class)) {
            permission.when(CrmPermissionUtils::isCrmAdmin).thenReturn(false);
            // 普通成员不能排除其他同事负责的客户：命中不能被“排除”掉（否则可探测编号）
            assertEquals(List.of(other), service.checkDuplicateCustomers(probeOther, 1L).stream()
                    .map(CrmCustomerDO::getId).toList());
            // 本人负责的客户仍可正常排除自己（供后续编辑查重使用）
            CrmCustomerDuplicateCheckReqVO probeMine = new CrmCustomerDuplicateCheckReqVO();
            probeMine.setEmail("mine@example.com");
            probeMine.setExcludeId(mine);
            assertTrue(service.checkDuplicateCustomers(probeMine, 1L).isEmpty());
        }
        try (MockedStatic<CrmPermissionUtils> permission = mockStatic(CrmPermissionUtils.class)) {
            permission.when(CrmPermissionUtils::isCrmAdmin).thenReturn(true);
            // 管理员可按编号排除任意命中
            assertTrue(service.checkDuplicateCustomers(probeOther, 1L).isEmpty());
        }
    }

    @Test
    void 派生列条件回写_remark已变时跳过不覆盖在线编辑的新值() {
        String oldRemark = "[商务黑板] 预估:USD 100 | 归档:暂缓(价格高)";
        String newRemark = "[商务黑板] 预估:EUR 200 | 归档:1 | 免提醒:2026-12-31";
        Long id = insertRow("Race", 1L, 2, false, false, null, null, null, null, oldRemark,
                LocalDateTime.of(2026, 1, 5, 10, 0));
        // 模拟用户在线编辑：remark 已被 updateById 改成新值，派生列也已按新值同步
        customerMapper.update(null, new LambdaUpdateWrapper<CrmCustomerDO>().eq(CrmCustomerDO::getId, id)
                .set(CrmCustomerDO::getRemark, newRemark));
        customerMapper.syncDealBoardColumns(id, newRemark);

        // 回填仍持有旧的 remark 快照：条件更新必须 0 行，不得把派生列改回旧值
        assertEquals(0, customerMapper.syncDealBoardColumnsIfRemark(id, oldRemark));
        CrmCustomerDO afterStale = customerMapper.selectById(id);
        assertEquals(newRemark, afterStale.getRemark());
        assertTrue(Boolean.TRUE.equals(afterStale.getArchived()));
        assertNull(afterStale.getArchivedReason());
        assertEquals(LocalDate.of(2026, 12, 31), afterStale.getRemindClearedDate());
        assertEquals(new BigDecimal("200.00"), afterStale.getDealAmount());
        assertEquals("EUR", afterStale.getDealCurrency());

        // remark 未变时正常回写全部 5 列（含 null / false 重置），且不改写 update_time
        Long id2 = insertRow("Backfill", 1L, 2, false, false, null, null, null, null, oldRemark,
                LocalDateTime.of(2026, 1, 6, 10, 0));
        assertEquals(1, customerMapper.syncDealBoardColumnsIfRemark(id2, oldRemark));
        CrmCustomerDO afterSync = customerMapper.selectById(id2);
        assertTrue(Boolean.TRUE.equals(afterSync.getArchived()));
        assertEquals("价格高", afterSync.getArchivedReason());
        assertNull(afterSync.getRemindClearedDate());
        assertEquals(new BigDecimal("100.00"), afterSync.getDealAmount());
        assertEquals("USD", afterSync.getDealCurrency());
        assertEquals(LocalDateTime.of(2026, 1, 6, 10, 0), afterSync.getUpdateTime());

        // 已不存在的客户：0 行，不报错
        assertEquals(0, customerMapper.syncDealBoardColumnsIfRemark(999999L, oldRemark));
        assertEquals(0, customerMapper.syncDealBoardColumnsIfRemark(null, oldRemark));
    }

    @Test
    void 部分列查询能按类型处理器回读标签编号列表() {
        // 删除标签时只 select id/tag_ids 后按类型处理器回读 List<Long>；H2 验证该映射不会丢
        CrmCustomerDO row = new CrmCustomerDO().setName("TagRow").setTagIds(new ArrayList<>(List.of(11L, 12L)));
        customerMapper.insert(row);
        CrmCustomerDO loaded = customerMapper.selectOne(new QueryWrapper<CrmCustomerDO>()
                .select("id", "tag_ids").eq("id", row.getId()));
        assertEquals(List.of(11L, 12L), loaded.getTagIds());
    }

    @Test
    void 编辑改成重复联系方式应拒绝_只改备注不被历史重复阻断() {
        Long a = insertRow("Edit A", 1L, 1, false, false, null, null, null, null, "x",
                LocalDateTime.of(2026, 2, 1, 10, 0));
        Long b = insertRow("Edit B", 2L, 1, false, false, null, null, null, null, "x",
                LocalDateTime.of(2026, 2, 1, 10, 1));
        customerMapper.update(null, new LambdaUpdateWrapper<CrmCustomerDO>().eq(CrmCustomerDO::getId, a)
                .set(CrmCustomerDO::getEmail, "a@example.com"));
        customerMapper.update(null, new LambdaUpdateWrapper<CrmCustomerDO>().eq(CrmCustomerDO::getId, b)
                .set(CrmCustomerDO::getEmail, "b@example.com"));
        CrmCustomerServiceImpl service = new CrmCustomerServiceImpl();
        ReflectionTestUtils.setField(service, "customerMapper", customerMapper);

        // 只改备注：联系方式未变，直接跳过查重
        CrmCustomerSaveReqVO remark = new CrmCustomerSaveReqVO();
        remark.setId(a);
        remark.setName("Edit A");
        remark.setRemark("only remark");
        service.updateCustomer(remark);
        assertEquals("only remark", customerMapper.selectById(a).getRemark());

        // 把 A 的邮箱改成 B 的（忽略大小写）：应拒绝保存
        CrmCustomerSaveReqVO dup = new CrmCustomerSaveReqVO();
        dup.setId(a);
        dup.setName("Edit A");
        dup.setEmail("B@EXAMPLE.COM");
        ServiceException ex = assertThrows(ServiceException.class, () -> service.updateCustomer(dup));
        assertEquals(400, ex.getCode());
        assertTrue(ex.getMessage().contains("客户邮箱"));
        assertEquals("a@example.com", customerMapper.selectById(a).getEmail());

        // 历史已重复的客户只改备注仍可保存（只检查本次变化的字段）
        customerMapper.update(null, new LambdaUpdateWrapper<CrmCustomerDO>().eq(CrmCustomerDO::getId, a)
                .set(CrmCustomerDO::getEmail, "b@example.com"));
        CrmCustomerSaveReqVO remark2 = new CrmCustomerSaveReqVO();
        remark2.setId(a);
        remark2.setName("Edit A");
        remark2.setRemark("legacy duplicate remark");
        service.updateCustomer(remark2);
        assertEquals("legacy duplicate remark", customerMapper.selectById(a).getRemark());

        // 改成唯一邮箱后正常保存
        CrmCustomerSaveReqVO unique = new CrmCustomerSaveReqVO();
        unique.setId(a);
        unique.setName("Edit A");
        unique.setEmail("a2@example.com");
        service.updateCustomer(unique);
        assertEquals("a2@example.com", customerMapper.selectById(a).getEmail());
    }

    @Test
    void 编辑与标签接口会过滤已删除的标签和性质编号() {
        Long customerId = insertRow("TagOwner", 1L, 1, false, false, null, null, null, null, "x",
                LocalDateTime.of(2026, 2, 2, 10, 0));
        customerMapper.updateById(new CrmCustomerDO().setId(customerId)
                .setTagIds(List.of(1L, 2L)).setNatureId(9L));

        CrmTagMapper tagMapper = mock(CrmTagMapper.class);
        CrmCustomerNatureMapper natureMapper = mock(CrmCustomerNatureMapper.class);
        when(tagMapper.selectListOrdered()).thenReturn(List.of(
                new CrmTagDO().setId(1L).setName("有效标签一"),
                new CrmTagDO().setId(3L).setName("有效标签三")));
        when(natureMapper.selectById(9L)).thenReturn(new CrmCustomerNatureDO().setId(9L));
        CrmCustomerServiceImpl service = new CrmCustomerServiceImpl();
        ReflectionTestUtils.setField(service, "customerMapper", customerMapper);
        ReflectionTestUtils.setField(service, "crmTagMapper", tagMapper);
        ReflectionTestUtils.setField(service, "crmCustomerNatureMapper", natureMapper);

        // 1) 旧快照里带着已删除的标签 2（性质 9 仍有效）：只保存有效标签 1、3
        CrmCustomerSaveReqVO both = new CrmCustomerSaveReqVO();
        both.setId(customerId);
        both.setName("TagOwner");
        both.setTagIds(List.of(1L, 2L, 3L, 3L));
        both.setNatureId(9L);
        service.updateCustomer(both);
        CrmCustomerDO afterBoth = customerMapper.selectById(customerId);
        assertEquals(List.of(1L, 3L), afterBoth.getTagIds());
        assertEquals(9L, afterBoth.getNatureId());

        // 2) 提交已删除的性质 99：按清空处理，不能写回悬挂 natureId
        CrmCustomerSaveReqVO invalidNature = new CrmCustomerSaveReqVO();
        invalidNature.setId(customerId);
        invalidNature.setName("TagOwner");
        invalidNature.setNatureId(99L);
        service.updateCustomer(invalidNature);
        assertNull(customerMapper.selectById(customerId).getNatureId());
        assertEquals(List.of(1L, 3L), customerMapper.selectById(customerId).getTagIds());

        // 3) 标签全部已删除：显式清空而不是保留旧引用
        CrmCustomerSaveReqVO invalidTags = new CrmCustomerSaveReqVO();
        invalidTags.setId(customerId);
        invalidTags.setName("TagOwner");
        invalidTags.setTagIds(List.of(2L));
        service.updateCustomer(invalidTags);
        assertEquals(List.of(), customerMapper.selectById(customerId).getTagIds());

        // 4) 标签专用接口同样过滤无效编号（并按接口约定写入 groupId）
        service.updateCustomerTags(customerId, List.of(3L, 99L, 3L), 7L);
        CrmCustomerDO afterTagApi = customerMapper.selectById(customerId);
        assertEquals(List.of(3L), afterTagApi.getTagIds());
        assertEquals(7L, afterTagApi.getGroupId());
    }

    @Test
    void 标签清理的条件更新按快照写入标签且不改变客户更新时间() {
        Long customerId = insertRow("Cleanup Row", 1L, 1, false, false, null, null, null, null, "x",
                LocalDateTime.of(2026, 2, 3, 10, 0));
        customerMapper.updateById(new CrmCustomerDO().setId(customerId)
                .setTagIds(List.of(5L, 7L)));
        CrmCustomerDO before = customerMapper.selectById(customerId);
        assertEquals(List.of(5L, 7L), before.getTagIds());

        // 模拟删除标签 5 的清理：以读到的 tag_ids 快照为条件，移除 5 后写入 [7]，并显式保持 update_time
        int updated = customerMapper.updateTagIdsIfUnchanged(customerId, "7", "5,7");
        assertEquals(1, updated);
        CrmCustomerDO after = customerMapper.selectById(customerId);
        assertEquals(List.of(7L), after.getTagIds());
        assertEquals(before.getUpdateTime(), after.getUpdateTime());
    }

}
