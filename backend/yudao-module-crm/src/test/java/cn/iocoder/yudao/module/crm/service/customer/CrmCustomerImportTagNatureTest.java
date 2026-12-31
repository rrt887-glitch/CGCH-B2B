package cn.iocoder.yudao.module.crm.service.customer;

import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.framework.test.core.ut.BaseMockitoUnitTest;
import cn.iocoder.yudao.module.crm.dal.dataobject.nature.CrmCustomerNatureDO;
import cn.iocoder.yudao.module.crm.dal.dataobject.tag.CrmTagDO;
import cn.iocoder.yudao.module.crm.dal.mysql.nature.CrmCustomerNatureMapper;
import cn.iocoder.yudao.module.crm.dal.mysql.tag.CrmTagMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 客户导入「客户标签 / 客户性质」解析与自动创建：
 * <ul>
 *     <li>客户标签多选：英文逗号、中文逗号、顿号、分号均可分隔；</li>
 *     <li>客户性质单选：多填直接报格式错误，不静默丢值；</li>
 *     <li>同一企业、同一字段下同名只建一次；标签与性质同名时各自独立创建、独立存储。</li>
 * </ul>
 */
class CrmCustomerImportTagNatureTest extends BaseMockitoUnitTest {

    @InjectMocks
    private CrmCustomerServiceImpl customerService;
    @Mock
    private CrmTagMapper crmTagMapper;
    @Mock
    private CrmCustomerNatureMapper crmCustomerNatureMapper;

    @Test
    void 标签多值支持英文逗号中文逗号顿号和分号() {
        assertEquals(List.of("高意向", "VIP", "重点客户", "老客户", "复购", "分销"),
                CrmCustomerServiceImpl.parseImportTagNames("高意向、VIP, 重点客户，老客户;复购；分销"));
        // 验收示例：Excel 用顿号分隔多个标签
        assertEquals(List.of("高意向", "VIP"), CrmCustomerServiceImpl.parseImportTagNames("高意向、VIP"));
        // Excel 单元格内换行（Alt+Enter）也按多值处理
        assertEquals(List.of("高意向", "VIP", "重点客户"),
                CrmCustomerServiceImpl.parseImportTagNames("高意向\r\nVIP\n重点客户"));
    }

    @Test
    void 标签解析忽略空段不可见字符和大小写重复() {
        assertEquals(List.of("VIP", "高意向", "重点客户"),
                CrmCustomerServiceImpl.parseImportTagNames(" VIP , vip，，高意向、\u200B高意向、重点客户 "));
        assertEquals(List.of("高意向"), CrmCustomerServiceImpl.parseImportTagNames("\uFEFF高意向\u200B"));
        // 纯分隔符 / 空白 → 无标签（保持为空）
        assertTrue(CrmCustomerServiceImpl.parseImportTagNames(" ,，、;； ").isEmpty());
        assertTrue(CrmCustomerServiceImpl.parseImportTagNames(null).isEmpty());
        assertTrue(CrmCustomerServiceImpl.parseImportTagNames("   ").isEmpty());
    }

    @Test
    void 标签名称截断到100字符且单行超过50个报错() {
        String longName = "标".repeat(120);
        List<String> parsed = CrmCustomerServiceImpl.parseImportTagNames(longName);
        assertEquals(1, parsed.size());
        assertEquals(100, parsed.get(0).length());

        List<String> fifty = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            fifty.add("标签" + i);
        }
        assertEquals(50, CrmCustomerServiceImpl.parseImportTagNames(String.join("、", fifty)).size());

