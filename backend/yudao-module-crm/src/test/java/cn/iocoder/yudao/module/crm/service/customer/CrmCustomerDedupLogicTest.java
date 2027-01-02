package cn.iocoder.yudao.module.crm.service.customer;

import cn.iocoder.yudao.module.crm.dal.dataobject.customer.CrmCustomerDO;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 历史重复客户聚类与一键合并安全门槛（纯函数单测，不依赖 DB/Redis）。
 */
class CrmCustomerDedupLogicTest {

    private static CrmCustomerDO c(long id, String name, String company, String whatsapp, String email) {
        return new CrmCustomerDO().setId(id).setName(name).setCompanyName(company)
                .setWhatsapp(whatsapp).setEmail(email);
    }

    @Test
    void 仅同名且公司为空会聚成一组但没有强证据() {
        List<CrmCustomerDO> list = List.of(
                c(1, "David", null, "10000001", null),
                c(2, " david ", "", "10000002", null));
        List<CrmCustomerDedupService.DuplicateCluster> clusters = CrmCustomerDedupService.clusterDuplicates(list);
        assertEquals(1, clusters.size());
        assertTrue(clusters.get(0).reasons().contains("客户名称"));
        assertFalse(CrmCustomerDedupService.hasContactEvidence(clusters.get(0).reasons()));
    }

    @Test
    void 同名但公司都填写且不同不算重复() {
        List<CrmCustomerDO> list = List.of(
                c(1, "David", "Acme Trading Ltd", "10000001", null),
                c(2, "David", "Beta Imports GmbH", "10000002", null));
        assertTrue(CrmCustomerDedupService.clusterDuplicates(list).isEmpty());
    }

    @Test
    void 同电话或同邮箱属于强证据() {
        List<CrmCustomerDO> byPhone = List.of(
                c(1, "Alice", null, "8613800138000", null),
                c(2, "Alicia", null, "+86 138 0013 8000", null));
        List<CrmCustomerDedupService.DuplicateCluster> phoneClusters = CrmCustomerDedupService.clusterDuplicates(byPhone);
        assertEquals(1, phoneClusters.size());
        assertTrue(phoneClusters.get(0).reasons().contains("联系电话"));
        assertTrue(CrmCustomerDedupService.hasContactEvidence(phoneClusters.get(0).reasons()));

        List<CrmCustomerDO> byEmail = List.of(
                c(1, "Bob", null, null, "Bob@Example.com"),
                c(2, "Robert", null, null, " bob@example.com "));
        List<CrmCustomerDedupService.DuplicateCluster> emailClusters = CrmCustomerDedupService.clusterDuplicates(byEmail);
        assertEquals(1, emailClusters.size());
        assertTrue(emailClusters.get(0).reasons().contains("客户邮箱"));
        assertTrue(CrmCustomerDedupService.hasContactEvidence(emailClusters.get(0).reasons()));
    }

    @Test
    void 推荐主客户优先已成交且有负责人() {
        CrmCustomerDO plain = c(10, "X", null, "10000001", null);
        CrmCustomerDO owned = c(11, "X", null, "10000002", null).setOwnerUserId(7L);
        CrmCustomerDO dealt = c(12, "X", null, "10000003", null).setOwnerUserId(7L).setDealStatus(true);
        assertEquals(12L, CrmCustomerDedupService.pickRecommendedMaster(List.of(plain, owned, dealt)).getId());
        assertEquals(11L, CrmCustomerDedupService.pickRecommendedMaster(List.of(plain, owned)).getId());
    }

    @Test
    void 合并重复客户时主客户性质为空则补全_已有性质时不覆盖() {
        CrmCustomerDedupService service = new CrmCustomerDedupService();
        CrmCustomerDO master = c(1, "Mia", null, "10000001", null).setNatureId(null);
        CrmCustomerDO dup = c(2, "Mia", null, "10000002", null).setNatureId(28L);

        CrmCustomerDO patch = ReflectionTestUtils.invokeMethod(service,
                "buildMergedMasterPatch", master, List.of(dup));
        assertNotNull(patch);
        assertEquals(28L, patch.getNatureId(), "主客户性质为空，应补全重复客户的性质");

        CrmCustomerDO masterHasNature = c(1, "Mia", null, "10000001", null).setNatureId(5L);
        CrmCustomerDO patch2 = ReflectionTestUtils.invokeMethod(service,
                "buildMergedMasterPatch", masterHasNature, List.of(dup));
        assertNull(patch2, "主客户已有性质、无其它差异时不应产生更新");
    }
}
