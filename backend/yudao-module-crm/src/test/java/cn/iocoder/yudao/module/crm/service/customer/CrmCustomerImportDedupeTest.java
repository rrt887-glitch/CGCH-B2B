package cn.iocoder.yudao.module.crm.service.customer;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 客户导入查重规则（客户管理优化）：
 * 名称/邮箱忽略首尾空格与英文大小写；联系电话统一国际区号并去掉空格、括号、连接符；空白字段不参与。
 */
class CrmCustomerImportDedupeTest {

    @Test
    void 名称与邮箱忽略大小写和首尾空格() {
        assertEquals("angela", CrmCustomerServiceImpl.normalizeNameKey("  Angela  "));
        assertEquals("vicki@acme.com", CrmCustomerServiceImpl.normalizeEmailKey(" Vicki@ACME.com "));
        assertEquals(null, CrmCustomerServiceImpl.normalizeNameKey("   "));
        // 邮箱必须像邮箱才参与查重
        assertEquals(null, CrmCustomerServiceImpl.normalizeEmailKey("not-an-email"));
    }

    @Test
    void 联系电话统一国际区号并去掉空格括号连接符() {
        List<String> a = CrmCustomerServiceImpl.extractPhoneKeys("+86 138-0013-8000", null, null);
        List<String> b = CrmCustomerServiceImpl.extractPhoneKeys(null, "(+86) 138 0013 8000", null);
        List<String> c = CrmCustomerServiceImpl.extractPhoneKeys(null, null, "0086 13800138000");
        List<String> d = CrmCustomerServiceImpl.extractPhoneKeys("13800138000", null, null);
        assertTrue(a.contains("8613800138000"));
        assertTrue(b.contains("8613800138000"));
        assertTrue(c.contains("8613800138000"));
        // 不带国码的手机号也能与带国码的匹配（本地 11 位）
        assertTrue(a.contains("13800138000"));
        assertFalse(d.isEmpty());
        for (String key : d) {
            assertTrue(a.contains(key), "本地号码应能在带国码号码的 key 集合中找到: " + key);
        }
    }

    @Test
    void 空白联系电话不参与查重() {
        assertTrue(CrmCustomerServiceImpl.extractPhoneKeys(null, "   ", "").isEmpty());
    }

    @Test
    void 重复原因_单字段与多字段() {
        assertEquals("客户名称已存在", CrmCustomerServiceImpl.existingDuplicateReason(List.of("客户名称")));
        assertEquals("联系电话已存在", CrmCustomerServiceImpl.existingDuplicateReason(List.of("联系电话")));
        assertEquals("客户邮箱已存在", CrmCustomerServiceImpl.existingDuplicateReason(List.of("客户邮箱")));
        assertEquals("联系电话、邮箱均已存在",
                CrmCustomerServiceImpl.existingDuplicateReason(List.of("联系电话", "客户邮箱")));
        assertEquals("客户名称、联系电话、邮箱均已存在",
                CrmCustomerServiceImpl.existingDuplicateReason(List.of("客户名称", "联系电话", "客户邮箱")));
    }

    @Test
    void 同一文件内查重原因带原始行号() {
        Map<Integer, List<String>> single = new LinkedHashMap<>();
        single.put(5, new ArrayList<>(List.of("客户邮箱")));
        assertEquals("与本次导入文件第5行邮箱重复", CrmCustomerServiceImpl.fileDuplicateReason(single));

        Map<Integer, List<String>> multi = new LinkedHashMap<>();
        multi.put(5, new ArrayList<>(List.of("客户邮箱")));
        multi.put(8, new ArrayList<>(List.of("联系电话")));
        assertEquals("与本次导入文件第5行邮箱、第8行联系电话重复",
                CrmCustomerServiceImpl.fileDuplicateReason(multi));
    }

    @Test
    void 同名但公司名不同不按名称判重() {
        assertTrue(CrmCustomerServiceImpl.isDifferentCompany("Acme Trading Ltd", "Beta Imports GmbH"));
        assertFalse(CrmCustomerServiceImpl.isDifferentCompany("Acme Trading Ltd", "  acme trading ltd "));
        assertFalse(CrmCustomerServiceImpl.isDifferentCompany("Acme Trading Ltd", ""));
        assertFalse(CrmCustomerServiceImpl.isDifferentCompany(null, "Beta Imports GmbH"));
    }
}