        StringBuilder over = new StringBuilder();
        for (int i = 0; i < 51; i++) {
            if (i > 0) {
                over.append('、');
            }
            over.append("标签").append(i);
        }
        ServiceException ex = assertThrows(ServiceException.class,
                () -> CrmCustomerServiceImpl.parseImportTagNames(over.toString()));
        assertEquals(400, ex.getCode());
        assertTrue(ex.getMessage().contains("最多 50"));
    }

    @Test
    void 性质单选且允许斜杠名称() {
        assertEquals("经销商", CrmCustomerServiceImpl.parseImportNatureName("  经销商  "));
        assertEquals("分销商/批发商", CrmCustomerServiceImpl.parseImportNatureName(" 分销商/批发商 "));
        assertEquals("经销商", CrmCustomerServiceImpl.parseImportNatureName("经销商、"));
        assertNull(CrmCustomerServiceImpl.parseImportNatureName(""));
        assertNull(CrmCustomerServiceImpl.parseImportNatureName(" \u200B "));

        // 性质多填：拒绝该行，不静默丢后面的值
        for (String raw : List.of("经销商、批发商", "经销商,批发商", "经销商；批发商")) {
            ServiceException ex = assertThrows(ServiceException.class,
                    () -> CrmCustomerServiceImpl.parseImportNatureName(raw));
            assertEquals(400, ex.getCode());
            assertTrue(ex.getMessage().contains("单选"));
        }
    }

    @Test
    void 性质名称截断到100字符() {
        String longName = "性".repeat(120);
        String parsed = CrmCustomerServiceImpl.parseImportNatureName(longName);
        assertEquals(100, parsed.length());
    }

    @Test
    void 标签不存在时自动创建并按批内复用() {
        AtomicLong idSeq = new AtomicLong(100L);
        when(crmTagMapper.insert(any(CrmTagDO.class))).thenAnswer(invocation -> {
            CrmTagDO tag = invocation.getArgument(0);
            tag.setId(idSeq.incrementAndGet());
            return 1;
        });
        Map<String, Long> byName = new HashMap<>();
        List<String> names = CrmCustomerServiceImpl.parseImportTagNames("高意向、VIP、高意向");

        List<Long> ids = customerService.resolveOrCreateTagIds(names, byName);
        assertEquals(List.of(101L, 102L), ids);
        ArgumentCaptor<CrmTagDO> captor = ArgumentCaptor.forClass(CrmTagDO.class);
        verify(crmTagMapper, times(2)).insert(captor.capture());
        assertEquals("高意向", captor.getAllValues().get(0).getName());
        assertEquals("VIP", captor.getAllValues().get(1).getName());
        for (CrmTagDO created : captor.getAllValues()) {
            assertEquals(CrmTagDO.PARENT_ID_ROOT, created.getParentId());
            assertEquals(0, created.getSort());
            assertTrue(created.getColor() != null && created.getColor().startsWith("#"));
        }
        assertEquals(101L, byName.get("高意向"));
        assertEquals(102L, byName.get("vip"));

        // 同批第二次使用（含大小写差异）不再重复创建
        List<Long> again = customerService.resolveOrCreateTagIds(List.of("VIP", "高意向"), byName);
        assertEquals(List.of(102L, 101L), again);
        verify(crmTagMapper, times(2)).insert(any(CrmTagDO.class));
    }

    @Test
    void 标签已存在时按忽略大小写匹配不重复创建() {
        Map<String, Long> byName = new HashMap<>();
        byName.put("vip", 7L);
        List<Long> ids = customerService.resolveOrCreateTagIds(List.of("VIP"), byName);
        assertEquals(List.of(7L), ids);
        verify(crmTagMapper, never()).insert(any(CrmTagDO.class));
        // 空标签列表不创建任何东西
        assertTrue(customerService.resolveOrCreateTagIds(new ArrayList<>(), byName).isEmpty());
    }

    @Test
    void 标签与性质同名时各自独立创建与存储() {
        AtomicLong tagIdSeq = new AtomicLong(200L);
        when(crmTagMapper.insert(any(CrmTagDO.class))).thenAnswer(invocation -> {
            CrmTagDO tag = invocation.getArgument(0);
            tag.setId(tagIdSeq.incrementAndGet());
            return 1;
        });
        AtomicLong natureIdSeq = new AtomicLong(900L);
        when(crmCustomerNatureMapper.insert(any(CrmCustomerNatureDO.class))).thenAnswer(invocation -> {
            CrmCustomerNatureDO nature = invocation.getArgument(0);
            nature.setId(natureIdSeq.incrementAndGet());
            return 1;
        });
        Map<String, Long> tagByName = new HashMap<>();
        Map<String, Long> natureByName = new HashMap<>();

        // 同一行：标签=经销商、性质=经销商，分别解析；两侧各自创建，ID 互不串用
        List<Long> tagIds = customerService.resolveOrCreateTagIds(
                CrmCustomerServiceImpl.parseImportTagNames("经销商、VIP"), tagByName);
        Long natureId = customerService.resolveOrCreateNatureId(
                CrmCustomerServiceImpl.parseImportNatureName("经销商"), natureByName);
        assertEquals(List.of(201L, 202L), tagIds);
        assertEquals(901L, natureId);
        assertEquals(201L, tagByName.get("经销商"));
        assertEquals(901L, natureByName.get("经销商"));
        verify(crmTagMapper, times(2)).insert(any(CrmTagDO.class));
        verify(crmCustomerNatureMapper, times(1)).insert(any(CrmCustomerNatureDO.class));

        // 再导一行同名：分别命中各自已有选项，不新增、不串用
        assertEquals(List.of(201L), customerService.resolveOrCreateTagIds(List.of("经销商"), tagByName));
        assertEquals(901L, customerService.resolveOrCreateNatureId("经销商", natureByName));
        verify(crmTagMapper, times(2)).insert(any(CrmTagDO.class));
        verify(crmCustomerNatureMapper, times(1)).insert(any(CrmCustomerNatureDO.class));
    }

    @Test
    void 性质已存在时匹配且空值不创建() {
        Map<String, Long> byName = new HashMap<>();
        byName.put("经销商", 55L);
        assertEquals(55L, customerService.resolveOrCreateNatureId(" 经销商 ", byName));
        verify(crmCustomerNatureMapper, never()).insert(any(CrmCustomerNatureDO.class));
        assertNull(customerService.resolveOrCreateNatureId("  ", byName));
        assertNull(customerService.resolveOrCreateNatureId(null, byName));
    }

}
